/**
 * Small per-session memory in the browser so a reload on the tablet does not lose the answers
 * (draft) and a retry after a lost connection reuses the same idempotency key (attempt).
 * Storage can throw or be empty (private mode, blocked), so every access is wrapped; the app works without it.
 */
const PREFIX = 'econsent.';

function backend() {
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null;
  } catch {
    return null;
  }
}

function read(key, store = backend()) {
  try {
    const raw = store?.getItem(PREFIX + key);
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

function write(key, value, store = backend()) {
  try {
    store?.setItem(PREFIX + key, JSON.stringify(value));
  } catch {
    /* storage full or blocked: carry on without it */
  }
}

function remove(key, store = backend()) {
  try {
    store?.removeItem(PREFIX + key);
  } catch {
    /* ignore */
  }
}

export const newKey = () =>
  typeof crypto !== 'undefined' && crypto.randomUUID
    ? crypto.randomUUID()
    : 'k-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);

export function createSessionMemory(sessionId, store = backend(), now = () => new Date(), makeKey = newKey) {
  const k = (name) => `${name}.${sessionId}`;
  return {
    loadDraft: () => read(k('draft'), store) ?? {},
    saveDraft: (answers) => write(k('draft'), answers, store),
    /** The key and signing time of the submit attempt. Created once, reused for every retry. */
    attempt() {
      let a = read(k('attempt'), store);
      if (!a || !a.idempotencyKey || !a.signedAt) {
        a = { idempotencyKey: makeKey(), signedAt: now().toISOString() };
        write(k('attempt'), a, store);
      }
      return a;
    },
    /** Forget the attempt (e.g. the patient goes back and changes something before it was ever accepted). */
    resetAttempt: () => remove(k('attempt'), store),
    saveResult: (result) => write(k('result'), result, store),
    loadResult: () => read(k('result'), store),
    clearDraft: () => remove(k('draft'), store),
    setName2: (name) => write(k('name2'), name, store),
    getName2: () => read(k('name2'), store) ?? '',
    setName: (name) => write(k('name'), name, store),
    getName: () => read(k('name'), store) ?? '',
    /** The person confirmed on the tablet that the name and birth date are theirs (so a reload does not ask again). */
    setIdentityConfirmed: () => write(k('identity'), true, store),
    identityConfirmed: () => read(k('identity'), store) === true,
  };
}

export const staffMemory = {
  load: () => read('staff') ?? {},
  save: (v) => write('staff', v),
};

/** The function a signed-in person chose last time (kept per user name, because a tablet is shared). The name always comes from the account. */
export const staffFunction = {
  load: (username, store = backend()) => {
    const v = read(`staffFunction.${String(username ?? '').toLowerCase()}`, store);
    return typeof v === 'string' ? v : '';
  },
  save: (username, fn, store = backend()) => write(`staffFunction.${String(username ?? '').toLowerCase()}`, String(fn ?? ''), store),
};

/** Key and signing time of the countersign attempt of one consent: created once, reused by every retry. */
export function createCountersignMemory(consentId, store = backend(), now = () => new Date(), makeKey = newKey) {
  const k = `countersign.${consentId}`;
  return {
    attempt() {
      let a = read(k, store);
      if (!a || !a.idempotencyKey || !a.signedAt) {
        a = { idempotencyKey: makeKey(), signedAt: now().toISOString() };
        write(k, a, store);
      }
      return a;
    },
    reset: () => remove(k, store),
  };
}
