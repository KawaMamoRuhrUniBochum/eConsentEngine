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
