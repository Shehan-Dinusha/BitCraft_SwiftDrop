/** A courier sees their own deliveries for today and the 6 days before (the server enforces it). */
export const COURIER_HISTORY_DAYS = 7;

const ZONE = 'Asia/Colombo';
const isoDay = new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }); // en-CA formats as yyyy-MM-dd
const weekday = new Intl.DateTimeFormat('en-US', { weekday: 'short', timeZone: 'UTC' });
const dayMonth = new Intl.DateTimeFormat('en-US', { day: 'numeric', month: 'short', timeZone: 'UTC' });
const longDay = new Intl.DateTimeFormat('en-US', {
  weekday: 'long',
  month: 'short',
  day: 'numeric',
  year: 'numeric',
  timeZone: 'UTC'
});

export interface CourierDay {
  /** yyyy-MM-dd, as the API takes it. */
  iso: string;
  /** "Today", "Yesterday", then "Tue 1 Dec". */
  label: string;
  /** "Saturday, Dec 5, 2026". */
  longLabel: string;
}

/** The days a courier can look at, newest first, counted in Sri Lanka time. */
export function courierDays(now: Date = new Date()): CourierDay[] {
  const [y, m, d] = isoDay.format(now).split('-').map(Number);
  return Array.from({ length: COURIER_HISTORY_DAYS }, (_, back) => {
    // Midnight UTC of that calendar day: safe to format with timeZone UTC, no DST in Sri Lanka anyway.
    const day = new Date(Date.UTC(y, m - 1, d - back));
    const iso = day.toISOString().slice(0, 10);
    const label =
      back === 0 ? 'Today' : back === 1 ? 'Yesterday' : `${weekday.format(day)} ${dayMonth.format(day)}`;
    return { iso, label, longLabel: longDay.format(day) };
  });
}
