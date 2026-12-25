// When a pill is due, and what became of each dose. Pure functions: the phone has the same logic in Kotlin
// (app.coco.pills.core.Schedule) and both are tested against fixtures/schedule.json. docs/pills/API.md "Schedule".

export type CalendarSchedule = { type: "calendar"; every: number; unit: "day" | "week" | "month"; times: string[]; start: string };
export type IntervalSchedule = { type: "interval"; everyMinutes: number; from: "taken" | "clock"; first: number };
export type Schedule = CalendarSchedule | IntervalSchedule;

/** What the schedule needs to know about a pill. */
export interface Timed {
	schedule: Schedule;
	startAt: number;
	archivedAt: number | null;
	missedAfterMin: number;
}

export type DoseStatus = "taken" | "skipped" | "missed";

/** The record of a dose, by when it was due. */
export interface DoseRecord {
	dueAt: number;
	status: DoseStatus;
	at: number;
}

/**
 * `taken`, `skipped`, `missed`: recorded (a `missed` found without a record is returned as missed too, see
 * [missedWithoutRecord]); `due`: due and still answerable; `upcoming`: not due yet.
 */
export type OccurrenceState = DoseStatus | "due" | "upcoming";

export interface Occurrence {
	dueAt: number;
	state: OccurrenceState;
	/** When the dose stops being answerable and becomes missed. */
	windowEnd: number;
	/** True when `state` is missed only because the window passed and nobody wrote the record yet. */
	unrecorded?: boolean;
}

const MINUTE = 60_000;
const DAY = 86_400_000;
const MAX_CYCLES = 200_000;

// ---------- Time zones ----------

/** Minutes east of UTC that `timeZone` is at the instant `ms`. */
function offsetMinutes(ms: number, timeZone: string): number {
	const parts = new Intl.DateTimeFormat("en-US", {
		timeZone,
		year: "numeric",
		month: "2-digit",
		day: "2-digit",
		hour: "2-digit",
		minute: "2-digit",
		second: "2-digit",
		hourCycle: "h23",
	}).formatToParts(ms);
	const get = (t: string) => Number(parts.find((p) => p.type === t)!.value);
	const asUtc = Date.UTC(get("year"), get("month") - 1, get("day"), get("hour"), get("minute"), get("second"));
	return Math.round((asUtc - Math.floor(ms / 1000) * 1000) / MINUTE);
}

/**
 * The instant at which a wall clock in `timeZone` shows the given date and time, as java.time resolves it: the earlier
 * of the two when the clock shows it twice (the clocks went back), and pushed forward by the length of the jump when
 * the clock skips it (the clocks went forward).
 */
export function zonedToEpoch(y: number, m: number, d: number, hh: number, mm: number, timeZone: string): number {
	const local = Date.UTC(y, m - 1, d, hh, mm);
	const before = offsetMinutes(local - DAY, timeZone);
	const after = offsetMinutes(local + DAY, timeZone);
	const tBefore = local - before * MINUTE;
	const tAfter = local - after * MINUTE;
	const okBefore = offsetMinutes(tBefore, timeZone) === before;
	const okAfter = offsetMinutes(tAfter, timeZone) === after;
	if (okBefore && okAfter) return Math.min(tBefore, tAfter);
	return okAfter && !okBefore ? tAfter : tBefore;
}

/** The local date (`YYYY-MM-DD`) and minutes since midnight at an instant. */
export function localDateTime(ms: number, timeZone: string): { date: string; minutes: number } {
	const o = offsetMinutes(ms, timeZone);
	const d = new Date(ms + o * MINUTE);
	return { date: d.toISOString().slice(0, 10), minutes: d.getUTCHours() * 60 + d.getUTCMinutes() };
}

export const parseDate = (s: string): { y: number; m: number; d: number } => {
	const [y, m, d] = s.split("-").map(Number);
	return { y, m, d };
};
export const parseTime = (s: string): { hh: number; mm: number } => {
	const [hh, mm] = s.split(":").map(Number);
	return { hh, mm };
};

const dayNumber = (s: string) => {
	const { y, m, d } = parseDate(s);
	return Math.floor(Date.UTC(y, m - 1, d) / DAY);
};
const fromDayNumber = (n: number) => new Date(n * DAY).toISOString().slice(0, 10);

/** The `k`-th date of a calendar cycle: `every` × k days, weeks or months after `start`. */
export function cycleDate(s: CalendarSchedule, k: number): string {
	if (s.unit === "month") {
		const { y, m, d } = parseDate(s.start);
		const months = m - 1 + k * s.every;
		const yy = y + Math.floor(months / 12);
		const mm = ((months % 12) + 12) % 12;
		const last = new Date(Date.UTC(yy, mm + 1, 0)).getUTCDate();
		return new Date(Date.UTC(yy, mm, Math.min(d, last))).toISOString().slice(0, 10);
	}
	return fromDayNumber(dayNumber(s.start) + k * s.every * (s.unit === "week" ? 7 : 1));
}

// ---------- Occurrences ----------

/** How long a dose can still be answered: `missedAfterMin`, but not past the next dose. */
const windowEnd = (dueAt: number, nextDueAt: number | null, missedAfterMin: number) => Math.min(dueAt + missedAfterMin * MINUTE, nextDueAt ?? Infinity);

/** The due instants of a calendar schedule from about `from` up to and including the first one after `until`, oldest first. */
function calendarDueTimes(s: CalendarSchedule, timeZone: string, from: number, until: number): number[] {
	const times = [...new Set(s.times)].sort().map(parseTime);
	const out: number[] = [];
	// Start a cycle before `from`'s day, so that the dose before `from` is there to end nothing and the first is complete.
	let k = 0;
	if (s.unit !== "month") {
		const step = s.every * (s.unit === "week" ? 7 : 1);
		k = Math.max(0, Math.floor((dayNumber(localDateTime(from, timeZone).date) - dayNumber(s.start)) / step) - 1);
	}
	for (; k < MAX_CYCLES; k++) {
		const { y, m, d } = parseDate(cycleDate(s, k));
		for (const t of times) {
			const due = zonedToEpoch(y, m, d, t.hh, t.mm, timeZone);
			out.push(due);
			if (due > until) return out;
		}
	}
	return out;
}

/**
 * Every dose of a pill due in [`from`, `until`] with what became of it, oldest first. `records` are the recorded
 * doses by `dueAt`. Doses before `startAt` or after `archivedAt` don't exist. For an interval that counts from the
 * last intake the chain is followed from the start of the schedule, and ends at the first dose still waiting.
 */
export function occurrences(p: Timed, records: Map<number, DoseRecord>, timeZone: string, now: number, from: number, until: number): Occurrence[] {
	const limit = Math.min(until, p.archivedAt ?? Infinity);
	const stateOf = (dueAt: number, nextDueAt: number | null): Occurrence => {
		const rec = records.get(dueAt);
		const end = windowEnd(dueAt, nextDueAt, p.missedAfterMin);
		if (rec) return { dueAt, state: rec.status, windowEnd: end };
		if (now >= end) return { dueAt, state: "missed", windowEnd: end, unrecorded: true };
		return { dueAt, state: dueAt <= now ? "due" : "upcoming", windowEnd: end };
	};
	const s = p.schedule;
	const out: Occurrence[] = [];

	if (s.type === "calendar") {
		const dues = calendarDueTimes(s, timeZone, Math.max(from, p.startAt), limit).filter((t) => t >= p.startAt);
		dues.forEach((due, i) => {
			if (due >= from && due <= limit) out.push(stateOf(due, dues[i + 1] ?? null));
		});
		return out;
	}

	const step = s.everyMinutes * MINUTE;
	if (s.from === "clock") {
		let n = Math.max(0, Math.floor((Math.max(from, p.startAt) - s.first) / step) - 1);
		for (let due = s.first + n * step; due <= limit; due = s.first + ++n * step) {
			if (due >= from && due >= p.startAt) out.push(stateOf(due, due + step));
		}
		return out;
	}

	// From the last intake: each dose is due `step` after the previous one was taken (or was due, if it was skipped or missed).
	let due = Math.max(s.first, p.startAt);
	for (let i = 0; due <= limit && i < MAX_CYCLES; i++) {
		const rec = records.get(due);
		const o = stateOf(due, due + step);
		if (due >= from) out.push(o);
		if (rec?.status === "taken") due = Math.max(rec.at + step, due + MINUTE);
		else if (rec || o.state === "missed") due += step;
		else break;
	}
	return out;
}

/** The doses that are missed because their window passed but have no record yet: the records a device must write. */
export const missedWithoutRecord = (occ: Occurrence[]) => occ.filter((o) => o.unrecorded).map((o) => o.dueAt);

/** The next dose that isn't answered: the one due now (if any), else the next one coming. Null when nothing is left. */
export function nextDose(p: Timed, records: Map<number, DoseRecord>, timeZone: string, now: number): Occurrence | null {
	const horizon = now + 400 * DAY;
	const occ = occurrences(p, records, timeZone, now, Math.max(p.startAt, now - 2 * DAY), horizon);
	return occ.find((o) => o.state === "due" || o.state === "upcoming") ?? null;
}

// ---------- Validation ----------

const TIME = /^([01]\d|2[0-3]):[0-5]\d$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;
export const MAX_TIMES = 12;
export const MAX_EVERY_MINUTES = 7 * 24 * 60;

/** A schedule as sent by a client, or a message saying what is wrong with it. */
export function parseSchedule(raw: unknown): Schedule | string {
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) return "schedule must be an object";
	const r = raw as Record<string, unknown>;
	if (r.type === "calendar") {
		if (!Number.isInteger(r.every) || (r.every as number) < 1 || (r.every as number) > 365) return "every must be a whole number from 1 to 365";
		if (r.unit !== "day" && r.unit !== "week" && r.unit !== "month") return "unit must be day, week or month";
		if (!Array.isArray(r.times) || r.times.length < 1 || r.times.length > MAX_TIMES || !r.times.every((t) => typeof t === "string" && TIME.test(t))) {
			return `times must list 1–${MAX_TIMES} clock times like "08:00"`;
		}
		if (typeof r.start !== "string" || !DATE.test(r.start) || Number.isNaN(Date.parse(`${r.start}T00:00:00Z`)) || new Date(`${r.start}T00:00:00Z`).toISOString().slice(0, 10) !== r.start) {
			return "start must be a date like 2026-12-20";
		}
		return { type: "calendar", every: r.every as number, unit: r.unit, times: [...new Set(r.times as string[])].sort(), start: r.start };
	}
	if (r.type === "interval") {
		if (!Number.isInteger(r.everyMinutes) || (r.everyMinutes as number) < 5 || (r.everyMinutes as number) > MAX_EVERY_MINUTES) return "everyMinutes must be a whole number from 5 to 10080";
		if (r.from !== "taken" && r.from !== "clock") return "from must be taken or clock";
		if (!Number.isInteger(r.first) || (r.first as number) < 0) return "first must be a time in epoch milliseconds";
		return { type: "interval", everyMinutes: r.everyMinutes as number, from: r.from, first: r.first as number };
	}
	return "schedule type must be calendar or interval";
}

/** The last millisecond of the local day that contains `ms`. */
export function endOfLocalDay(ms: number, timeZone: string): number {
	const { y, m, d } = parseDate(localDateTime(ms, timeZone).date);
	const next = parseDate(new Date(Date.UTC(y, m - 1, d + 1)).toISOString().slice(0, 10));
	return zonedToEpoch(next.y, next.m, next.d, 0, 0, timeZone) - 1;
}
