import { useCallback, useEffect, useImperativeHandle, useRef, useState } from 'react';
import { ASPECT, buildDynamics, clamp01, collectDevice, drawStrokes, dynamicsPoint, dynamicsStatus, exportPngBase64, isSigned } from './signature.js';
import { getPad, padConnected, padDevice, padSample } from './padBridge.js';

/**
 * Touch/pen/mouse signature field. `ref` gives {clear(), undo(), toPngBase64(), dynamics()}; `onChange(signed)` tells
 * the parent whether there is enough ink to count as a signature. `dynamics` is the server's setting for recording how the
 * signature is written (form.signatureDynamics); without it, or with enabled false, nothing but the image is kept.
 */
export default function SignaturePad({ ref, onChange, disabled = false, label, dynamics: cfg }) {
  const canvasRef = useRef(null);
  const strokesRef = useRef([]);
  const drawingRef = useRef(false);
  const [hasInk, setHasInk] = useState(false);
  const dyn = !!cfg?.enabled;
  const source = cfg?.source ?? 'auto';
  const [pad, setPad] = useState(false); // an external signature pad is connected and in use
  const t0Ref = useRef(null);
  const startedRef = useRef(null);
  const endedRef = useRef(null);
  const typeRef = useRef(null);
  const viaPadRef = useRef(false);
  const padPointRef = useRef(null);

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

  const resetDynamics = () => { t0Ref.current = null; startedRef.current = null; endedRef.current = null; typeRef.current = null; viaPadRef.current = false; };

  // an external signature pad (source pad, or auto when one is connected)
  useEffect(() => {
    if (!dyn || source === 'pointer') { setPad(false); return undefined; }
    let stop = null;
    let alive = true;
    (async () => {
      if (!(await padConnected())) { if (alive) setPad(false); return; }
      if (!alive) return;
      const bridge = getPad();
      setPad(true);
      const onSample = (raw) => {
        if (disabled || !raw) return;
        const sm = padSample(raw);
        const now = performance.now();
        if (raw.phase === 'down') {
          if (t0Ref.current === null) { t0Ref.current = now; startedRef.current = new Date().toISOString(); }
          typeRef.current = 'pen';
          viaPadRef.current = true;
          const t = typeof sm.t === 'number' ? sm.t : now - t0Ref.current;
          padPointRef.current = true;
          strokesRef.current = [...strokesRef.current, [dynamicsPoint(sm.x, sm.y, t, sm.e)]];
          redraw();
        } else if (raw.phase === 'move' && padPointRef.current) {
          const strokes = strokesRef.current;
          if (strokes.length === 0) return;
          const t = typeof sm.t === 'number' ? sm.t : now - t0Ref.current;
          strokes[strokes.length - 1].push(dynamicsPoint(sm.x, sm.y, t, sm.e));
          redraw();
        } else if (raw.phase === 'up') {
          padPointRef.current = false;
          endedRef.current = new Date().toISOString();
          report();
        }
      };
      bridge.start(onSample);
      stop = () => { try { bridge.stop(); } catch { /* already stopped */ } };
    })();
    return () => { alive = false; stop?.(); };
  }, [dyn, source, disabled, redraw, report]);

  useImperativeHandle(ref, () => ({
    clear() {
      strokesRef.current = [];
      resetDynamics();
      redraw();
      report();
    },
    undo() {
      strokesRef.current = strokesRef.current.slice(0, -1);
      if (strokesRef.current.length === 0) resetDynamics();
      redraw();
      report();
    },
    toPngBase64: () => exportPngBase64(strokesRef.current),
    /** The data for `signature.dynamics`, or null: switched off, nothing recorded, or recorded from a source the server does not use. */
    dynamics() {
      if (!dyn || strokesRef.current.length === 0) return null;
      const fromPad = viaPadRef.current;
      if ((source === 'pad' && !fromPad) || (source === 'pointer' && fromPad)) return null;
      const rect = canvasRef.current?.getBoundingClientRect();
      const extra = { padWidthPx: Math.round(rect?.width ?? 0), padHeightPx: Math.round(rect?.height ?? 0), startedAt: startedRef.current, endedAt: endedRef.current };
      const device = { ...collectDevice(window, extra), ...(fromPad ? padDevice() : {}) };
      return buildDynamics(strokesRef.current, { source: fromPad ? 'pad' : 'pointer', pointerType: typeRef.current, device, capture: cfg });
    },
  }), [redraw, report, dyn, source, cfg]);

  const point = (e) => {
    const rect = canvasRef.current.getBoundingClientRect();
    const x = clamp01((e.clientX - rect.left) / rect.width);
    const y = clamp01((e.clientY - rect.top) / rect.height);
    if (!dyn || t0Ref.current === null) return { x, y };
    return dynamicsPoint(x, y, e.timeStamp - t0Ref.current, e);
  };

  const down = (e) => {
    if (disabled || pad) return; // with a signature pad in use, the screen does not take the signature
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.preventDefault();
    if (dyn && t0Ref.current === null) { t0Ref.current = e.timeStamp; startedRef.current = new Date().toISOString(); }
    if (dyn && typeRef.current === null) typeRef.current = e.pointerType;
    canvasRef.current.setPointerCapture(e.pointerId);
    drawingRef.current = true;
    strokesRef.current = [...strokesRef.current, [point(e)]];
    redraw();
  };

  const move = (e) => {
    if (!drawingRef.current) return;
    e.preventDefault();
    const strokes = strokesRef.current;
    // every intermediate sample of a pen, when the browser offers them and the server wants them
    const list = dyn && cfg?.coalesced !== false && typeof e.getCoalescedEvents === 'function' ? e.getCoalescedEvents() : [];
    const last = strokes[strokes.length - 1];
    if (list.length > 0) for (const ce of list) last.push(point(ce)); else last.push(point(e));
    redraw();
  };

  const up = (e) => {
    if (!drawingRef.current) return;
    drawingRef.current = false;
    try { canvasRef.current.releasePointerCapture(e.pointerId); } catch { /* already released */ }
    if (dyn) endedRef.current = new Date().toISOString();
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
      {dyn && (
        <div className="sigpad-dyn" data-testid="dyn-info">
          <p className="muted" data-testid="dyn-status">{dynamicsStatus(source, pad)}</p>
          {cfg.notice && <p className="muted" data-testid="dyn-notice">{cfg.notice}</p>}
        </div>
      )}
    </div>
  );
}
