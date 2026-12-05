import { describe, expect, it } from 'vitest';
import { courierDays } from './courierDays';

describe('courierDays', () => {
  it('lists today and the 6 days before, newest first', () => {
    const days = courierDays(new Date('2026-12-05T06:00:00Z'));
    expect(days.map((d) => d.iso)).toEqual([
      '2026-12-05',
      '2026-12-04',
      '2026-12-03',
      '2026-12-02',
      '2026-12-01',
      '2026-11-30',
      '2026-11-29'
    ]);
    expect(days[0].label).toBe('Today');
    expect(days[1].label).toBe('Yesterday');
    expect(days[2].label).toBe('Thu Dec 3');
    expect(days[0].longLabel).toBe('Saturday, Dec 5, 2026');
  });

  it('counts the day in Sri Lanka time, not UTC', () => {
    // 20:00 UTC on 4 Dec is 01:30 on 5 Dec in Colombo.
    expect(courierDays(new Date('2026-12-04T20:00:00Z'))[0].iso).toBe('2026-12-05');
  });
});
