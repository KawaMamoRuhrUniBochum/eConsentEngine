/**
 * Thin client for the backend REST API. Every failure becomes an ApiError with a `kind` the UI can switch on:
 *   network    the server could not be reached (retrying with the same idempotency key is safe)
 *   not_found  404, unknown session
 *   conflict   409, e.g. the session was already submitted with another key
 *   expired    410, the session ran out
 *   rejected   422, `problems` lists what is wrong ({code, moduleKey, message})
 *   bad_request 400, server 5xx, http for everything else
 */
export class ApiError extends Error {
  constructor({ kind, status = 0, title = '', detail = '', problems = [] }) {
    super(detail || title || kind);
    this.name = 'ApiError';
    this.kind = kind;
    this.status = status;
    this.title = title;
    this.detail = detail;
    this.problems = problems;
  }
}

export function kindForStatus(status) {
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
  async function request(method, path, body, accept = 'application/json') {
    let res;
    try {
      res = await fetchImpl(baseUrl + path, {
        method,
        headers: body === undefined || isForm(body)
          ? { Accept: accept }
          : { Accept: accept, 'Content-Type': 'application/json' },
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
      throw new ApiError({
        kind: kindForStatus(res.status),
        status: res.status,
        title: data?.title ?? '',
        detail: data?.detail ?? '',
        problems: Array.isArray(data?.problems) ? data.problems : [],
      });
    }
    return { status: res.status, data };
  }

  return {
    listFormVersions: async () => (await request('GET', '/form-versions')).data ?? [],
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
    adminCreateDraft: async (template, profile, templateKey) => {
      const form = new FormData();
      form.append('template', template);
      form.append('profile', profile);
      if (templateKey) form.append('templateKey', templateKey);
      return (await request('POST', '/admin/form-drafts', form)).data;
    },
    adminCopy: async (id) => (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/copy`)).data,
    /** body: {rules: [{code, durationYears, inclusiveEndDay}]} */
    adminSetValidity: async (id, body) => (await request('PUT', `/admin/form-versions/${encodeURIComponent(id)}/validity`, body)).data,
    /** Resolves with {version, blocks, questions, dryRuns, warnings}; 422 with problems when not possible. */
    adminActivate: async (id, { retireOthers = false, rememberInCatalog = true } = {}) =>
      (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/activate`, { retireOthers, rememberInCatalog })).data,
    adminDeleteDraft: async (id) => { await request('DELETE', `/admin/form-versions/${encodeURIComponent(id)}`); },
    adminRetire: async (id) => (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/retire`)).data,
    adminReactivate: async (id) => (await request('POST', `/admin/form-versions/${encodeURIComponent(id)}/reactivate`)).data,
    adminPreview: async (id) => (await request('GET', `/admin/form-versions/${encodeURIComponent(id)}/preview`)).data,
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
