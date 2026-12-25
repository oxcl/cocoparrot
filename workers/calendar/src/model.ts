// Calendars, events and alerts as the API carries them (docs/calendar/API.md "Data"): types, and validation of what a
// client sends.
import { daysInMonth, formatRule, isTimeZone, localRule, parseIso, parseRule, ruleProblem, type Calendar as DateSystem } from "@coco/calendar";
import type { Alert, Attendee, AttendeeStatus, Mailbox } from "@coco/calendar/ics";
import { HttpError } from "@coco/worker-kit";

export type { Alert, Attendee, AttendeeStatus, Mailbox };

export interface Calendar {
	id: string;
	name: string;
	color: string;
	kind: "own" | "external" | "birthdays" | "pills";
	visible: boolean;
	/** External calendars only. */
	accountId?: number;
	accountEmail?: string;
	provider?: "google" | "microsoft";
	error?: string | null;
	isDefault: boolean;
	alerts: Alert[];
	allDayAlerts: Alert[];
	position: number;
	updatedAt: number;
}

export interface Person {
	kind: "birthday" | "anniversary" | "death" | "other";
	label: string;
	calendar: DateSystem;
	month: number;
	day: number;
	year: number | null;
}

export interface Event {
	id: string;
	calendarId: string;
	/** A reminder is one moment (`end` is `start`) that rings until it is done; it always has alerts of its own. */
	kind: "event" | "reminder";
	uid: string;
	title: string;
	location: string;
	notes: string;
	url: string;
	allDay: boolean;
	start: string;
	end: string;
	timeZone: string;
	color: string | null;
	rrule: string | null;
	exdates: string[];
	seriesId: string | null;
	originalStart: string | null;
	alerts: Alert[] | null;
	status: "confirmed" | "tentative" | "cancelled";
	busy: boolean;
	organizer: Mailbox | null;
	attendees: Attendee[];
	response: AttendeeStatus | null;
	sequence: number;
	link: string | null;
	person: Person | null;
	/** When a reminder was done; null while it isn't. */
	doneAt: number | null;
	createdAt: number;
	updatedAt: number;
}

export interface EventAlerts {
	key: string;
	alerts: Alert[] | null;
	updatedAt: number;
}

/** The icons an event can have in the month; the phones draw them (`MarkIcon`). */
export const MARK_ICONS = [
	"morning", "middle", "night", "birthday", "holiday", "meeting", "call", "interview", "work", "travel", "health", "study", "money", "food", "party", "sport", "home", "heart", "flower", "star",
] as const; // prettier-ignore

/** What the month shows of an event (of its whole series). */
export interface EventMark {
	/** The series' id, else the event's. */
	key: string;
	/** Null: whatever fits the event by itself. `none`: it isn't in the month. */
	icon: (typeof MARK_ICONS)[number] | "none" | null;
	/** Beside the icon; empty for the icon alone. */
	label: string;
	updatedAt: number;
}

/** A row that was deleted: only its id and when. */
export interface Tombstone {
	id: string;
	deleted: true;
	updatedAt: number;
}
export const isTombstone = (r: object): r is Tombstone => "deleted" in r;

/** A row of a sync that was not saved. */
export interface Rejected {
	kind: "calendar" | "event" | "alerts" | "mark";
	/** The row's id (or key), "" when it has none that can be read. */
	id: string;
	error: string;
}

export const MAX_CHANGES = 500;
export const MAX_TITLE = 500;
export const MAX_LOCATION = 1000;
export const MAX_NOTES = 20_000;
export const MAX_URL = 2000;
export const MAX_ATTENDEES = 200;
export const MAX_ALERTS = 10;
export const MAX_EXDATES = 2000;
/** An alert's `before`, in minutes. */
export const MIN_BEFORE = -1440;
export const MAX_BEFORE = 40_320;

/** A plain alert: once, as a notification. */
export const notification = (before: number): Alert => ({ before, style: "notification", snoozeMin: 10, nagEveryMin: 10, nagMax: 6 });

/** What a reminder has when nobody said otherwise: at its time, again every 10 minutes until it is answered. */
export const REMINDER_ALERTS: Alert[] = [{ ...notification(0), style: "nag" }];

const bad = (message: string): never => {
	throw new HttpError(400, message);
};
export const isObject = (v: unknown): v is Record<string, unknown> => !!v && typeof v === "object" && !Array.isArray(v);
const ID = /^[A-Za-z0-9_-]{8,64}$/;
const MARK_KEY = /^[A-Za-z0-9_-]{8,64}$/;
const MAX_LABEL = 40;
const KEY = /^[A-Za-z0-9_-]{8,64}:[A-Za-z0-9_-]{8,64}$/;
const COLOR = /^#[0-9a-fA-F]{6}$/;

const intIn = (v: unknown, lo: number, hi: number, what: string): number =>
	Number.isInteger(v) && (v as number) >= lo && (v as number) <= hi ? (v as number) : bad(`${what} must be a whole number from ${lo} to ${hi}`);
const time = (v: unknown, what: string): number => (Number.isInteger(v) && (v as number) >= 0 && (v as number) < 4_102_444_800_000 ? (v as number) : bad(`${what} must be a time in epoch milliseconds`));
const bool = (v: unknown, what: string): boolean => (typeof v === "boolean" ? v : bad(`${what} must be true or false`));
const oneOf = <T extends string>(v: unknown, values: readonly T[], what: string): T => ((values as readonly unknown[]).includes(v) ? (v as T) : bad(`${what} must be one of ${values.join(", ")}`));
const text = (v: unknown, max: number, what: string, required = false): string => {
	const s = v === undefined || v === null ? "" : typeof v === "string" ? v.replace(/\0/g, "").trim() : bad(`${what} must be text`);
	if (s.length > max || (required && !s)) bad(`${what} must be ${required ? "1" : "0"}–${max} characters`);
	return s;
};
const list = (v: unknown, max: number, what: string): unknown[] => {
	if (!Array.isArray(v)) return bad(`${what} must be a list`);
	return v.length <= max ? v : bad(`${what} can have at most ${max}`);
};
const color = (v: unknown): string => (typeof v === "string" && COLOR.test(v) ? v.toLowerCase() : bad("color must be like #d93025"));

export const validId = (v: unknown, what = "id"): string => (typeof v === "string" && ID.test(v) ? v : bad(`${what} must be 8–64 characters of A-Z, a-z, 0-9, _ and -`));

/** "YYYY-MM-DD" of a day that exists. */
export function isDate(v: unknown): v is string {
	const d = typeof v === "string" ? parseIso(v) : null;
	return !!d && d.y >= 1 && d.m >= 1 && d.m <= 12 && d.d >= 1 && d.d <= daysInMonth("gregorian", d.y, d.m);
}
/** A start in the form an event uses: a date, or "YYYY-MM-DDTHH:MM". */
export const isStart = (v: unknown, allDay: boolean): v is string =>
	allDay ? isDate(v) : typeof v === "string" && /^.{10}T([01]\d|2[0-3]):[0-5]\d$/.test(v) && isDate(v.slice(0, 10));
const start = (v: unknown, allDay: boolean, what: string): string => (isStart(v, allDay) ? v : bad(`${what} must be like ${allDay ? "2026-12-24" : "2026-12-24T18:30"}`));

export function parseAlerts(v: unknown, what = "alerts"): Alert[] {
	return list(v, MAX_ALERTS, what).map((a) => {
		if (!isObject(a)) return bad(`Every one of ${what} must be an object`);
		return {
			before: intIn(a.before, MIN_BEFORE, MAX_BEFORE, "before"),
			style: oneOf(a.style ?? "notification", ["notification", "nag", "alarm"] as const, "style"),
			snoozeMin: intIn(a.snoozeMin ?? 10, 1, 240, "snoozeMin"),
			nagEveryMin: intIn(a.nagEveryMin ?? 10, 1, 240, "nagEveryMin"),
			nagMax: intIn(a.nagMax ?? 6, 0, 50, "nagMax"),
		};
	});
}

/** What a client may say about a calendar. The kind and what belongs to an external one are the server's. */
export type CalendarInput = Pick<Calendar, "id" | "name" | "color" | "visible" | "isDefault" | "alerts" | "allDayAlerts" | "position" | "updatedAt"> & { kind: string };

export function parseCalendar(raw: unknown): CalendarInput | Tombstone {
	if (!isObject(raw)) return bad("Every calendar must be an object");
	const id = validId(raw.id, "calendar id");
	const updatedAt = time(raw.updatedAt, "updatedAt");
	if (raw.deleted === true) return { id, deleted: true, updatedAt };
	return {
		id,
		name: text(raw.name, 100, "name", true),
		color: color(raw.color),
		kind: oneOf(raw.kind ?? "own", ["own", "external", "birthdays", "pills"] as const, "kind"),
		visible: bool(raw.visible ?? true, "visible"),
		isDefault: bool(raw.isDefault ?? false, "isDefault"),
		alerts: parseAlerts(raw.alerts ?? []),
		allDayAlerts: parseAlerts(raw.allDayAlerts ?? [], "allDayAlerts"),
		position: intIn(raw.position ?? 0, 0, 1_000_000, "position"),
		updatedAt,
	};
}

const STATUSES = ["accepted", "tentative", "declined", "needs-action"] as const;
const mailbox = (raw: unknown, what: string): Mailbox => (isObject(raw) ? { name: text(raw.name, 200, `${what}'s name`), email: text(raw.email, 320, `${what}'s email`) } : bad(`${what} must be an object`));

/** The rule in the one way it is written, with UNTIL in the event's own time. */
export function parseRrule(raw: unknown, allDay: boolean, timeZone: string): string | null {
	if (raw === null || raw === undefined || raw === "") return null;
	if (typeof raw !== "string") return bad("rrule must be text");
	const rule = parseRule(raw);
	return rule ? formatRule(localRule(rule, allDay ? null : timeZone)) : bad(`This way of repeating can't be used: ${ruleProblem(raw)}`);
}

/** An event of an own calendar (or its tombstone) as a client sends it. */
export function parseEvent(raw: unknown): Event | Tombstone {
	if (!isObject(raw)) return bad("Every event must be an object");
	const id = validId(raw.id, "event id");
	const updatedAt = time(raw.updatedAt, "updatedAt");
	if (raw.deleted === true) return { id, deleted: true, updatedAt };

	const kind = oneOf(raw.kind ?? "event", ["event", "reminder"] as const, "kind");
	const reminder = kind === "reminder";
	const allDay = bool(raw.allDay ?? false, "allDay");
	if (reminder && allDay) bad("A reminder needs a time of day");
	const timeZone = text(raw.timeZone ?? "UTC", 64, "timeZone", true);
	if (!isTimeZone(timeZone)) bad("timeZone must be an IANA time zone such as Europe/Berlin");
	const starts = start(raw.start, allDay, "start");
	const ends = reminder ? starts : start(raw.end, allDay, "end");
	if (allDay ? ends <= starts : ends < starts) bad("The end must be after the start");

	const seriesId = (raw.seriesId ?? null) === null ? null : validId(raw.seriesId, "seriesId");
	const originalStart = raw.originalStart ?? null;
	// Its form is the series', which may be all-day while this one time is not.
	if (originalStart !== null && !isStart(originalStart, true) && !isStart(originalStart, false)) bad("originalStart must be the start of an occurrence");
	if (seriesId !== null && originalStart === null) bad("An event with a seriesId needs its originalStart");
	const rrule = parseRrule(raw.rrule, allDay, timeZone);
	if (rrule && originalStart !== null) bad("An event that replaces one occurrence can't repeat");
	const doneAt = (raw.doneAt ?? null) === null ? null : time(raw.doneAt, "doneAt");
	if (doneAt !== null && !reminder) bad("Only a reminder can be done");
	if (doneAt !== null && rrule) bad("A repeating reminder is done one time at a time");
	const alerts = (raw.alerts ?? null) === null ? null : parseAlerts(raw.alerts);

	return {
		id,
		kind,
		calendarId: validId(raw.calendarId, "calendarId"),
		uid: text(raw.uid, 1000, "uid", true),
		title: text(raw.title, MAX_TITLE, "title"),
		location: text(raw.location, MAX_LOCATION, "location"),
		notes: text(raw.notes, MAX_NOTES, "notes"),
		url: text(raw.url, MAX_URL, "url"),
		allDay,
		start: starts,
		end: ends,
		timeZone,
		color: (raw.color ?? null) === null ? null : color(raw.color),
		rrule,
		exdates: rrule ? [...new Set(list(raw.exdates ?? [], MAX_EXDATES, "exdates").map((d) => start(d, allDay, "Every one of exdates")))].sort() : [],
		seriesId,
		originalStart: originalStart as string | null,
		alerts: alerts ?? (reminder ? REMINDER_ALERTS : null),
		status: oneOf(raw.status ?? "confirmed", ["confirmed", "tentative", "cancelled"] as const, "status"),
		busy: !reminder && bool(raw.busy ?? true, "busy"),
		organizer: (raw.organizer ?? null) === null ? null : mailbox(raw.organizer, "organizer"),
		attendees: list(raw.attendees ?? [], MAX_ATTENDEES, "attendees").map((a) => ({
			...mailbox(a, "attendee"),
			status: oneOf((a as Record<string, unknown>).status ?? "needs-action", STATUSES, "An attendee's status"),
			self: bool((a as Record<string, unknown>).self ?? false, "self"),
		})),
		response: (raw.response ?? null) === null ? null : oneOf(raw.response, STATUSES, "response"),
		sequence: intIn(raw.sequence ?? 0, 0, 1_000_000_000, "sequence"),
		// Only the calendars of others have these.
		link: null,
		person: null,
		doneAt,
		createdAt: time(raw.createdAt ?? updatedAt, "createdAt"),
		updatedAt,
	};
}

export function parseEventAlerts(raw: unknown): EventAlerts {
	if (!isObject(raw)) return bad("Every one of alerts must be an object");
	if (typeof raw.key !== "string" || !KEY.test(raw.key)) return bad("key must be <calendarId>:<seriesId or id>");
	return { key: raw.key, alerts: (raw.alerts ?? null) === null ? null : parseAlerts(raw.alerts), updatedAt: time(raw.updatedAt, "updatedAt") };
}

export function parseEventMark(raw: unknown): EventMark {
	if (!isObject(raw)) return bad("Every one of marks must be an object");
	if (typeof raw.key !== "string" || !MARK_KEY.test(raw.key)) return bad("key must be the seriesId or id of an event");
	return {
		key: raw.key,
		icon: (raw.icon ?? null) === null ? null : oneOf(raw.icon, ["none", ...MARK_ICONS] as const, "icon"),
		label: text(raw.label, MAX_LABEL, "label"),
		updatedAt: time(raw.updatedAt, "updatedAt"),
	};
}

/** The body of POST /sync. Rows that can't be read are in `rejected`; only a body of the wrong shape is an error. */
export interface SyncRequest {
	cursor: number;
	calendars: (CalendarInput | Tombstone)[];
	events: (Event | Tombstone)[];
	alerts: EventAlerts[];
	marks: EventMark[];
	rejected: Rejected[];
}

export function parseSyncRequest(raw: Record<string, unknown>): SyncRequest {
	const rejected: Rejected[] = [];
	let total = 0;
	const rows = <T>(kind: Rejected["kind"], field: string, idField: string, parse: (row: unknown) => T): T[] => {
		const sent = list(raw[field] ?? [], Infinity, field);
		total += sent.length;
		if (total > MAX_CHANGES) bad(`At most ${MAX_CHANGES} changes at a time`);
		return sent.flatMap((row) => {
			try {
				return [parse(row)];
			} catch (err) {
				if (!(err instanceof HttpError)) throw err;
				const id = isObject(row) && typeof row[idField] === "string" ? (row[idField] as string).slice(0, 200) : "";
				rejected.push({ kind, id, error: err.message });
				return [];
			}
		});
	};
	if (raw.cursor !== undefined && !(Number.isInteger(raw.cursor) && (raw.cursor as number) >= 0)) bad("cursor must be a whole number");
	return {
		cursor: (raw.cursor as number | undefined) ?? 0,
		calendars: rows("calendar", "calendars", "id", parseCalendar),
		events: rows("event", "events", "id", parseEvent),
		alerts: rows("alerts", "alerts", "key", parseEventAlerts),
		marks: rows("mark", "marks", "key", parseEventMark),
		rejected,
	};
}
