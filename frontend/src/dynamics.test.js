import { describe, expect, it } from 'vitest';
import { buildDynamics, collectDevice, dynamicsPoint, dynamicsStatus, POINT_FIELDS } from './signature.js';
import { getPad, padConnected, padDevice, padSample } from './padBridge.js';
import { buildSubmission } from './answers.js';

const stroke = (n, ev = {}) => Array.from({ length: n }, (_, i) => dynamicsPoint(0.1 + i * 0.05, 0.5, i * 16.7, { pressure: 0.2 + i * 0.1, tiltX: 30, tiltY: -10, twist: 5, width: 2, height: 3, ...ev }));

describe('recording how a signature is written', () => {
  it('a point has nine numbers in the order the server expects', () => {
    expect(POINT_FIELDS).toEqual(['x', 'y', 't', 'pressure', 'tiltX', 'tiltY', 'twist', 'contactWidth', 'contactHeight']);
    const d = buildDynamics([stroke(3)], { source: 'pointer', pointerType: 'pen', device: {}, capture: {} });
    expect(d.strokes[0]).toHaveLength(3);
    expect(d.strokes[0][1]).toEqual([0.15, 0.5, 16.7, 0.3, 30, -10, 5, 2, 3]);
  });

  it('values are rounded to keep the data small', () => {
    const p = dynamicsPoint(0.123456, 0.5, 12.3456, { pressure: 0.123456, tiltX: 30.6, width: 2.555 });
    expect(p).toMatchObject({ t: 12.3, p: 0.123, tx: 31, cw: 2.6 });
  });

  it('missing values from the device become 0, never NaN', () => {
    const p = dynamicsPoint(0.1, 0.1, 5, {});
    expect([p.p, p.tx, p.ty, p.tw, p.cw, p.ch]).toEqual([0, 0, 0, 0, 0, 0]);
    expect(Number.isNaN(dynamicsPoint(0.1, 0.1, NaN, { pressure: NaN }).t)).toBe(false);
  });

  it('a group the server switched off is not sent', () => {
    const d = buildDynamics([stroke(3)], { source: 'pointer', pointerType: 'pen', device: { userAgent: 'x' }, capture: { pressure: false, tilt: false, twist: false, contactSize: false, deviceInfo: false } });
    for (const p of d.strokes[0]) expect(p.slice(3)).toEqual([0, 0, 0, 0, 0, 0]);
    expect(d.device).toEqual({});
    expect(d.strokes[0][2][0]).toBe(0.2); // position stays
  });

  it('strokes without a time are not sent (drawn before recording started)', () => {
    expect(buildDynamics([[{ x: 0.1, y: 0.1 }, { x: 0.2, y: 0.2 }]], { source: 'pointer', pointerType: 'pen', capture: {} })).toBeNull();
    expect(buildDynamics([], { source: 'pointer', pointerType: 'pen', capture: {} })).toBeNull();
  });

  it('source and pointer type', () => {
    expect(buildDynamics([stroke(2)], { source: 'pad', pointerType: 'pen', capture: {} }).source).toBe('pad');
    expect(buildDynamics([stroke(2)], { source: 'pointer', pointerType: 'pen', capture: {} }).source).toBe('pointer-events');
    expect(buildDynamics([stroke(2)], { source: 'pointer', pointerType: 'laser', capture: {} }).pointerType).toBe('touch');
  });

  it('device info: text values, extras added, empty ones left out', () => {
    const win = { navigator: { userAgent: 'UA', platform: 'Win32' }, screen: { width: 1280, height: 800 }, devicePixelRatio: 2 };
    const d = collectDevice(win, { padWidthPx: 640, startedAt: '2026-12-26T10:00:00Z', endedAt: null, x: '' });
    expect(d).toMatchObject({ userAgent: 'UA', platform: 'Win32', screen: '1280x800', pixelRatio: '2', padWidthPx: '640', startedAt: '2026-12-26T10:00:00Z' });
    expect(d).not.toHaveProperty('endedAt');
    expect(d).not.toHaveProperty('x');
  });

  it('status texts', () => {
    expect(dynamicsStatus('auto', true)).toMatch(/pad verbunden/i);
    expect(dynamicsStatus('pad', false)).toMatch(/Kein Unterschriftenpad/);
    expect(dynamicsStatus('pointer', false)).toMatch(/aufgezeichnet/);
  });

  it('the submission carries dynamics only when there are some', () => {
    const base = { blocks: [], answers: {}, signerName: ' A ', signatureBase64: 'AAA', signedAt: 't', idempotencyKey: 'k' };
    expect(buildSubmission(base).signature).not.toHaveProperty('dynamics');
    const dyn = { source: 'pad', pointerType: 'pen', device: {}, strokes: [[[0, 0, 0, 0, 0, 0, 0, 0, 0]]] };
    expect(buildSubmission({ ...base, dynamics: dyn }).signature.dynamics).toBe(dyn);
    const two = buildSubmission({ ...base, second: { signerName: 'B', signatureBase64: 'BBB', dynamics: dyn } });
    expect(two.secondSignature.dynamics).toBe(dyn);
    expect(buildSubmission({ ...base, second: { signerName: 'B', signatureBase64: 'BBB' } }).secondSignature).not.toHaveProperty('dynamics');
  });
});

describe('external signature pad', () => {
  const pad = (over = {}) => ({ start() {}, stop() {}, connected: () => true, info: () => ({ vendor: 'Wacom', model: 'STU-540', serial: 'S1', pressureLevels: 1024 }), ...over });

  it('no bridge: no pad', async () => {
    expect(getPad({})).toBeNull();
    expect(await padConnected({})).toBe(false);
    expect(getPad({ eConsentPad: { start() {} } })).toBeNull(); // stop is missing
  });

  it('connected, also when it answers with a promise; an error counts as not connected', async () => {
    expect(await padConnected({ eConsentPad: pad() })).toBe(true);
    expect(await padConnected({ eConsentPad: pad({ connected: async () => true }) })).toBe(true);
    expect(await padConnected({ eConsentPad: pad({ connected: () => false }) })).toBe(false);
    expect(await padConnected({ eConsentPad: pad({ connected: () => { throw new Error('usb'); } }) })).toBe(false);
  });

  it('device entries use the names the server knows, as text', () => {
    expect(padDevice({ eConsentPad: pad() })).toEqual({ padVendor: 'Wacom', padModel: 'STU-540', padSerial: 'S1', padPressureLevels: '1024' });
    expect(padDevice({ eConsentPad: pad({ info: () => { throw new Error('x'); } }) })).toEqual({});
    expect(padDevice({})).toEqual({});
  });

  it('a sample is normalised', () => {
    const s = padSample({ x: 1.4, y: -0.2, pressure: 2, tiltX: 12 });
    expect(s).toMatchObject({ x: 1, y: 0 });
    expect(s.e.pressure).toBe(1);
    expect(s.e.tiltX).toBe(12);
    expect(padSample({ x: NaN, y: 0.5 }).x).toBe(0);
  });
});
