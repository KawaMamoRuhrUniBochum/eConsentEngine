import { useCallback, useEffect, useRef, useState } from 'react';

/** Loads data when the component appears and on demand; optionally again every `everyMs`. Never sets state after unmount. */
export function useLoad(fn, deps, everyMs = 0) {
  const [state, setState] = useState({ data: null, error: null, loading: true });
  const alive = useRef(true);
  const fnRef = useRef(fn);
  fnRef.current = fn;
  const reload = useCallback(async (quiet = false) => {
    if (!quiet) setState((s) => ({ ...s, loading: true, error: null }));
    try {
      const data = await fnRef.current();
      if (alive.current) setState({ data, error: null, loading: false });
    } catch (error) {
      if (alive.current) setState((s) => ({ data: quiet ? s.data : null, error, loading: false }));
    }
  }, []);
  useEffect(() => {
    alive.current = true;
    reload();
    const timer = everyMs ? setInterval(() => reload(true), everyMs) : null;
    return () => { alive.current = false; if (timer) clearInterval(timer); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);
  return { ...state, reload };
}
