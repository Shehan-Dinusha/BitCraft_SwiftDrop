import { recentDays, type RecentDay } from '@/utils/recentDays';

/** A courier sees their own deliveries for today and the 6 days before (the server enforces it). */
export const COURIER_HISTORY_DAYS = 7;

export type CourierDay = RecentDay;

/** The days a courier can look at, newest first, counted in Sri Lanka time. */
export function courierDays(now: Date = new Date()): CourierDay[] {
  return recentDays(COURIER_HISTORY_DAYS, now);
}
