import { describe, expect, it } from 'vitest';
import type { CashHandoverResponse } from '@/services/api/cashApi';
import { handoverState, lkr, parseAmount, unbankedAge } from './cashDisplay';

const handover = (over: Partial<CashHandoverResponse>) =>
  ({ status: 'COUNTED', expectedAmount: 770, ...over }) as CashHandoverResponse;

describe('cashDisplay', () => {
  it('shows the difference of a short or over handover, and the amount of a matching one', () => {
    expect(handoverState(handover({ status: 'SUBMITTED' }))).toEqual({
      state: 'pending',
      amount: 770
    });
    expect(handoverState(handover({ difference: -70 }))).toEqual({ state: 'shortage', amount: 70 });
    expect(handoverState(handover({ difference: 30 }))).toEqual({ state: 'excess', amount: 30 });
    expect(handoverState(handover({ difference: 0 }))).toEqual({
      state: 'handed-over',
      amount: 770
    });
  });

  it('reads amounts with separators and refuses anything else', () => {
    expect(parseAmount('1,340.50')).toBe(1340.5);
    expect(parseAmount('0')).toBe(0);
    for (const bad of ['', 'abc', '-5', '1.234', '1e3']) expect(parseAmount(bad)).toBeNull();
  });

  it('formats amounts with two decimals', () => {
    expect(lkr(1340)).toBe('LKR 1,340.00');
  });

  it('says how long the oldest unbanked fee has waited, stale after two days', () => {
    const now = new Date('2026-11-29T12:00:00Z');
    expect(unbankedAge(null, now)).toBeNull();
    expect(unbankedAge('2026-11-29T11:30:00Z', now)).toEqual({ label: 'Under 1 h', stale: false });
    expect(unbankedAge('2026-11-29T07:00:00Z', now)).toEqual({ label: '5 h', stale: false });
    expect(unbankedAge('2026-11-28T10:00:00Z', now)).toEqual({ label: '1 day', stale: false });
    expect(unbankedAge('2026-11-27T11:00:00Z', now)).toEqual({ label: '2 days', stale: true });
  });
});
