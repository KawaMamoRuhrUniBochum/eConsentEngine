/**
 * Signature geometry without any DOM. A stroke is a list of points {x, y} with x in 0..1 of the pad
 * width and y in 0..1 of the pad height, so a drawing survives resizing and rotating the tablet.
 * The pad has a fixed aspect ratio (width : height = ASPECT : 1).
 */
export const ASPECT = 3.2;
export const EXPORT_WIDTH = 800;
export const EXPORT_HEIGHT = Math.round(EXPORT_WIDTH / ASPECT); // 250
/** Minimum drawn length, as a share of the pad width, before it counts as a signature (a dot or a tap does not). */
export const MIN_INK = 0.12;

/** Total path length in units of the pad width. */
export function inkLength(strokes) {
  let total = 0;
  for (const s of strokes) {
    for (let i = 1; i < s.length; i++) {
      const dx = s[i].x - s[i - 1].x;
      const dy = (s[i].y - s[i - 1].y) / ASPECT; // y is a share of the height, which is width / ASPECT
      total += Math.hypot(dx, dy);
    }
  }
  return total;
}

export const isSigned = (strokes) => inkLength(strokes) >= MIN_INK;

export const clamp01 = (v) => Math.min(1, Math.max(0, v));

/** Draws the strokes on a 2D context of the given pixel size. Smooths with quadratic curves between midpoints. */
export function drawStrokes(ctx, strokes, width, height, lineWidth) {
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.lineWidth = lineWidth;
  ctx.strokeStyle = '#111';
  ctx.fillStyle = '#111';
  for (const s of strokes) {
    if (s.length === 0) continue;
    const px = (p) => p.x * width;
    const py = (p) => p.y * height;
    if (s.length === 1) {
      ctx.beginPath();
      ctx.arc(px(s[0]), py(s[0]), lineWidth / 2, 0, Math.PI * 2);
      ctx.fill();
      continue;
    }
    ctx.beginPath();
    ctx.moveTo(px(s[0]), py(s[0]));
    for (let i = 1; i < s.length - 1; i++) {
      const mx = (px(s[i]) + px(s[i + 1])) / 2;
      const my = (py(s[i]) + py(s[i + 1])) / 2;
      ctx.quadraticCurveTo(px(s[i]), py(s[i]), mx, my);
    }
    const last = s[s.length - 1];
    ctx.lineTo(px(last), py(last));
    ctx.stroke();
  }
}

/** PNG of the signature on white, as Base64 without the data: prefix. Needs a DOM. */
export function exportPngBase64(strokes, doc = document) {
  const c = doc.createElement('canvas');
  c.width = EXPORT_WIDTH;
  c.height = EXPORT_HEIGHT;
  const ctx = c.getContext('2d');
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, c.width, c.height);
  drawStrokes(ctx, strokes, c.width, c.height, 3);
  return c.toDataURL('image/png').replace(/^data:image\/png;base64,/, '');
}

// ---------------------------------------------------------------------------------------------------------------------
// How a signature is written (biometric data). Off unless the server says so (form.signatureDynamics.enabled).
// A point of a stroke may carry t (ms since the first touch), p pressure 0..1, tx/ty tilt in degrees, tw twist in degrees,
// cw/ch contact width and height in pixels. The server keeps only the groups its properties allow and computes the summary again.
// ---------------------------------------------------------------------------------------------------------------------

/** Meaning of the nine numbers sent for a point; the server expects exactly this order. */
export const POINT_FIELDS = ['x', 'y', 't', 'pressure', 'tiltX', 'tiltY', 'twist', 'contactWidth', 'contactHeight'];

const r = (v, d) => {
  const f = 10 ** d;
  return Number.isFinite(v) ? Math.round(v * f) / f : 0;
};

/** The extra values of one pointer event (or one sample of an external pad), rounded to keep the data small. */
export function dynamicsPoint(x, y, t, e) {
  return {
    x, y, t: r(t, 1),
    p: r(e.pressure ?? 0, 3), tx: r(e.tiltX ?? 0, 0), ty: r(e.tiltY ?? 0, 0), tw: r(e.twist ?? 0, 0),
    cw: r(e.width ?? 0, 1), ch: r(e.height ?? 0, 1),
  };
}

/**
 * The object sent as `signature.dynamics`, or null when there is nothing to send. `capture` is the config of the server
 * (a group that is off is not sent). Only strokes whose points all carry a time count.
 */
export function buildDynamics(strokes, { source, pointerType, device, capture }) {
  const cap = capture ?? {};
  const kept = strokes.filter((s) => s.length > 0 && s.every((p) => typeof p.t === 'number'));
  if (kept.length === 0) return null;
  const out = kept.map((s) => s.map((p) => [
    r(p.x, 4), r(p.y, 4), p.t,
    cap.pressure === false ? 0 : (p.p ?? 0),
    cap.tilt === false ? 0 : (p.tx ?? 0), cap.tilt === false ? 0 : (p.ty ?? 0),
    cap.twist === false ? 0 : (p.tw ?? 0),
    cap.contactSize === false ? 0 : (p.cw ?? 0), cap.contactSize === false ? 0 : (p.ch ?? 0),
  ]));
  return {
    source: source === 'pad' ? 'pad' : 'pointer-events',
    pointerType: ['pen', 'touch', 'mouse'].includes(pointerType) ? pointerType : 'touch',
    device: cap.deviceInfo === false ? {} : (device ?? {}),
    strokes: out,
  };
}

/** What the browser can tell about the device, as text values; the server keeps only the entries it knows. */
export function collectDevice(win = window, extra = {}) {
  const n = win.navigator ?? {};
  const s = win.screen ?? {};
  let tz = '';
  try { tz = Intl.DateTimeFormat().resolvedOptions().timeZone ?? ''; } catch { /* no Intl */ }
  const d = {
    userAgent: String(n.userAgent ?? ''), platform: String(n.userAgentData?.platform ?? n.platform ?? ''),
    screen: `${s.width ?? 0}x${s.height ?? 0}`, pixelRatio: String(win.devicePixelRatio ?? 1), timeZone: tz,
  };
  for (const [k, v] of Object.entries(extra)) if (v !== undefined && v !== null && v !== '') d[k] = String(v);
  return d;
}

/** Short text for the tablet: which way of recording is in use. */
export function dynamicsStatus(source, padConnected) {
  if (padConnected) return 'Unterschriftenpad verbunden: Bitte unterschreiben Sie auf dem Pad.';
  if (source === 'pad') return 'Kein Unterschriftenpad verbunden: Die Unterschrift wird ohne Bewegungsdaten gespeichert.';
  return 'Bewegungsdaten der Unterschrift werden aufgezeichnet.';
}
