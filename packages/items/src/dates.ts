/**
 * The days of `after:` / `before:` (docs/SHARED.md §2): a `YYYY-MM-DD` of the Gregorian calendar, meant in the person's
 * time zone.
 */
import type { CocoQuery } from "./query";

/** Epoch ms bounds of a query's days: `from` included, `to` excluded. */
export interface DateRange {
	from: number | null;
	to: number | null;
}

const DAY = /^(\d{4})-(\d{2})-(\d{2})$/;
const DAY_MS = 86_400_000;

/** `value` when it is a day that exists, else null. */
export function isoDay(value: string): string | null {
	const m = DAY.exec(value);
	if (!m || m[1] === "0000") return null;
	const [y, month, d] = [Number(m[1]), Number(m[2]), Number(m[3])];
	const date = new Date(Date.UTC(2000, month - 1, d));
	date.setUTCFullYear(y);
	return date.getUTCMonth() === month - 1 && date.getUTCDate() === d ? value : null;
}

/** True when `tz` is a time zone this runtime knows. */
export function isTimeZone(tz: string): boolean {
	if (!/^[A-Za-z][A-Za-z0-9_+\-/]{0,63}$/.test(tz)) return false;
	try {
		new Intl.DateTimeFormat("en-US", { timeZone: tz });
		return true;
	} catch {
		return false;
	}
}

const formats = new Map<string, Intl.DateTimeFormat>();

/** The wall clock of `at` in `tz`, as if it were UTC: the difference to `at` is the zone's offset. */
function wallClock(at: number, tz: string): number {
	let f = formats.get(tz);
	if (!f) {
		f = new Intl.DateTimeFormat("en-US", { timeZone: tz, hourCycle: "h23", year: "numeric", month: "numeric", day: "numeric", hour: "numeric", minute: "numeric", second: "numeric" });
		formats.set(tz, f);
	}
	const p = Object.fromEntries(f.formatToParts(at).map((x) => [x.type, Number(x.value)]));
	return Date.UTC(p.year!, p.month! - 1, p.day, p.hour, p.minute, p.second);
}

/** The first instant of the day `iso` in `tz` (epoch ms), also when a clock change skips that midnight. */
export function dayStart(iso: string, tz: string): number {
	const midnight = Date.parse(`${iso}T00:00:00Z`);
	const offset = (at: number) => wallClock(at, tz) - at;
	const candidates = [midnight - offset(midnight - DAY_MS), midnight - offset(midnight + DAY_MS)];
	const exact = candidates.filter((at) => wallClock(at, tz) === midnight);
	// No instant reads 00:00: the clocks jumped over it, and the day starts at the jump (the later guess).
	return exact.length ? Math.min(...exact) : Math.max(...candidates);
}

export function dateRange(q: Pick<CocoQuery, "after" | "before">, tz: string): DateRange {
	return { from: q.after ? dayStart(q.after, tz) : null, to: q.before ? dayStart(q.before, tz) : null };
}
