/**
 * Connection to an external signature pad that is plugged into the tablet.
 *
 * A pad that the tablet treats as an ordinary pen input needs nothing from here: it shows up as pointerType "pen" and is
 * recorded like a pen on the screen. A pad with its own driver or SDK (LCD pads) is connected by a small piece of code of the
 * deployment that sets `window.eConsentPad`:
 *
 *   window.eConsentPad = {
 *     connected(): boolean | Promise<boolean>,
 *     info(): { vendor, model, serial, firmware, resolution, pressureLevels, sampleRateHz },   // all optional, shown as text
 *     start(onSample), stop(),
 *   }
 *   onSample({ phase: 'down' | 'move' | 'up', x, y, pressure, tiltX, tiltY, twist, t })
 *      x and y 0..1 of the pad, pressure 0..1, tilt and twist in degrees, t in ms (optional: the arrival time is used).
 *
 * Nothing in this file talks to hardware; it only defines how a pad reports to the app.
 */
export const getPad = (win = window) => {
  const b = win?.eConsentPad;
  return b && typeof b.start === 'function' && typeof b.stop === 'function' ? b : null;
};

export async function padConnected(win = window) {
  const b = getPad(win);
  if (!b) return false;
  try { return !!(await b.connected?.()); } catch { return false; }
}

/** The device entries for a pad (text values, keys as the server knows them). */
export function padDevice(win = window) {
  const b = getPad(win);
  let i = {};
  try { i = b?.info?.() ?? {}; } catch { i = {}; }
  const m = { padVendor: i.vendor, padModel: i.model, padSerial: i.serial, padFirmware: i.firmware,
    padResolution: i.resolution, padPressureLevels: i.pressureLevels, padSampleRateHz: i.sampleRateHz };
  const out = {};
  for (const [k, v] of Object.entries(m)) if (v !== undefined && v !== null && v !== '') out[k] = String(v);
  return out;
}

const clamp01 = (v) => Math.min(1, Math.max(0, Number.isFinite(v) ? v : 0));

/** A sample of the pad as the values {x, y, e} that SignaturePad turns into a point. */
export function padSample(s) {
  return { x: clamp01(s.x), y: clamp01(s.y), t: s.t, e: { pressure: clamp01(s.pressure ?? 0), tiltX: s.tiltX ?? 0, tiltY: s.tiltY ?? 0, twist: s.twist ?? 0 } };
}
