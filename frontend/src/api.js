/**
 * Thin client for the backend REST API. Every failure becomes an ApiError with a `kind` the UI can switch on:
 *   network    the server could not be reached (retrying with the same idempotency key is safe)
 *   unauthenticated 401, not signed in (or wrong user name / password at login)
 *   forbidden  403, the role is not allowed; code CSRF / PASSWORD_CHANGE_REQUIRED become kinds csrf / password_change
 *   locked     429, too many failed logins
 *   not_found  404, unknown session
 *   conflict   409, e.g. the session was already submitted with another key
 *   expired    410, the session ran out
 *   rejected   422, `problems` lists what is wrong ({code, moduleKey, message})
 *   bad_request 400, server 5xx, http for everything else
 */
export class ApiError extends Error {
  constructor({ kind, status = 0, title = '', detail = '', problems = [], code = '' }) {
    super(detail || title || kind);
    this.name = 'ApiError';
    this.kind = kind;
    this.status = status;
    this.title = title;
    this.detail = detail;
    this.problems = problems;
    this.code = code;
  }
}

export function kindForStatus(status) {
  if (status === 401) return 'unauthenticated';
  if (status === 403) return 'forbidden';
  if (status === 429) return 'locked';
  if (status === 404) return 'not_found';
  if (status === 409) return 'conflict';
  if (status === 410) return 'expired';
  if (status === 422) return 'rejected';
  if (status === 400) return 'bad_request';
  if (status >= 500) return 'server';
  return 'http';
}

const isForm = (b) => typeof FormData !== 'undefined' && b instanceof FormData;

export function createApi(baseUrl, fetchImpl = (...args) => fetch(...args)) {
  // The login is a cookie (HttpOnly, the page cannot read it). State-changing calls also send the CSRF token the server gave at login.
  let csrf = null;
  let onUnauthorized = null;
  let tokenProvider = null; // with Keycloak: async () => access token (or null); sent as Bearer instead of relying on the cookie

  async function request(method, path, body, accept = 'application/json') {
    let res;
    const headers = body === undefined || isForm(body)
      ? { Accept: accept }
      : { Accept: accept, 'Content-Type': 'application/json' };
    if (csrf && method !== 'GET' && method !== 'HEAD') headers['X-CSRF-Token'] = csrf;
    if (tokenProvider && !path.startsWith('/auth/config')) {
      const token = await tokenProvider();
      if (token) headers.Authorization = `Bearer ${token}`;
    }
    try {
      res = await fetchImpl(baseUrl + path, {
        method,
        credentials: 'include',
        headers,
        body: body === undefined ? undefined : isForm(body) ? body : JSON.stringify(body),
      });
    } catch (e) {
      throw new ApiError({ kind: 'network', detail: String(e?.message ?? e) });
    }
    let data = null;
    try {
      const text = await res.text();
      if (text) data = JSON.parse(text);
    } catch {
      data = null; // a body that is not JSON is treated as empty
    }
    if (!res.ok) {
      let kind = kindForStatus(res.status);
      if (res.status === 403 && data?.code === 'PASSWORD_CHANGE_REQUIRED') kind = 'password_change';
      else if (res.status === 403 && data?.code === 'CSRF') kind = 'csrf';
      if (res.status === 401 && path !== '/auth/login' && onUnauthorized) onUnauthorized();
      throw new ApiError({
        kind,
        code: typeof data?.code === 'string' ? data.code : '',
        status: res.status,
        title: data?.title ?? '',
        detail: data?.detail ?? '',
        problems: Array.isArray(data?.problems) ? data.problems : [],
      });
    }
    return { status: res.status, data };
  }

  return {
    /** Called once when a request other than the login is answered with 401 (the login ran out). */
    setOnUnauthorized: (fn) => { onUnauthorized = fn; },
    /** Keycloak mode: where the Bearer token comes from. */
    setTokenProvider: (fn) => { tokenProvider = fn; },
    /** Public: {mode: 'local'|'oidc'|'off', oidc: {authority, clientId, scope} | null}. */
    getAuthConfig: async () => (await request('GET', '/auth/config')).data,
    // ---- login ----
    /** Resolves with {username, displayName, roles[], csrfToken, mustChangePassword, mode}. 401 = wrong user name or password, 429 = locked. */
    login: async (username, password) => {
      const me = (await request('POST', '/auth/login', { username, password })).data;
      csrf = me?.csrfToken ?? null;
      return me;
    },
    /** The current login, or an ApiError of kind unauthenticated. */
    me: async () => {
      const me = (await request('GET', '/auth/me')).data;
      csrf = me?.csrfToken ?? null;
      return me;
    },
    logout: async () => {
      try { await request('POST', '/auth/logout'); } finally { csrf = null; }
    },
    changePassword: async (oldPassword, newPassword) => { await request('POST', '/auth/password', { oldPassword, newPassword }); },
    // ---- user administration (ADMIN) ----
    listUsers: async () => (await request('GET', '/admin/users')).data ?? [],
    createUser: async (body) => (await request('POST', '/admin/users', body)).data,
    updateUser: async (id, body) => (await request('PUT', `/admin/users/${encodeURIComponent(id)}`, body)).data,
    resetUserPassword: async (id, password) => { await request('POST', `/admin/users/${encodeURIComponent(id)}/password`, { password }); },
    unlockUser: async (id) => { await request('POST', `/admin/users/${encodeURIComponent(id)}/unlock`); },
    /** {total, limit, offset, entries[]} newest first. Filters: from, to (ISO), actor, action (may end with *), outcome. */
    listAudit: async (f = {}) => {
      const p = new URLSearchParams();
      for (const [k, v] of Object.entries(f)) if (v !== undefined && v !== null && String(v).trim() !== '') p.set(k, String(v).trim());
      const qs = p.toString();
      return (await request('GET', '/admin/audit' + (qs ? `?${qs}` : ''))).data;
    },
    // ---- consents, forms, sessions ----
    listFormVersions: async () => (await request('GET', '/form-versions')).data ?? [],
    /** {enabled, source}. A server without the lookup (or an older one) simply means: no search panel. */
    patientConfig: async () => { try { return (await request('GET', '/patients/config')).data ?? { enabled: false }; } catch (e) { if (e?.kind === 'unauthenticated') throw e; return { enabled: false }; } },
    /** body: {caseNumber} or {familyName, givenName?, birthDate 'YYYY-MM-DD'}. Resolves {patients:[{patientId, patientRef, caseNumber, familyName, givenName, birthDate, sex}], truncated}. */
    searchPatients: async (body) => (await request('POST', '/patients/search', body)).data,
    /** Pre-check, advice only. Resolves {checked, state NONE|VALID|INVALID, target, signedAt, accepted, declined, withdrawn, message}; checked=false means "could not look". */
    consentStatus: async (patientRef, formVersionId) => (await request('POST', '/patients/consent-status', { patientRef, formVersionId })).data,
    /** Staff start the Widerruf of a complete consent. Resolves {sessionId, formVersionId, expiresAt}. */
    startRevocation: async (consentId) => (await request('POST', `/consents/${encodeURIComponent(consentId)}/revocation`)).data,
    startSession: async (body) => (await request('POST', '/sessions', body)).data,
    getForm: async (sessionId) => (await request('GET', `/sessions/${encodeURIComponent(sessionId)}/form`)).data,
    listConsents: async ({ state, q, limit } = {}) => {
      const p = new URLSearchParams();
      if (state) p.set('state', state);
      if (q && q.trim()) p.set('q', q.trim());
      if (limit) p.set('limit', String(limit));
      const qs = p.toString();
      return (await request('GET', '/consents' + (qs ? `?${qs}` : ''))).data ?? [];
    },
    /** Summary, signed text (HTML) and both signatures, for the detail page and the printed copy. */
    getDocument: async (consentId) => (await request('GET', `/consents/${encodeURIComponent(consentId)}/document`)).data,
    /** Resolves with {consentId, workflowState, replay}. 201 and 200 (replay) are both success. */
    countersign: async (consentId, body) =>
      (await request('POST', `/consents/${encodeURIComponent(consentId)}/countersignature`, body)).data,
    /** The FHIR Consent as an object. */
    getFhir: async (consentId) => (await request('GET', `/consents/${encodeURIComponent(consentId)}/fhir`, undefined, 'application/fhir+json, application/json')).data,
    /** {sha256, sealed, sealDescription, createdAt, size}. Creates the PDF on the first call; 409 while a signature is missing. */
    getPdfInfo: async (consentId) => (await request('GET', `/consents/${encodeURIComponent(consentId)}/pdf/info`)).data,
    /** Address of the PDF itself, for a download link. */
    pdfUrl: (consentId) => `${baseUrl}/consents/${encodeURIComponent(consentId)}/pdf`,
    /** Is this exact file a PDF this system created? Resolves with {known, sha256, consentId, createdAt, sealed}. */
    verifyPdf: async (file) => {
      const form = new FormData();
      form.append('file', file);
      return (await request('POST', '/documents/verify', form)).data;
    },
    // ---- admin ----
    adminListVersions: async () => (await request('GET', '/admin/form-versions')).data ?? [],
    adminGetVersion: async (id) => (await request('GET', `/admin/form-versions/${encodeURIComponent(id)}`)).data,
    /** Step 1: upload as a draft. Resolves with {version, warnings}. */
    adminCreateDraft: async (template, profile, templateKey, ageRange = {}, signerRole = 'PATIENT') => {
      const form = new FormData();
      form.append('template', template);
      form.append('profile', profile);
      if (templateKey) form.append('templateKey', templateKey);
      if (ageRange.minAgeYears != null) form.append('minAgeYears', String(ageRange.minAgeYears));
      if (ageRange.maxAgeYears != null) form.append('maxAgeYears', String(ageRange.maxAgeYears));
      if (signerRole && signerRole !== 'PATIENT') form.append('signerRole', signerRole);
      return (await request('POST', '/admin/form-drafts', form)).data;
    },
    /** The age range a form is meant for; both limits optional (null). Allowed in every status. */
    adminSetAgeRange: async (id, minAgeYears, maxAgeYears) => (await request('PUT', `/admin/form-versions/${encodeURIComponent(id)}/age-range`, { minAgeYears, maxAgeYears })).data,
    /** Who signs the form: 'PATIENT' or 'GUARDIAN' (legal representatives of a minor). Allowed in every status. */
    adminSetSignerRole: async (id, signerRole) => (await request('PUT', `/admin/form-versions/${encodeURIComponent(id)}/signer-role`, { signerRole })).data,
    adminCopy: async (id) => (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/copy`)).data,
    /** body: {rules: [{code, durationYears, inclusiveEndDay}]} */
    adminSetValidity: async (id, body) => (await request('PUT', `/admin/form-versions/${encodeURIComponent(id)}/validity`, body)).data,
    /** Resolves with {version, blocks, questions, dryRuns, warnings}; 422 with problems when not possible. */
    adminActivate: async (id, { retireOthers = false, rememberInCatalog = true, placeholderReason } = {}) =>
      (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/activate`,
        placeholderReason ? { retireOthers, rememberInCatalog, placeholderReason } : { retireOthers, rememberInCatalog })).data,
    adminDeleteDraft: async (id) => { await request('DELETE', `/admin/form-versions/${encodeURIComponent(id)}`); },
    adminRetire: async (id) => (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/retire`)).data,
    adminReactivate: async (id) => (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/reactivate`)).data,
    adminPreview: async (id) => (await request('GET', `/admin/form-versions/${encodeURIComponent(id)}/preview`)).data,
    listWithdrawalTemplates: async () => (await request('GET', '/admin/gics-withdrawal-templates')).data ?? [],
    putWithdrawalTemplate: async (slot, file, placeholderReason) =>
      (await request('PUT', `/admin/gics-withdrawal-templates/${encodeURIComponent(slot)}${placeholderReason ? `?placeholderReason=${encodeURIComponent(placeholderReason)}` : ''}`, file)).data,
    deleteWithdrawalTemplate: async (slot) => { await request('DELETE', `/admin/gics-withdrawal-templates/${encodeURIComponent(slot)}`); },
    listCatalog: async () => (await request('GET', '/admin/policy-validity')).data ?? [],
    putCatalog: async (entry) => (await request('PUT', '/admin/policy-validity', entry)).data,
    deleteCatalog: async (code) => { await request('DELETE', `/admin/policy-validity?code=${encodeURIComponent(code)}`); },
    exportCatalog: async () => (await request('GET', '/admin/policy-validity/export')).data ?? [],
    importCatalog: async (rules, replace = false) => (await request('POST', '/admin/policy-validity/import', { rules, replace })).data,
    /** {enabled, target, description, pending, sent, failed, maxAttempts, records[]} */
    getDelivery: async () => (await request('GET', '/admin/delivery')).data,
    retryDelivery: async (consentId) => (await request('POST', `/admin/delivery/${encodeURIComponent(consentId)}/retry`)).data,
    /** {ok, message}. Always resolves when the server answers: ok says whether the target answered. */
    testDelivery: async () => (await request('POST', '/admin/delivery/test')).data,
    listSessions: async () => (await request('GET', '/sessions')).data ?? [],
    cancelSession: async (sessionId) => (await request('POST', `/sessions/${encodeURIComponent(sessionId)}/cancel`)).data,
    /** Resolves with {consentId, status, replay}. 201 and 200 (replay) are both success. */
    submit: async (sessionId, submission) =>
      (await request('POST', `/sessions/${encodeURIComponent(sessionId)}/submission`, submission)).data,
  };
}
