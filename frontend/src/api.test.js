import { describe, expect, it } from 'vitest';
import { ApiError, createApi, kindForStatus } from './api.js';

const reply = (status, body) => async () => ({
  ok: status >= 200 && status < 300,
  status,
  text: async () => (body === undefined ? '' : typeof body === 'string' ? body : JSON.stringify(body)),
});

describe('createApi', () => {
  it('sends JSON and returns the body on 201 and on the 200 replay', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => {
      calls.push({ url, init });
      return reply(200, { consentId: 'c1', status: 'READY', replay: true })();
    });
    const r = await api.submit('s 1', { idempotencyKey: 'k' });
    expect(r).toEqual({ consentId: 'c1', status: 'READY', replay: true });
    expect(calls[0].url).toBe('http://x/sessions/s%201/submission');
    expect(calls[0].init.method).toBe('POST');
    expect(calls[0].init.headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(calls[0].init.body)).toEqual({ idempotencyKey: 'k' });
  });

  it('GET requests carry no body and no content type', async () => {
    let seen;
    const api = createApi('http://x', async (url, init) => { seen = init; return reply(200, [])(); });
    expect(await api.listFormVersions()).toEqual([]);
    expect(seen.body).toBeUndefined();
    expect(seen.headers['Content-Type']).toBeUndefined();
  });

  it('maps the status codes the backend uses to kinds', () => {
    expect(['404', '409', '410', '422', '400', '500', '503', '418'].map((s) => kindForStatus(Number(s))))
      .toEqual(['not_found', 'conflict', 'expired', 'rejected', 'bad_request', 'server', 'server', 'http']);
  });

  it('turns a 422 ProblemDetail into an ApiError with the problems list', async () => {
    const api = createApi('http://x', reply(422, {
      title: 'Unprocessable Content', detail: 'The submission is not complete or not valid',
      problems: [{ code: 'MISSING_ANSWER', moduleKey: 'Q1', message: 'No answer' }],
    }));
    const e = await api.submit('s', {}).catch((x) => x);
    expect(e).toBeInstanceOf(ApiError);
    expect(e.kind).toBe('rejected');
    expect(e.status).toBe(422);
    expect(e.problems[0].code).toBe('MISSING_ANSWER');
  });

  it('a network failure is kind "network", so the caller can retry with the same key', async () => {
    const api = createApi('http://x', async () => { throw new TypeError('Failed to fetch'); });
    const e = await api.getForm('s').catch((x) => x);
    expect(e.kind).toBe('network');
    expect(e.detail).toContain('Failed to fetch');
  });

  it('an error page that is not JSON still gives a clean ApiError', async () => {
    const api = createApi('http://x', reply(502, '<html>Bad gateway</html>'));
    const e = await api.getForm('s').catch((x) => x);
    expect(e.kind).toBe('server');
    expect(e.problems).toEqual([]);
  });

  it('listConsents builds the query and skips empty filters', async () => {
    const urls = [];
    const api = createApi('http://x', async (url) => { urls.push(url); return reply(200, [])(); });
    await api.listConsents({});
    await api.listConsents({ state: 'COMPLETE', q: ' Max M ', limit: 50 });
    expect(urls[0]).toBe('http://x/consents');
    expect(urls[1]).toBe('http://x/consents?state=COMPLETE&q=Max+M&limit=50');
  });

  it('countersign posts to the consent and getDocument escapes the id', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push({ url, init }); return reply(201, { consentId: 'c/1', workflowState: 'COMPLETE', replay: false })(); });
    const r = await api.countersign('c/1', { idempotencyKey: 'k' });
    expect(r.workflowState).toBe('COMPLETE');
    expect(calls[0].url).toBe('http://x/consents/c%2F1/countersignature');
    expect(calls[0].init.method).toBe('POST');
    await api.getDocument('c/1');
    expect(calls[1].url).toBe('http://x/consents/c%2F1/document');
  });

  it('cancelSession posts without a body', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push({ url, init }); return reply(200, { state: 'CANCELLED' })(); });
    await api.cancelSession('s1');
    expect(calls[0].url).toBe('http://x/sessions/s1/cancel');
    expect(calls[0].init.body).toBeUndefined();
  });

  it('startRevocation posts to the consent and returns the new session', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push({ url, init }); return reply(201, { sessionId: 's9' })(); });
    expect(await api.startRevocation('c/1')).toEqual({ sessionId: 's9' });
    expect(calls[0].url).toBe('http://x/consents/c%2F1/revocation');
    expect(calls[0].init.method).toBe('POST');
  });

  it('getFhir asks for application/fhir+json, which is all the endpoint produces', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push({ url, init }); return reply(200, { resourceType: 'Consent' })(); });
    expect((await api.getFhir('c1')).resourceType).toBe('Consent');
    expect(calls[0].init.headers.Accept).toContain('application/fhir+json');
  });

  it('verifyPdf sends the file as multipart without a JSON content type', async () => {
    const calls = [];
    const api = createApi('http://x', async (url, init) => { calls.push({ url, init }); return reply(200, { known: true, sha256: 'ab' })(); });
    const r = await api.verifyPdf(new Blob(['%PDF-x'], { type: 'application/pdf' }));
    expect(r.known).toBe(true);
    expect(calls[0].url).toBe('http://x/documents/verify');
    expect(calls[0].init.body).toBeInstanceOf(FormData);
    expect(calls[0].init.headers['Content-Type']).toBeUndefined();
  });

  it('getPdfInfo and pdfUrl address the consent', async () => {
    const api = createApi('http://x', async (url) => reply(200, { sha256: 'ab', url })());
    expect((await api.getPdfInfo('c/1')).url).toBe('http://x/consents/c%2F1/pdf/info');
    expect(api.pdfUrl('c/1')).toBe('http://x/consents/c%2F1/pdf');
  });
});
