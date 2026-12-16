import { useCallback, useEffect, useImperativeHandle, useRef, useState } from 'react';
import { ASPECT, clamp01, drawStrokes, exportPngBase64, isSigned } from './signature.js';

/**
 * Touch/pen/mouse signature field. `ref` gives {clear(), undo(), toPngBase64()}; `onChange(signed)` tells
 * the parent whether there is enough ink to count as a signature.
 */
export default function SignaturePad({ ref, onChange, disabled = false, label }) {
  const canvasRef = useRef(null);
  const strokesRef = useRef([]);
  const drawingRef = useRef(false);
  const [hasInk, setHasInk] = useState(false);

  const redraw = useCallback(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    const w = Math.max(1, Math.round(rect.width * dpr));
    const h = Math.max(1, Math.round(rect.height * dpr));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
    }
    const ctx = canvas.getContext('2d');
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    drawStrokes(ctx, strokesRef.current, canvas.width, canvas.height, Math.max(2, rect.width * 0.0045) * dpr);
  }, []);

  const report = useCallback(() => {
    const signed = isSigned(strokesRef.current);
    setHasInk(strokesRef.current.length > 0);
    onChange?.(signed);
  }, [onChange]);

  useEffect(() => {
    redraw();
    const canvas = canvasRef.current;
    const ro = new ResizeObserver(redraw);
    ro.observe(canvas);
    return () => ro.disconnect();
  }, [redraw]);

  useImperativeHandle(ref, () => ({
    clear() {
      strokesRef.current = [];
      redraw();
      report();
    },
    undo() {
      strokesRef.current = strokesRef.current.slice(0, -1);
      redraw();
      report();
    },
    toPngBase64: () => exportPngBase64(strokesRef.current),
  }), [redraw, report]);

  const point = (e) => {
    const rect = canvasRef.current.getBoundingClientRect();
    return { x: clamp01((e.clientX - rect.left) / rect.width), y: clamp01((e.clientY - rect.top) / rect.height) };
  };

  const down = (e) => {
    if (disabled) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.preventDefault();
    canvasRef.current.setPointerCapture(e.pointerId);
    drawingRef.current = true;
    strokesRef.current = [...strokesRef.current, [point(e)]];
    redraw();
  };

  const move = (e) => {
    if (!drawingRef.current) return;
    e.preventDefault();
    const strokes = strokesRef.current;
    strokes[strokes.length - 1].push(point(e));
    redraw();
  };

  const up = (e) => {
    if (!drawingRef.current) return;
    drawingRef.current = false;
    try { canvasRef.current.releasePointerCapture(e.pointerId); } catch { /* already released */ }
    report();
  };

  return (
    <div className="sigpad">
      <div className="sigpad-box" style={{ aspectRatio: String(ASPECT) }}>
        <canvas
          ref={canvasRef}
          role="img"
          aria-label={label}
          data-testid="signature-canvas"
          onPointerDown={down}
          onPointerMove={move}
          onPointerUp={up}
          onPointerCancel={up}
        />
        {!hasInk && <span className="sigpad-hint" aria-hidden="true">Hier mit dem Finger oder Stift unterschreiben</span>}
        <span className="sigpad-line" aria-hidden="true" />
      </div>
    </div>
  );
}
