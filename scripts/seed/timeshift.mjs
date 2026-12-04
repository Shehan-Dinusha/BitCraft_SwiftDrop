#!/usr/bin/env node
// SwiftDrop demo-data time-shift.
//
// The seeder drives every order through the real APIs, so every event is stamped
// "now": the whole history lands on one day, and a courier's pickup → in transit →
// out for delivery → delivered happen seconds apart. This script rebuilds each seeded
// order's timeline over the past ~30 days, following the courier working day that
// dispatch enforces (its working_hours and closed_days tables; standard rules below):
//
//   courier steps         working days only (Monday–Saturday, not a listed holiday), 08:00–17:00
//   booked                any day, 07:00–23:00 (a booking out of hours joins the next working day);
//                         Same day only on a working day before the 11:00 cut-off
//   booked → assigned     10 min – 2 h, given out only until the 15:00 pickup cut-off, else the
//                         next working morning; a reassignment 20 min – 2 h later
//   assigned → picked up  30 min – 4 h, the same day
//   picked up → hub       1 – 5 h, handed in at the hub by 17:00 the same day
//   hub → out for delivery  a later working morning, 08:30–10:00 (couriers check in, load and leave):
//                         Express the next working day, Standard 1–2 working days (same district)
//                         or 2–3 (between districts), so the promised day is nearly always kept;
//                         a second attempt goes out the next working morning
//   out → delivered       30 min – 5 h, before 17:00 (→ attempt failed: 1 – 6 h)
//   attempt failed → returning  1 – 8 working hours; back at the sender a working day or two later
//   booked → cancelled    10 min – 4 h
//
// Finished orders are booked 0–29 days ago (more in recent days, so charts show growth);
// orders still in progress end a realistic number of WORKING hours before now. A shop's
// parcels paid in one visit are picked up together. The promised delivery day is computed
// again from the new booking time with the order service's own rules.
//
// The order's status history gives the anchors. Every other timestamp of that order, in
// every database, is placed between the new anchor times according to where it fell
// between the old ones, so all services stay consistent. Analytics keeps each event's
// ORIGINAL time inside its stored payload (`timestamp`, `assignedAt`) and rebuilds its
// reports from those payloads whenever a migration asks it to, so the payload times are
// moved too, and analytics is then restarted to rebuild its totals with its own rules.
// Notifications move to the status they announce, the cash ledger follows the couriers'
// days, seeded courier shifts move to each courier's last working day, merchants get a
// story built backwards from their first B2B order, and seeded accounts get sign-up dates.
//
// Only seeded data is touched: orders of @example.com customers or seeded merchants that
// were booked before --seeded-before (in their ORIGINAL time). Orders placed later through
// seeded demo accounts are real use and keep their times. It edits demo data directly in
// the service databases (owned by other members); it never changes their schema or code.
// Runs through `kubectl exec` into the PostgreSQL pods, so it works on the local cluster
// and on AKS alike.
//
// Usage:  node scripts/seed/timeshift.mjs [--dry-run] [--force --seeded-before=<ISO time>] [--no-restart]
//   --dry-run          print the planned spread, rule checks and one sample timeline, change nothing
//   --force            run even though the data already looks shifted (safe: the new timeline
//                      depends only on the ORDER of each order's events, and analytics keeps the
//                      original times). Needs --seeded-before: when the seed finished, so later
//                      orders made with demo accounts are left alone
//   --seeded-before=…  only orders first booked before this time are seeded (default: now)
//   --no-restart       do not restart analytics-ai-service (it must be restarted to rebuild)
//
// Environment: SEED_DATA_NAMESPACE (swiftdrop-data), SEED_APPS_NAMESPACE (swiftdrop-apps),
// SEED_KUBE_CONTEXT (current context), TIMESHIFT_DOCKER_PREFIX (test only: run psql in the
// Docker containers <prefix><db> instead of the cluster; implies --no-restart).

import { execFileSync } from 'node:child_process';

const NS = process.env.SEED_DATA_NAMESPACE || 'swiftdrop-data';
const APPS_NS = process.env.SEED_APPS_NAMESPACE || 'swiftdrop-apps';
const CONTEXT = process.env.SEED_KUBE_CONTEXT ? ['--context', process.env.SEED_KUBE_CONTEXT] : [];
const DOCKER_PREFIX = process.env.TIMESHIFT_DOCKER_PREFIX || '';
const argv = process.argv.slice(2);
const DRY_RUN = argv.includes('--dry-run');
const FORCE = argv.includes('--force');
const NO_RESTART = argv.includes('--no-restart') || Boolean(DOCKER_PREFIX);
const SEEDED_BEFORE_ARG = argv.find((a) => a.startsWith('--seeded-before='))?.split('=')[1];
const HISTORY_DAYS = 30;
const COLOMBO = 5.5 * 3600; // UTC+05:30, no daylight saving
const MIN = 60;
const HOUR = 3600;
const DAY = 86400;

// ── Helpers ──────────────────────────────────────────────────────────────────
function hash(str) {
  let h = 0x811c9dc5;
  for (let i = 0; i < str.length; i++) { h ^= str.charCodeAt(i); h = Math.imul(h, 0x01000193); }
  return h >>> 0;
}
function rng(seed) {
  let a = hash(String(seed));
  const next = () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  return { next, between: (lo, hi) => lo + next() * (hi - lo) };
}

function psql(db, sql) {
  const cmd = 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -q -tA -F "|"';
  const [bin, args] = DOCKER_PREFIX
    ? ['docker', ['exec', '-i', `${DOCKER_PREFIX}${db}`, 'sh', '-c', cmd]]
    : ['kubectl', [...CONTEXT, '-n', NS, 'exec', '-i', `${db}-postgres-0`, '--', 'sh', '-c', cmd]];
  return execFileSync(bin, args, { input: `SET TimeZone = 'UTC';\n${sql}`, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
}
const rows = (out) => out.split('\n').filter(Boolean).map((l) => l.split('|'));
const sqlText = (s) => `'${String(s).replace(/'/g, "''")}'`;
const num = (n) => Number(n).toFixed(6);
// Anchors keep microsecond precision: courier steps were ~1 s apart during seeding, so even a
// millisecond of rounding, stretched to hours, moved steps by tens of seconds.
const sqlArray = (xs) => `ARRAY[${xs.map((x) => Number(x).toFixed(6)).join(',')}]::float8[]`;
const sqlList = (xs) => (xs.length ? xs.map(sqlText).join(',') : 'NULL');

function columnsOf(db) {
  const out = psql(db, `SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = 'public';`);
  const map = {};
  for (const [t, c] of rows(out)) (map[t] ||= new Set()).add(c);
  return map;
}

// ── Working calendar (Colombo time, epoch seconds) ───────────────────────────
const CAL = {
  days: new Set(['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY']),
  closed: new Set(), open: 8, close: 17, shiftFrom: 7.5, pickupCutoff: 15, sameDayCutoff: 11,
};
function loadCalendar() {
  const cols = columnsOf('dispatch');
  const hours = (s) => { const [h, m] = s.split(':').map(Number); return h + m / 60; };
  if (cols.working_hours) {
    const [wh] = rows(psql('dispatch', `SELECT working_days, opens_at, closes_at, shift_from, pickup_cutoff, same_day_cutoff
      FROM working_hours ORDER BY id LIMIT 1;`));
    if (wh) {
      CAL.days = new Set(wh[0].split(',').map((d) => d.trim()));
      [CAL.open, CAL.close, CAL.shiftFrom, CAL.pickupCutoff, CAL.sameDayCutoff] = wh.slice(1).map(hours);
    }
  }
  if (cols.closed_days) for (const [d] of rows(psql('dispatch', 'SELECT day FROM closed_days;'))) CAL.closed.add(d);
}

const WEEKDAYS = ['SUNDAY', 'MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'];
const colomboDayStart = (t) => Math.floor((t + COLOMBO) / DAY) * DAY - COLOMBO;
const colomboHour = (t) => (t - colomboDayStart(t)) / HOUR;
const dateKey = (t) => new Date((colomboDayStart(t) + COLOMBO) * 1000).toISOString().slice(0, 10);
const isWorkingDay = (t) => CAL.days.has(WEEKDAYS[new Date((colomboDayStart(t) + COLOMBO) * 1000).getUTCDay()])
  && !CAL.closed.has(dateKey(t));
function nextWorkingDay(t) { // start of the next working day after t's day
  let d = colomboDayStart(t) + DAY;
  for (let i = 0; i < 60 && !isWorkingDay(d); i++) d += DAY;
  return d;
}
function lastWorkingDay(t) { // start of the latest working day on or before t's day
  let d = colomboDayStart(t);
  for (let i = 0; i < 60 && !isWorkingDay(d); i++) d -= DAY;
  return d;
}
const atHour = (day, h) => day + h * HOUR;
/** t if it is inside working hours (open to `close`), else the next working morning. */
function atWork(t, r, close = CAL.close) {
  const h = colomboHour(t);
  if (isWorkingDay(t) && h >= CAL.open && h < close) return t;
  const day = isWorkingDay(t) && h < CAL.open ? colomboDayStart(t) : nextWorkingDay(t);
  return atHour(day, CAL.open) + r.between(5, 60) * MIN;
}
/** prev + lo..hi minutes, kept on prev's working day before `limitHour`, else the next working morning. */
function sameDay(prevAt, lo, hi, r, limitHour = CAL.close - 0.25) {
  if (!isWorkingDay(prevAt) || colomboHour(prevAt) < CAL.open) return atWork(prevAt + r.between(lo, hi) * MIN, r);
  const limit = atHour(colomboDayStart(prevAt), limitHour);
  const t = prevAt + r.between(lo, hi) * MIN;
  if (t <= limit) return t;
  if (limit - prevAt >= lo * MIN) return prevAt + r.between(lo * MIN, limit - prevAt);
  return atHour(nextWorkingDay(prevAt), CAL.open) + r.between(10, 90) * MIN;
}
/** Working hours between a and b. */
function workHours(a, b) {
  let sum = 0;
  for (let d = colomboDayStart(a); d < b; d += DAY) {
    if (!isWorkingDay(d)) continue;
    const s = Math.max(a, atHour(d, CAL.open));
    const e = Math.min(b, atHour(d, CAL.close));
    if (e > s) sum += e - s;
  }
  return sum / HOUR;
}

// ── Timeline planning ────────────────────────────────────────────────────────
const FINISHED = ['DELIVERED', 'FAILED', 'CANCELLED', 'RETURNED_TO_SENDER'];

/** New epoch for statuses[i], given the previous status and its new time. */
function nextStep(o, i, prevAt, r) {
  const prev = o.statuses[i - 1];
  const status = o.statuses[i];
  const sameDistrict = o.pickupDistrict === o.deliveryDistrict;
  switch (status) {
    case 'PICKUP_ASSIGNED': {
      // Dispatchers give pickups out in working hours, until the pickup cut-off.
      const t = prevAt + (prev === 'PICKUP_ASSIGNED' ? r.between(20, 120) : r.between(10, 120)) * MIN;
      return atWork(t, r, CAL.pickupCutoff);
    }
    case 'CANCELLED':
      return prevAt + r.between(10, 240) * MIN;
    case 'PICKED_UP':
      return sameDay(prevAt, 30, 240, r, CAL.close - 0.5);
    case 'IN_TRANSIT':
      if (prev === 'PICKED_UP') return sameDay(prevAt, 60, 300, r); // handed in at the hub at the end of the round
      if (prev === 'DELIVERY_ATTEMPTED') return sameDay(prevAt, 30, 180, r, CAL.close - 0.1); // back at the hub
      return atWork(prevAt + r.between(60, 240) * MIN, r);
    case 'OUT_FOR_DELIVERY': {
      if (prev === 'PICKED_UP') return sameDay(prevAt, 10, 60, r); // Same day: straight to the recipient
      // Couriers check in at the hub in the morning, load and start their run.
      let days;
      if (o.statuses.slice(0, i).includes('OUT_FOR_DELIVERY')) days = 1; // second attempt
      else if (o.speed === 'EXPRESS') days = 1;
      else days = (sameDistrict ? 1 : 2) + (r.next() < 0.4 ? 1 : 0);
      if (r.next() < 0.04) days += 1; // now and then a day late
      let day = colomboDayStart(prevAt);
      for (let k = 0; k < days; k++) day = nextWorkingDay(day);
      return atHour(day, CAL.open + 0.5) + r.between(0, 90) * MIN;
    }
    case 'DELIVERED':
      return sameDay(prevAt, 30, 300, r, CAL.close - 0.15);
    case 'DELIVERY_ATTEMPTED':
      if (prev === 'OUT_FOR_DELIVERY') return sameDay(prevAt, 60, 360, r, CAL.close - 0.15);
      return atWork(prevAt + r.between(20, 120) * MIN, r);
    case 'RETURNING':
      return atWork(prevAt + r.between(prev === 'RETURNING' ? 120 : 60, prev === 'RETURNING' ? 900 : 480) * MIN, r);
    case 'RETURNED_TO_SENDER': {
      const day = r.next() < 0.4 ? nextWorkingDay(nextWorkingDay(prevAt)) : nextWorkingDay(prevAt);
      return atHour(day, 9) + r.between(0, 7) * HOUR;
    }
    case 'FAILED':
      return atWork(prevAt + r.between(60, 360) * MIN, r);
    default:
      return atWork(prevAt + r.between(10, 120) * MIN, r);
  }
}

/** New anchor times for the order's status sequence, from `start`; `fixed` pins first occurrences. */
function buildTimeline(o, start, seed, fixed = {}) {
  const r = rng(seed);
  const times = [start];
  const seen = new Set(['CREATED']);
  for (let i = 1; i < o.statuses.length; i++) {
    const s = o.statuses[i];
    let t = nextStep(o, i, times[i - 1], r);
    if (!seen.has(s) && fixed[s] !== undefined && fixed[s] >= times[i - 1]) t = fixed[s];
    seen.add(s);
    times.push(Math.max(t, times[i - 1] + 1));
  }
  return times;
}

// The most WORKING hours an unfinished order's latest step can be in the past
// (a parcel is not "out for delivery" for days).
const MAX_WORK_AGE = {
  CREATED: 9, PICKUP_ASSIGNED: 6, PICKED_UP: 5, IN_TRANSIT: 8, OUT_FOR_DELIVERY: 5,
  DELIVERY_ATTEMPTED: 14, RETURNING: 20,
};
const bookingHour = (t) => { const h = colomboHour(t); return h >= 7 && h < 23; };
const sameDayBooking = (t) => isWorkingDay(t) && colomboHour(t) >= 7.5 && colomboHour(t) < CAL.sameDayCutoff - 0.25;

function planOrder(o, now, fixed, startBefore) {
  const r = rng(`timeshift:${o.orderId}`);
  const seed = `steps:${o.orderId}`;
  const okStart = (t) => (o.speed === 'SAME_DAY' ? sameDayBooking(t) : bookingHour(t));
  let times;
  if (startBefore !== undefined) { // a shop parcel booked before its visit's first parcel was picked up
    times = buildTimeline(o, startBefore, seed, fixed);
  } else if (FINISHED.includes(o.status)) {
    let days = Math.floor(HISTORY_DAYS * (1 - Math.sqrt(r.next()))); // 0–29, recent-heavy
    for (let attempt = 0; attempt < 40; attempt++, days++) {
      const day = colomboDayStart(now) - days * DAY;
      const start = o.speed === 'SAME_DAY'
        ? atHour(lastWorkingDay(day), 7.5) + r.between(0, 3) * HOUR
        : atHour(day, 8) + r.between(0, 13) * HOUR; // customers book 08:00–21:00
      times = buildTimeline(o, start, seed, fixed);
      if (times[times.length - 1] < now - HOUR) break; // must be over well before now
    }
  } else {
    // Try booking times going back from now (20-minute steps); of those whose timeline ends
    // recently enough for its status (in working hours) and never in the future, pick one at
    // random, so open work is spread over the last day or two rather than all booked today.
    // Steps keep their working hours because the timeline is always built forwards.
    const last = o.statuses[o.statuses.length - 1];
    const maxAge = MAX_WORK_AGE[last] ?? 8;
    const fits = [];
    let candidate = now - r.between(0, 20) * MIN;
    for (let tries = 0; tries < 900; tries++, candidate -= 20 * MIN) {
      if (!okStart(candidate)) continue;
      const t = buildTimeline(o, candidate, seed);
      const end = t[t.length - 1];
      if (end > now - 10 * MIN) continue;
      if (workHours(end, now) <= maxAge) fits.push(t);
      else if (fits.length) break; // going further back only makes it older
    }
    if (fits.length) times = fits[Math.floor(r.next() * fits.length)];
    if (!times) { // no fit (very unusual): the most recent timeline that has ended
      for (candidate = now - HOUR; ; candidate -= 20 * MIN) {
        if (!okStart(candidate)) continue;
        times = buildTimeline(o, candidate, seed);
        if (times[times.length - 1] <= now - 10 * MIN) break;
      }
    }
  }
  return { ...o, newTimes: times, fakeTracking: `SD-${o.orderId.slice(0, 8).toUpperCase()}` };
}

/** The promised delivery day (DeliveryPromise in the order service), from the booking time. */
function promiseDay(o, booked) {
  if (o.speed === 'SAME_DAY') return dateKey(booked);
  let day = isWorkingDay(booked) && colomboHour(booked) < CAL.pickupCutoff ? colomboDayStart(booked) : nextWorkingDay(booked);
  const n = o.speed === 'EXPRESS' ? 1 : o.pickupDistrict === o.deliveryDistrict ? 2 : 3;
  for (let i = 0; i < n; i++) day = nextWorkingDay(day);
  return dateKey(day);
}

/** t's position between old anchors o, carried over to new anchors n (same as pg_temp.remap). */
function remapJs(t, o, n) {
  for (let i = 0; i < o.length; i++) if (Math.abs(t - o[i]) < 0.002) return n[i];
  if (t <= o[0]) return n[0] - (o[0] - t);
  if (t >= o[o.length - 1]) return n[n.length - 1] + (t - o[o.length - 1]);
  for (let i = 0; i < o.length - 1; i++) {
    if (t <= o[i + 1]) return o[i + 1] === o[i] ? n[i + 1] : n[i] + ((t - o[i]) * (n[i + 1] - n[i])) / (o[i + 1] - o[i]);
  }
  return n[n.length - 1];
}

// Shared SQL. remap(t, old, new): t's position between the order's old anchor times,
// carried over to the new anchor times; before the first or after the last anchor it keeps its
// distance (seconds during seeding), so events that follow the last status never share a time.
const SQL_FUNCTIONS = `
CREATE FUNCTION pg_temp.remap(col timestamptz, o float8[], n float8[])
RETURNS timestamptz LANGUAGE plpgsql STABLE AS $$
DECLARE t float8; len int := array_length(o, 1); r float8;
BEGIN
  IF col IS NULL THEN RETURN NULL; END IF;
  t := extract(epoch FROM col);
  -- A row recorded at one of the steps takes exactly that step's new time.
  FOR i IN 1 .. len LOOP
    IF abs(t - o[i]) < 0.002 THEN RETURN to_timestamp(LEAST(n[i], extract(epoch FROM now()) - 60)); END IF;
  END LOOP;
  IF t <= o[1] THEN r := n[1] - (o[1] - t);
  ELSIF t >= o[len] THEN r := n[len] + (t - o[len]);
  ELSE
    FOR i IN 1 .. len - 1 LOOP
      IF t <= o[i + 1] THEN
        IF o[i + 1] = o[i] THEN r := n[i + 1];
        ELSE r := n[i] + (t - o[i]) * (n[i + 1] - n[i]) / (o[i + 1] - o[i]); END IF;
        EXIT;
      END IF;
    END LOOP;
  END IF;
  RETURN to_timestamp(LEAST(r, extract(epoch FROM now()) - 60));
END $$;
CREATE FUNCTION pg_temp.iso(t timestamptz) RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT to_char(t AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
$$;
CREATE FUNCTION pg_temp.status_of(txt text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE
    WHEN txt ~* 'out.for.delivery|arrives today' THEN 'OUT_FOR_DELIVERY'
    WHEN txt ~* 'courier is coming|courier assigned' THEN 'PICKUP_ASSIGNED'
    WHEN txt ~* 'picked' THEN 'PICKED_UP'
    WHEN txt ~* 'returned|handed back' THEN 'RETURNED_TO_SENDER'
    WHEN txt ~* 'coming back|going back|returning' THEN 'RETURNING'
    WHEN txt ~* 'could not deliver|not delivered|attempt' THEN 'DELIVERY_ATTEMPTED'
    WHEN txt ~* 'fail|unsuccessful' THEN 'FAILED'
    WHEN txt ~* 'delivered' THEN 'DELIVERED'
    WHEN txt ~* 'cancel' THEN 'CANCELLED'
    WHEN txt ~* 'assign' THEN 'PICKUP_ASSIGNED'
    ELSE 'CREATED' END
$$;`;

function mappingTable(name, entries) {
  const values = entries.map(([id, o, n]) => `(${sqlText(id)}::uuid, ${sqlArray(o)}, ${sqlArray(n)})`).join(',\n');
  return `CREATE TEMP TABLE ${name} (order_id uuid PRIMARY KEY, o float8[], n float8[]);\n`
    + (values ? `INSERT INTO ${name} VALUES\n${values};\n` : '');
}

// New time per (order, status): first CREATED, last occurrence of every other status,
// HANDED_IN = the first time at the hub, plus END = the order's latest step. Rows that
// represent a specific step are set from this; positional remap() is only the fallback
// for other columns (e.g. updated_at).
function stepTable(plan) {
  const values = [];
  for (const p of plan) {
    const at = {};
    p.statuses.forEach((st, i) => {
      if (st !== 'CREATED' || at.CREATED === undefined) at[st] = p.newTimes[i];
      if (st === 'IN_TRANSIT' && at.HANDED_IN === undefined) at.HANDED_IN = p.newTimes[i];
    });
    at.END = p.newTimes[p.newTimes.length - 1];
    for (const [st, t] of Object.entries(at)) values.push(`(${sqlText(p.orderId)}::uuid, ${sqlText(st)}, ${num(t)})`);
  }
  return `CREATE TEMP TABLE step (order_id uuid, status text, at float8, PRIMARY KEY (order_id, status));\nINSERT INTO step VALUES\n${values.join(',\n')};\n`;
}
/** UPDATE table x SET col = <step time + offset> for rows whose step is `statusSql`. */
function stepUpdate(cols, table, col, statusSql, { offset = 0, onlyIfSet = false, from = 'step s', join = 's.order_id = x.order_id', extra = '' } = {}) {
  if (!cols[table]?.has(col)) return '';
  return `UPDATE ${table} x SET ${col} = to_timestamp(s.at + ${offset}) FROM ${from} WHERE ${join} AND s.status = ${statusSql}`
    + `${onlyIfSet ? ` AND x.${col} IS NOT NULL` : ''}${extra};\n`;
}

// UPDATE every listed timestamp column that exists in this database.
function shiftUpdate(cols, table, columns, { from = 'shift s', where = 'x.order_id = s.order_id' } = {}) {
  const present = columns.filter((c) => cols[table]?.has(c));
  if (!present.length) return '';
  const sets = present.map((c) => `${c} = pg_temp.remap(x.${c}, s.o, s.n)`).join(', ');
  return `UPDATE ${table} x SET ${sets} FROM ${from} WHERE ${where};\n`;
}

// Colombo-local day of a timestamptz expression, as timestamptz midnight.
const colomboMidnight = (expr) => `(date_trunc('day', (${expr}) AT TIME ZONE 'Asia/Colombo') AT TIME ZONE 'Asia/Colombo')`;

// The cash ledger: each fee was recorded when its parcel was picked up; a shop's payment at its
// visit; a courier hands the day's cash over at the end of the working day, the dispatcher counts
// it within the hour and banks the hub's cash later that day, and the admin confirms the deposit
// the next working morning. Only seeded orders' cash; a handover or deposit that also holds cash
// of a later (real) order keeps its times.
function cashUpdates(cols) {
  if (!cols.cash_entries) return '';
  const capped = (expr) => `LEAST(${expr}, now() - interval '5 minutes')`;
  const onlySeeded = (alias) => `NOT EXISTS (SELECT 1 FROM cash_entries e2 WHERE e2.${alias} AND e2.order_id NOT IN (SELECT order_id FROM shift))`;
  let sql = shiftUpdate(cols, 'cash_entries', ['recorded_at'])
    + `UPDATE cash_entries x SET recorded_at = to_timestamp(s.at + 30 + (x.id % 60)) FROM step s
        WHERE s.order_id = x.order_id AND s.status = 'PICKED_UP';\n`;
  if (cols.merchant_payments) {
    sql += `UPDATE merchant_payments x SET paid_at = m.at FROM (
        SELECT e.payment_id, min(e.recorded_at) AS at FROM cash_entries e JOIN shift s ON s.order_id = e.order_id
        WHERE e.payment_id IS NOT NULL GROUP BY e.payment_id) m
      WHERE x.payment_id = m.payment_id AND ${onlySeeded('payment_id = x.payment_id')};\n`;
  }
  if (cols.cash_handovers) {
    sql += `UPDATE cash_handovers x SET submitted_at = ${capped(`GREATEST(m.at + interval '15 minutes',
          ${colomboMidnight('m.at')} + interval '${CAL.close - 0.5} hours' + (x.id % 40) * interval '1 minute')`)}
      FROM (SELECT e.handover_id, max(e.recorded_at) AS at FROM cash_entries e JOIN shift s ON s.order_id = e.order_id
            WHERE e.handover_id IS NOT NULL GROUP BY e.handover_id) m
      WHERE x.handover_id = m.handover_id AND ${onlySeeded('handover_id = x.handover_id')};
      UPDATE cash_handovers x SET counted_at = ${capped("x.submitted_at + (10 + x.id % 30) * interval '1 minute'")}
        WHERE x.counted_at IS NOT NULL AND x.handover_id IN (SELECT e.handover_id FROM cash_entries e JOIN shift s ON s.order_id = e.order_id)
          AND ${onlySeeded('handover_id = x.handover_id')};\n`;
  }
  if (cols.cash_deposits && cols.cash_handovers) {
    const seededDeposit = `x.deposit_id IN (SELECT h.deposit_id FROM cash_handovers h JOIN cash_entries e ON e.handover_id = h.handover_id
          JOIN shift s ON s.order_id = e.order_id)
        AND NOT EXISTS (SELECT 1 FROM cash_handovers h2 JOIN cash_entries e2 ON e2.handover_id = h2.handover_id
          WHERE h2.deposit_id = x.deposit_id AND e2.order_id NOT IN (SELECT order_id FROM shift))`;
    // The next working morning (Monday after a Saturday; holidays are rare enough to ignore here).
    const nextMorning = `${colomboMidnight('x.deposited_at')} + (CASE WHEN extract(isodow FROM x.deposited_at AT TIME ZONE 'Asia/Colombo') = 6
        THEN 2 ELSE 1 END) * interval '1 day' + interval '10 hours' + (x.id % 120) * interval '1 minute'`;
    sql += `UPDATE cash_deposits x SET deposited_at = ${capped("m.at + (40 + x.id % 60) * interval '1 minute'")} FROM (
        SELECT h.deposit_id, max(h.counted_at) AS at FROM cash_handovers h WHERE h.deposit_id IS NOT NULL GROUP BY h.deposit_id) m
      WHERE x.deposit_id = m.deposit_id AND ${seededDeposit};
      UPDATE cash_deposits x SET reviewed_at = ${capped(nextMorning)} WHERE x.reviewed_at IS NOT NULL AND ${seededDeposit};\n`;
  }
  return sql;
}

const fmt = (t) => new Date((t + COLOMBO) * 1000).toISOString().slice(5, 16).replace('T', ' ');

// ── Main ─────────────────────────────────────────────────────────────────────
function main() {
  const now = Date.now() / 1000;
  loadCalendar();

  // Seeded accounts and their orders, with each order's status history in order.
  const users = rows(psql('iam', `SELECT public_id, role FROM user_accounts WHERE email LIKE '%@example.com';`));
  const customers = new Set(users.filter(([, role]) => role === 'CUSTOMER').map(([id]) => id));
  const seededCouriers = users.filter(([, role]) => role === 'COURIER').map(([id]) => id);
  if (!customers.size) throw new Error('No seeded customers (@example.com) found. Run the seeder first.');

  // Seeded merchants (business e-mail @example.com) and their owners.
  const merchantRows = rows(psql('merchant', `SELECT merchant_id, owner_user_id, status FROM merchant_accounts
    WHERE contact_email LIKE '%@example.com';`));
  const merchantIds = new Set(merchantRows.map(([id]) => id));

  const orders = new Map();
  for (const [orderId, tracking, status, speed, customerId, merchantId, from, to, created] of rows(psql('order', `
      SELECT order_id, tracking_number, status, coalesce(order_speed, 'STANDARD'), coalesce(customer_id::text, ''),
             coalesce(merchant_id::text, ''), pickup_district, delivery_district, extract(epoch FROM created_at)
      FROM customer_orders;`))) {
    if (customers.has(customerId) || merchantIds.has(merchantId)) {
      orders.set(orderId, {
        orderId, tracking, status, speed, customerId, merchantId, pickupDistrict: from, deliveryDistrict: to,
        statuses: [], oldTimes: [], eventIds: [], created: Number(created),
      });
    }
  }
  if (!orders.size) throw new Error('No seeded orders found.');
  for (const [orderId, status, at, eventId] of rows(psql('order',
    `SELECT order_id, status, extract(epoch FROM occurred_at), coalesce(event_id::text, '') FROM order_status_history
     ORDER BY order_id, occurred_at, id;`))) {
    const o = orders.get(orderId);
    if (o) { o.statuses.push(status); o.oldTimes.push(Number(at)); o.eventIds.push(eventId); }
  }
  for (const o of orders.values()) {
    if (!o.statuses.length) { o.statuses.push('CREATED'); o.oldTimes.push(o.created); o.eventIds.push(''); }
    for (let i = 1; i < o.oldTimes.length; i++) o.oldTimes[i] = Math.max(o.oldTimes[i], o.oldTimes[i - 1]);
  }

  // Analytics keeps every event's original time in its payload. Those give each order's anchors
  // in ORIGINAL time (history row ↔ event by event id; the booking ↔ order.created; a cancellation
  // ↔ its CANCELLED event), whatever an earlier run of this script did to the other databases.
  const aCols = columnsOf('analytics');
  const events = new Map();
  if (aCols.processed_telemetry_events) {
    for (const [orderId, type, eventId, status, ts] of rows(psql('analytics', `
        SELECT order_id, event_type, coalesce(payload->>'eventId', ''), coalesce(payload->>'newPublicStatus', ''),
               extract(epoch FROM (payload->>'timestamp')::timestamptz)
        FROM processed_telemetry_events WHERE payload ? 'timestamp';`))) {
      if (!orders.has(orderId)) continue;
      (events.get(orderId) ?? events.set(orderId, []).get(orderId)).push({ type, eventId, status, ts: Number(ts) });
    }
  }
  for (const o of orders.values()) {
    const evs = events.get(o.orderId) ?? [];
    const byId = new Map(evs.map((e) => [e.eventId, e.ts]));
    const createdEv = evs.filter((e) => e.type === 'order.created').map((e) => e.ts);
    const cancelledEv = evs.filter((e) => e.type === 'parcel.status.changed' && e.status === 'CANCELLED').map((e) => e.ts);
    const orig = o.statuses.map((s, i) => byId.get(o.eventIds[i])
      ?? (s === 'CREATED' && createdEv.length ? Math.min(...createdEv) : undefined)
      ?? (s === 'CANCELLED' && cancelledEv.length ? Math.max(...cancelledEv) : undefined));
    o.hasAnalytics = evs.length > 0 && orig.every((t) => t !== undefined);
    if (o.hasAnalytics) {
      for (let i = 1; i < orig.length; i++) orig[i] = Math.max(orig[i], orig[i - 1]);
      o.origTimes = orig;
    }
    o.firstBooked = createdEv.length ? Math.min(...createdEv) : o.oldTimes[0];
  }

  const oldest = Math.min(...[...orders.values()].map((o) => o.oldTimes[0]));
  const looksShifted = now - oldest > 3 * DAY;
  if (looksShifted && !FORCE) {
    throw new Error('Seeded orders are already spread over several days: the time-shift has run before. '
      + 'Use --force --seeded-before=<when the seed finished> to run it again.');
  }
  if (looksShifted && !SEEDED_BEFORE_ARG) {
    throw new Error('The data was shifted before, so orders made later with demo accounts cannot be told apart by account. '
      + 'Pass --seeded-before=<ISO time when the seed finished>.');
  }
  const seededBefore = SEEDED_BEFORE_ARG ? Date.parse(SEEDED_BEFORE_ARG) / 1000 : now;
  if (!Number.isFinite(seededBefore)) throw new Error(`--seeded-before: not a time: ${SEEDED_BEFORE_ARG}`);
  const later = [...orders.values()].filter((o) => o.firstBooked >= seededBefore);
  for (const o of later) orders.delete(o.orderId);
  if (!orders.size) throw new Error('No seeded orders booked before --seeded-before.');

  // A shop's parcels paid in one visit were collected together: they share the pickup, the
  // hand-in at the hub, and the assignment of that visit.
  const visits = new Map();
  if (columnsOf('delivery').cash_entries) {
    for (const [paymentId, orderId] of rows(psql('delivery',
      'SELECT payment_id, order_id FROM cash_entries WHERE payment_id IS NOT NULL ORDER BY payment_id, order_id;'))) {
      if (orders.has(orderId)) (visits.get(paymentId) ?? visits.set(paymentId, []).get(paymentId)).push(orders.get(orderId));
    }
  }
  const plan = new Map();
  for (const members of visits.values()) {
    if (members.length < 2 || !members.every((m) => FINISHED.includes(m.status))) continue;
    const [leader, ...rest] = members;
    const lp = planOrder(leader, now);
    plan.set(leader.orderId, lp);
    const fixed = {};
    for (const s of ['PICKUP_ASSIGNED', 'PICKED_UP', 'IN_TRANSIT']) {
      const i = lp.statuses.indexOf(s);
      if (i > 0) fixed[s] = lp.newTimes[i];
    }
    for (const m of rest) {
      const r = rng(`visit:${m.orderId}`);
      plan.set(m.orderId, planOrder(m, now, fixed, lp.newTimes[0] - r.between(5, 180) * MIN));
    }
  }
  for (const o of orders.values()) if (!plan.has(o.orderId)) plan.set(o.orderId, planOrder(o, now));
  const plans = [...plan.values()];

  // Report the planned spread, the working-day checks and a sample delivered timeline.
  const perDay = {};
  for (const p of plans) { const d = fmt(p.newTimes[0]).slice(0, 5); perDay[d] = (perDay[d] || 0) + 1; }
  console.log(`Time-shift: ${plans.length} seeded orders over ${Object.keys(perDay).length} days`
    + ` (${later.length} later orders of demo accounts left as they are)`);
  const unmapped = plans.filter((p) => !p.hasAnalytics).length;
  if (unmapped) console.log(`   note: ${unmapped} orders have no complete analytics history; their analytics events stay as they are`);
  for (const [d, n] of Object.entries(perDay).sort()) console.log(`   ${d}  ${'#'.repeat(n)} ${n}`);
  const check = { closedDay: 0, outOfHours: 0, afterPickupCutoff: 0, promiseMissed: 0, inFuture: 0 };
  for (const p of plans) {
    p.promise = promiseDay(p, p.newTimes[0]);
    p.statuses.forEach((s, i) => {
      const t = p.newTimes[i];
      if (t > now) check.inFuture++;
      if (s === 'CREATED' || s === 'CANCELLED') return;
      if (!isWorkingDay(t)) check.closedDay++;
      if (colomboHour(t) < CAL.open || colomboHour(t) >= CAL.close) check.outOfHours++;
      if (s === 'PICKUP_ASSIGNED' && colomboHour(t) >= CAL.pickupCutoff) check.afterPickupCutoff++;
    });
    const d = p.statuses.lastIndexOf('DELIVERED');
    if (d > 0 && dateKey(p.newTimes[d]) > p.promise) check.promiseMissed++;
  }
  console.log(`   checks: ${Object.entries(check).map(([k, v]) => `${k}=${v}`).join(', ')}`
    + `   (working days ${[...CAL.days].map((d) => d.slice(0, 3)).join(',')}, ${CAL.open}–${CAL.close} h, `
    + `pickups until ${CAL.pickupCutoff} h, ${CAL.closed.size} holidays)`);
  const sample = plans.find((p) => p.status === 'DELIVERED' && p.pickupDistrict !== p.deliveryDistrict);
  if (sample) {
    console.log(`   sample (${sample.speed}, ${sample.pickupDistrict} → ${sample.deliveryDistrict}, promised ${sample.promise}):`);
    sample.statuses.forEach((s, i) => console.log(`     ${fmt(sample.newTimes[i])} ${WEEKDAYS[new Date((sample.newTimes[i] + COLOMBO) * 1000).getUTCDay()].slice(0, 3)}  ${s}`));
  }
  if (DRY_RUN) { console.log('Dry run: nothing changed.'); return; }

  const header = `${SQL_FUNCTIONS}\n${mappingTable('shift', plans.map((p) => [p.orderId, p.oldTimes, p.newTimes]))}${stepTable(plans)}`;

  // Order service. The promised day follows the order service's rules from the new booking time.
  let cols = columnsOf('order');
  const promise = cols.customer_orders?.has('deliver_by')
    ? `CREATE TEMP TABLE promise (order_id uuid PRIMARY KEY, d date);\nINSERT INTO promise VALUES\n`
      + plans.map((p) => `(${sqlText(p.orderId)}::uuid, ${sqlText(p.promise)}::date)`).join(',\n')
      + `;\nUPDATE customer_orders x SET deliver_by = p.d FROM promise p WHERE x.order_id = p.order_id AND x.deliver_by IS NOT NULL;\n`
    : '';
  psql('order', `BEGIN;\n${header}${promise}${shiftUpdate(cols, 'customer_orders', ['created_at', 'updated_at', 'cancelled_at'])}`
    + `${shiftUpdate(cols, 'order_status_history', ['occurred_at', 'created_at'])}COMMIT;`);
  console.log('   order: done');

  // Courier assignments, from analytics' original assignment times (the last one is the row's
  // current courier: the pickup courier, or the hub's courier on the last leg).
  const assigned = [];
  if (aCols.processed_telemetry_events) {
    const orig = new Map();
    for (const [orderId, at] of rows(psql('analytics', `SELECT order_id, extract(epoch FROM (payload->>'assignedAt')::timestamptz)
        FROM processed_telemetry_events WHERE event_type = 'dispatch.courier.assigned' AND payload ? 'assignedAt';`))) {
      if (plan.has(orderId)) orig.set(orderId, Math.max(orig.get(orderId) ?? -Infinity, Number(at)));
    }
    for (const [orderId, at] of orig) {
      const p = plan.get(orderId);
      if (p.hasAnalytics) assigned.push(`(${sqlText(orderId)}::uuid, ${num(remapJs(at, p.origTimes, p.newTimes))})`);
    }
  }

  // Dispatch, then the seeded couriers' shifts: each courier's last working day with work.
  cols = columnsOf('dispatch');
  const lastDay = lastWorkingDay(colomboHour(now) < CAL.close ? now - DAY : now);
  let dispatchSql = `BEGIN;\n${header}${shiftUpdate(cols, 'dispatch_assignments', ['created_at', 'updated_at', 'assigned_at', 'picked_up_at', 'ready_at'])}`
    + stepUpdate(cols, 'dispatch_assignments', 'created_at', "'CREATED'", { offset: 3 })
    + stepUpdate(cols, 'dispatch_assignments', 'assigned_at', "'PICKUP_ASSIGNED'", { onlyIfSet: true })
    + stepUpdate(cols, 'dispatch_assignments', 'picked_up_at', "'PICKED_UP'", { onlyIfSet: true, extra: cols.dispatch_assignments?.has('leg') ? " AND x.leg = 'FIRST_MILE'" : '' })
    + stepUpdate(cols, 'dispatch_assignments', 'updated_at', "'END'");
  if (assigned.length && cols.dispatch_assignments?.has('assigned_at')) {
    dispatchSql += `CREATE TEMP TABLE asg (order_id uuid PRIMARY KEY, at float8);\nINSERT INTO asg VALUES\n${assigned.join(',\n')};\n`
      + `UPDATE dispatch_assignments x SET assigned_at = to_timestamp(a.at) FROM asg a WHERE a.order_id = x.order_id AND x.assigned_at IS NOT NULL;\n`;
  }
  if (cols.courier_shifts?.has('shift_started_at') && seededCouriers.length) {
    // Couriers check in from shift_from, take one break between 12:00 and 14:30, and finish around closing time.
    const ids = sqlList(seededCouriers);
    const has = (c) => cols.courier_shifts.has(c);
    dispatchSql += `CREATE TEMP TABLE cday AS
        SELECT c.courier_id, coalesce(${colomboMidnight('w.last')}, to_timestamp(${num(lastDay)})) AS day, w.last
        FROM courier_shifts c LEFT JOIN (
          SELECT courier, max(at) AS last FROM (
            SELECT courier_id AS courier, greatest(assigned_at, picked_up_at) AS at FROM dispatch_assignments
              WHERE order_id IN (SELECT order_id FROM shift) AND courier_id IS NOT NULL
            UNION ALL SELECT first_mile_courier_id, picked_up_at FROM dispatch_assignments
              WHERE order_id IN (SELECT order_id FROM shift) AND first_mile_courier_id IS NOT NULL) a
          WHERE at IS NOT NULL GROUP BY courier) w ON w.courier = c.courier_id
        WHERE c.courier_id::text IN (${ids}) AND c.shift_started_at < to_timestamp(${num(seededBefore)});
      UPDATE courier_shifts x SET
        shift_started_at = d.day + interval '${CAL.shiftFrom} hours' + (abs(hashtext(x.courier_id::text)) % 30) * interval '1 minute',
        shift_ended_at = CASE WHEN x.shift_ended_at IS NULL THEN NULL ELSE LEAST(now() - interval '5 minutes', GREATEST(
          coalesce(d.last, d.day) + interval '10 minutes',
          d.day + interval '${CAL.close - 0.25} hours' + (abs(hashtext(x.courier_id::text || 'end')) % 35) * interval '1 minute')) END
      FROM cday d WHERE d.courier_id = x.courier_id;
      UPDATE courier_shifts x SET
        ${has('break_started_at') ? `break_started_at = CASE WHEN abs(hashtext(x.courier_id::text)) % 5 = 0 THEN NULL
          ELSE d.day + interval '12 hours' + (abs(hashtext(x.courier_id::text || 'lunch')) % 90) * interval '1 minute' END,
        break_ended_at = CASE WHEN abs(hashtext(x.courier_id::text)) % 5 = 0 THEN NULL
          ELSE d.day + interval '12 hours' + (abs(hashtext(x.courier_id::text || 'lunch')) % 90 + 30 + abs(hashtext(x.courier_id::text)) % 15) * interval '1 minute' END,` : ''}
        ${has('run_started_at') ? `run_started_at = CASE WHEN x.run_started_at IS NULL THEN NULL ELSE x.shift_started_at + interval '50 minutes' END,` : ''}
        ${has('last_run_ended_at') ? `last_run_ended_at = CASE WHEN x.last_run_ended_at IS NULL THEN NULL ELSE coalesce(x.shift_ended_at, now()) - interval '25 minutes' END,` : ''}
        ${has('closed_automatically') ? 'closed_automatically = false,' : ''}
        ${has('last_heartbeat_at') ? 'last_heartbeat_at = coalesce(x.shift_ended_at, x.last_heartbeat_at),' : ''}
        created_at = x.shift_started_at, updated_at = coalesce(x.shift_ended_at, x.updated_at)
      FROM cday d WHERE d.courier_id = x.courier_id;
      ${has('break_started_at') ? `UPDATE courier_shifts x SET break_started_at = NULL, break_ended_at = NULL FROM cday d
        WHERE d.courier_id = x.courier_id AND (x.shift_ended_at IS NULL OR x.break_ended_at > x.shift_ended_at);` : ''}\n`;
  }
  psql('dispatch', `${dispatchSql}COMMIT;`);
  console.log('   dispatch: done (with seeded courier shifts)');

  // Delivery (photos and audits follow their delivery session's order).
  cols = columnsOf('delivery');
  const viaSession = { from: 'delivery_sessions d JOIN shift s ON s.order_id = d.order_id', where: 'x.delivery_id = d.delivery_id' };
  psql('delivery', `BEGIN;\n${header}`
    + shiftUpdate(cols, 'delivery_sessions', ['created_at', 'updated_at', 'pickup_at', 'delivered_at', 'handed_in_at',
      'returned_at', 'proof_since'])
    + shiftUpdate(cols, 'state_transition_audits', ['created_at'])
    + shiftUpdate(cols, 'proof_of_delivery', ['created_at', 'verified_at'], viaSession)
    + stepUpdate(cols, 'state_transition_audits', 'created_at',
      "(CASE x.to_state WHEN 'ASSIGNED' THEN 'PICKUP_ASSIGNED' WHEN 'CREATED' THEN 'PICKUP_ASSIGNED' ELSE x.to_state END)")
    + stepUpdate(cols, 'delivery_sessions', 'created_at', "'PICKUP_ASSIGNED'")
    + stepUpdate(cols, 'delivery_sessions', 'pickup_at', "'PICKED_UP'", { onlyIfSet: true })
    + stepUpdate(cols, 'delivery_sessions', 'handed_in_at', "'HANDED_IN'", { onlyIfSet: true })
    + stepUpdate(cols, 'delivery_sessions', 'delivered_at', "'DELIVERED'", { onlyIfSet: true })
    + stepUpdate(cols, 'delivery_sessions', 'returned_at', "'RETURNED_TO_SENDER'", { onlyIfSet: true })
    + stepUpdate(cols, 'delivery_sessions', 'updated_at', "'END'")
    + stepUpdate(cols, 'proof_of_delivery', 'created_at', "'DELIVERED'",
      { offset: -240, from: 'delivery_sessions d JOIN step s ON s.order_id = d.order_id', join: 'x.delivery_id = d.delivery_id' })
    + stepUpdate(cols, 'proof_of_delivery', 'verified_at', "'DELIVERED'",
      { offset: -60, onlyIfSet: true, from: 'delivery_sessions d JOIN step s ON s.order_id = d.order_id', join: 'x.delivery_id = d.delivery_id' })
    + cashUpdates(cols)
    + 'COMMIT;');
  console.log('   delivery: done (with the cash ledger)');

  // Notifications: a minute or two after the status they announce; the order's last
  // step is the fallback when the status cannot be recognised from the text.
  const st = [];
  for (const p of plans) {
    st.push([p, 'END', p.newTimes[p.newTimes.length - 1]]);
    p.statuses.forEach((s, i) => st.push([p, s, p.newTimes[i]]));
  }
  cols = columnsOf('notify');
  let notifySql = `BEGIN;\nCREATE TEMP TABLE st (tn text, tf text, status text, at float8);\nINSERT INTO st VALUES\n`
    + st.map(([p, status, at]) => `(${sqlText(p.tracking)}, ${sqlText(p.fakeTracking)}, ${sqlText(status)}, ${num(Math.min(at, now - 180))})`).join(',\n')
    + `;\n${SQL_FUNCTIONS}\n`;
  if (cols.in_app_notifications) {
    notifySql += `UPDATE in_app_notifications n SET created_at = to_timestamp(st.at + 30 + (n.id % 90))
      FROM st WHERE st.status = 'END' AND n.tracking_number IN (st.tn, st.tf);
    UPDATE in_app_notifications n SET created_at = to_timestamp(st.at + 30 + (n.id % 90))
      FROM st WHERE n.tracking_number IN (st.tn, st.tf)
        AND st.status = pg_temp.status_of(coalesce(n.title, '') || ' ' || coalesce(n.body, ''));
    UPDATE in_app_notifications n SET read = true
      WHERE n.created_at < now() - interval '2 days' AND n.tracking_number IN (SELECT tn FROM st UNION SELECT tf FROM st);\n`;
  }
  if (cols.notification_dispatch_logs) {
    const logCols = ['created_at', 'updated_at', 'sent_at'].filter((c) => cols.notification_dispatch_logs.has(c));
    const text = ['template_code', 'subject'].filter((c) => cols.notification_dispatch_logs.has(c))
      .map((c) => `coalesce(l.${c}, '')`).join(` || ' ' || `) || `''`;
    const sets = logCols.map((c) => `${c} = to_timestamp(st.at + 20)`).join(', ');
    notifySql += `UPDATE notification_dispatch_logs l SET ${sets} FROM st WHERE st.status = 'END' AND l.reference_id IN (st.tn, st.tf);
    UPDATE notification_dispatch_logs l SET ${sets} FROM st WHERE l.reference_id IN (st.tn, st.tf) AND st.status = pg_temp.status_of(${text});\n`;
  }
  psql('notify', `${notifySql}COMMIT;`);
  console.log('   notify: done');

  // Analytics: move each stored event's payload times (original → new), then let the service
  // rebuild every projection and total from those payloads with its own rules when it starts.
  if (aCols.processed_telemetry_events) {
    const amap = mappingTable('ashift', plans.filter((p) => p.hasAnalytics).map((p) => [p.orderId, p.origTimes, p.newTimes]));
    const move = (field) => `UPDATE processed_telemetry_events x SET payload = jsonb_set(x.payload, '{${field}}',
        to_jsonb(pg_temp.iso(pg_temp.remap((x.payload->>'${field}')::timestamptz, s.o, s.n))))
      FROM ashift s WHERE x.order_id = s.order_id AND x.payload ? '${field}' AND x.payload->>'${field}' IS NOT NULL;\n`;
    psql('analytics', `BEGIN;\n${SQL_FUNCTIONS}\n${amap}${move('timestamp')}${move('assignedAt')}`
      + `UPDATE processed_telemetry_events x SET occurred_at = (x.payload->>'timestamp')::timestamptz,
          processed_at = (x.payload->>'timestamp')::timestamptz + interval '2 seconds' FROM ashift s WHERE x.order_id = s.order_id;
      UPDATE processed_telemetry_events SET projection_applied = FALSE;
      ${aCols.analytics_couriers ? "UPDATE analytics_couriers SET last_assignment_at = 'epoch';" : ''}
      COMMIT;`);
    console.log('   analytics: events moved; every order will be rebuilt when analytics-ai-service starts');
  }

  // Merchants: a story built backwards from the first B2B order.
  const ownerSignup = {};
  const realLast = {}; // a key used by later, real orders keeps its last-used time
  for (const o of later) if (o.merchantId) realLast[o.merchantId] = Math.max(realLast[o.merchantId] ?? 0, o.oldTimes[0]);
  const merchantPlan = merchantRows.map(([merchantId, ownerId, status]) => {
    const r = rng(`merchant:${merchantId}`);
    const mine = plans.filter((p) => p.merchantId === merchantId);
    const m = { merchantId };
    if (status === 'APPROVED' && mine.length) {
      const first = Math.min(...mine.map((p) => p.newTimes[0]));
      m.approved = atWork(first - r.between(0.5, 3) * DAY, r);
      while (m.approved > first - HOUR) m.approved = atWork(m.approved - DAY, r);
      m.applied = m.approved - r.between(5, 72) * HOUR;
      if (!bookingHour(m.applied)) m.applied -= 10 * HOUR;
      m.keyCreated = Math.min(m.approved + r.between(15, 300) * MIN, first - 10 * MIN);
      m.keyLastUsed = Math.max(...mine.map((p) => p.newTimes[0]));
      m.updated = m.approved;
    } else if (status === 'REJECTED') {
      m.applied = now - r.between(10, 20) * DAY;
      if (!bookingHour(m.applied)) m.applied -= 10 * HOUR;
      m.updated = atWork(m.applied + r.between(4, 48) * HOUR, r);
    } else { // pending (or anything else): a recent application
      m.applied = now - r.between(6, 60) * HOUR;
      if (!bookingHour(m.applied)) m.applied -= 10 * HOUR;
      m.updated = m.applied;
    }
    if (ownerId) ownerSignup[ownerId] = m.applied - r.between(10 / 60, 20) * HOUR;
    return m;
  });
  if (merchantPlan.length) {
    cols = columnsOf('merchant');
    const opt = (v) => (v === undefined ? 'NULL' : num(v));
    const mvals = merchantPlan.map((m) => `(${sqlText(m.merchantId)}::uuid, ${num(m.applied)}, ${opt(m.approved)}, `
      + `${num(m.updated)}, ${opt(m.keyCreated)}, ${opt(m.keyLastUsed)}, ${opt(realLast[m.merchantId])})`).join(',\n');
    const has = (t, c) => cols[t]?.has(c);
    let msql = `BEGIN;\n${header}CREATE TEMP TABLE mplan (merchant_id uuid PRIMARY KEY, applied float8, approved float8, updated float8,
  key_created float8, key_used float8, real_last float8);
INSERT INTO mplan VALUES\n${mvals};
UPDATE merchant_accounts x SET created_at = to_timestamp(m.applied)${has('merchant_accounts', 'updated_at') ? ', updated_at = to_timestamp(m.updated)' : ''}
  FROM mplan m WHERE x.merchant_id = m.merchant_id;
UPDATE merchant_accounts x SET approved_at = to_timestamp(m.approved) FROM mplan m
  WHERE x.merchant_id = m.merchant_id AND m.approved IS NOT NULL AND x.approved_at IS NOT NULL;\n`;
    if (cols.merchant_api_keys) {
      msql += `UPDATE merchant_api_keys x SET created_at = to_timestamp(m.key_created)`
        + (has('merchant_api_keys', 'expires_at') ? `, expires_at = CASE WHEN x.expires_at IS NULL THEN NULL ELSE to_timestamp(m.key_created) + interval '365 days' END` : '')
        + (has('merchant_api_keys', 'last_used_at') ? `, last_used_at = CASE WHEN x.last_used_at IS NULL THEN NULL
            WHEN m.real_last IS NOT NULL AND x.last_used_at >= to_timestamp(m.real_last) - interval '1 minute' THEN x.last_used_at
            ELSE to_timestamp(m.key_used) END` : '')
        + (has('merchant_api_keys', 'revoked_at') ? `, revoked_at = CASE WHEN x.revoked_at IS NULL THEN NULL ELSE to_timestamp(m.key_created) END` : '')
        + ` FROM mplan m WHERE x.merchant_id = m.merchant_id AND m.key_created IS NOT NULL;\n`;
    }
    msql += stepUpdate(cols, 'merchant_order_receipts', 'created_at', "'CREATED'", { offset: 1 });
    psql('merchant', `${msql}COMMIT;`);
    console.log(`   merchant: done (${merchantPlan.length} businesses)`);
  }

  // Accounts: customers signed up 1–20 days before their first order; merchant owners
  // shortly before applying; staff ~5–6 weeks ago. A later real profile change keeps its time.
  const firstOrder = {};
  for (const p of plans) if (p.customerId) firstOrder[p.customerId] = Math.min(firstOrder[p.customerId] ?? Infinity, p.newTimes[0]);
  const signups = users.map(([id, role]) => {
    const r = rng(`signup:${id}`);
    const at = role === 'CUSTOMER' && firstOrder[id] !== undefined ? firstOrder[id] - r.between(1, 20) * DAY
      : role === 'MERCHANT' && ownerSignup[id] !== undefined ? ownerSignup[id]
        : now - r.between(35, 45) * DAY;
    return `(${sqlText(id)}::uuid, ${num(at)})`;
  });
  cols = columnsOf('iam');
  const userSets = [];
  if (cols.user_accounts?.has('created_at')) userSets.push('created_at = to_timestamp(s.at)');
  if (cols.user_accounts?.has('updated_at')) {
    userSets.push(`updated_at = CASE WHEN u.updated_at >= to_timestamp(${num(seededBefore)}) THEN u.updated_at ELSE to_timestamp(s.at) END`);
  }
  psql('iam', `BEGIN;\nCREATE TEMP TABLE signup (id uuid PRIMARY KEY, at float8);\nINSERT INTO signup VALUES\n${signups.join(',\n')};\n`
    + `UPDATE user_accounts u SET ${userSets.join(', ')} FROM signup s WHERE u.public_id = s.id;\nCOMMIT;`);
  console.log('   iam: done (sign-up dates)');

  if (!aCols.processed_telemetry_events) return;
  if (NO_RESTART) {
    console.log('\nRestart analytics-ai-service now: it rebuilds its reports from the moved events when it starts.');
    return;
  }
  // Analytics rebuilds every pending order on startup (AnalyticsProjectionStartup).
  const kubectl = (...a) => execFileSync('kubectl', [...CONTEXT, ...a], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'inherit'] });
  kubectl('-n', APPS_NS, 'rollout', 'restart', 'deploy/analytics-ai-service');
  kubectl('-n', APPS_NS, 'rollout', 'status', 'deploy/analytics-ai-service', '--timeout=600s');
  for (let i = 0; i < 60; i++) {
    const [[pending]] = rows(psql('analytics', 'SELECT count(*) FROM processed_telemetry_events WHERE NOT projection_applied;'));
    if (Number(pending) === 0) break;
    execFileSync(process.execPath, ['-e', 'setTimeout(() => {}, 5000)']);
  }
  const summary = rows(psql('analytics', `SELECT count(*), min(report_date), max(report_date), sum(created), sum(delivered), sum(failed)
    FROM daily_delivery_stats WHERE created + delivered + failed > 0;`))[0];
  console.log(`\nAnalytics now covers ${summary[0]} days (${summary[1]} → ${summary[2]}): created ${summary[3]}, delivered ${summary[4]}, failed ${summary[5]}.`);
}

try { main(); } catch (e) { console.error(`\nTime-shift failed: ${e.message}`); process.exit(1); }
