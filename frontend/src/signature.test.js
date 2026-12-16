import { describe, expect, it } from 'vitest';
import { ASPECT, MIN_INK, inkLength, isSigned } from './signature.js';

describe('signature geometry', () => {
  it('measures a horizontal line in pad widths', () => {
    expect(inkLength([[{ x: 0, y: 0.5 }, { x: 0.5, y: 0.5 }]])).toBeCloseTo(0.5, 6);
  });

  it('a vertical line is shorter in width units because the pad is wider than high', () => {
    expect(inkLength([[{ x: 0.5, y: 0 }, { x: 0.5, y: 1 }]])).toBeCloseTo(1 / ASPECT, 6);
  });

  it('sums over strokes and points', () => {
    const s = [
      [{ x: 0, y: 0 }, { x: 0.1, y: 0 }, { x: 0.2, y: 0 }],
      [{ x: 0.5, y: 0.5 }, { x: 0.6, y: 0.5 }],
    ];
    expect(inkLength(s)).toBeCloseTo(0.3, 6);
  });

  it('nothing, a single tap and a tiny scribble are not a signature', () => {
    expect(isSigned([])).toBe(false);
    expect(isSigned([[{ x: 0.5, y: 0.5 }]])).toBe(false);
    expect(isSigned([[{ x: 0.5, y: 0.5 }, { x: 0.52, y: 0.5 }]])).toBe(false);
  });

  it('a real stroke is', () => {
    expect(isSigned([[{ x: 0.1, y: 0.5 }, { x: 0.1 + MIN_INK + 0.01, y: 0.5 }]])).toBe(true);
  });
});
