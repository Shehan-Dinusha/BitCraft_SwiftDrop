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

export interface RecentDay {
  /** yyyy-MM-dd, as the API takes it. */
  iso: string;
  /** "Today", "Yesterday", then "Tue 1 Dec". */
  label: string;
  /** "Saturday, Dec 5, 2026". */
  longLabel: string;
}

/** Today in Sri Lanka as yyyy-MM-dd. */
export const colomboIsoToday = (now: Date = new Date()) => isoDay.format(now);

/** The label for any yyyy-MM-dd day: "Saturday, Dec 5, 2026". */
export const longDayLabel = (iso: string) => longDay.format(new Date(`${iso}T00:00:00Z`));

/** Today and the days before it, newest first, counted in Sri Lanka time. */
export function recentDays(count: number, now: Date = new Date()): RecentDay[] {
  const [y, m, d] = colomboIsoToday(now).split('-').map(Number);
  return Array.from({ length: count }, (_, back) => {
    // Midnight UTC of that calendar day: safe to format with timeZone UTC, no DST in Sri Lanka anyway.
    const day = new Date(Date.UTC(y, m - 1, d - back));
    const iso = day.toISOString().slice(0, 10);
    const label =
      back === 0 ? 'Today' : back === 1 ? 'Yesterday' : `${weekday.format(day)} ${dayMonth.format(day)}`;
    return { iso, label, longLabel: longDay.format(day) };
  });
}
