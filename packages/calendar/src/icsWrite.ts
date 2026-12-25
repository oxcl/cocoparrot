// Writing .ics files: events (writeIcs) and the answer to an invitation (buildReply).
import { fromDayNumber } from "./dates";
import type { Alert, AttendeeStatus, IcsEvent, Mailbox } from "./ics";
import { dayOf, formatRule, localRule, parseRule, weekday } from "./recurrence";
import { epochToZoned, isTimeZone, offsetAt, transitions, wallMinutes, wallText, zonedToEpoch } from "./zones";

export interface WriteIcsOptions {
	/** Default PUBLISH. */
	method?: string;
	/** Who made the file. */
	prodId?: string;
	/** A name for the calendar, for programs that import it as one. */
	name?: string;
	/** DTSTAMP, epoch ms. Default now. */
	now?: number;
}

const PROD_ID = "-//Coco//Coco Calendar//EN";
const DAY_CODES = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"];

// ---------- Text ----------

/** Splits a line at 75 octets; a character is never cut. */
function fold(line: string): string {
	let out = "";
	let bytes = 0;
	for (const ch of line) {
		const code = ch.codePointAt(0)!;
		const size = code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 4;
		if (bytes + size > 75) {
			out += "\r\n ";
			bytes = 1;
		}
		out += ch;
		bytes += size;
	}
	return out;
}

/** Without control characters: a line break in a value would start a new property. */
const oneLine = (s: string) => s.replace(/[\u0000-\u0008\u000a-\u001f\u007f]/g, "");
const escape = (s: string) =>
	s
		.split(/\r\n?|\n/)
		.map((line) => oneLine(line).replace(/[\\;,]/g, "\\$&"))
		.join("\\n");
/** A parameter's value: quoted when needed, with RFC 6868's ^ for quotes and line breaks. */
function param(s: string): string {
	const text = oneLine(s.replace(/\^/g, "^^").replace(/"/g, "^'").replace(/\r\n?|\n/g, "^n"));
	return /[,;:]/.test(text) ? `"${text}"` : text;
}
const address = (who: Mailbox) => `${who.name ? `;CN=${param(who.name)}` : ""}:mailto:${who.email.replace(/[\s\u0000-\u001f\u007f]/g, "")}`;

// ---------- Times ----------

const digits = (local: string) => local.replace(/[-:]/g, "") + (local.length > 10 ? "00" : "");
const utc = (at: number) => `${digits(epochToZoned(at, "UTC"))}Z`;
const zoneOf = (timeZone: string) => (isTimeZone(timeZone) && !/^(Etc\/)?(UTC|GMT)$/.test(timeZone) ? timeZone : null);

/** `;TZID=Europe/Berlin:20261224T183000`, `;VALUE=DATE:20261224` or `:20261224T173000Z`. */
function timeValue(locals: string[], allDay: boolean, timeZone: string): string {
	if (allDay) return `;VALUE=DATE:${locals.map((l) => digits(l.slice(0, 10))).join(",")}`;
	const zone = zoneOf(timeZone);
	return zone ? `;TZID=${zone}:${locals.map(digits).join(",")}` : `:${locals.map((l) => `${digits(l)}Z`).join(",")}`;
}

/** The rule as other programs want it: UNTIL in UTC, or a date for an all-day event. */
function rruleValue(event: IcsEvent): string | null {
	const rule = event.rrule ? parseRule(event.rrule) : null;
	if (!rule) return null;
	const { until } = localRule(rule, event.allDay ? null : event.timeZone);
	if (until === null) return formatRule(rule);
	if (event.allDay) return formatRule({ ...rule, until });
	const at = zonedToEpoch(until.length === 10 ? `${until}T23:59` : until, event.timeZone);
	return formatRule({ ...rule, until: `${epochToZoned(at, "UTC")}Z` });
}

// ---------- VTIMEZONE ----------

interface Change {
	/** When it happens, on the wall clock before it. */
	local: string;
	before: number;
	after: number;
}

const YEAR = 31_556_952_000;
/** Changes this many years after the last event decide whether a zone follows a yearly rule. */
const YEARS_AHEAD = 10;

function offsetText(ms: number): string {
	const s = Math.abs(Math.round(ms / 1000));
	const two = (n: number) => String(n).padStart(2, "0");
	return `${ms < 0 ? "-" : "+"}${two(Math.floor(s / 3600))}${two(Math.floor(s / 60) % 60)}${s % 60 ? two(s % 60) : ""}`;
}

function observance(c: Change, daylight: boolean, rrule?: string): string[] {
	const kind = daylight ? "DAYLIGHT" : "STANDARD";
	return [`BEGIN:${kind}`, `DTSTART:${digits(c.local)}`, `TZOFFSETFROM:${offsetText(c.before)}`, `TZOFFSETTO:${offsetText(c.after)}`, ...(rrule ? [`RRULE:${rrule}`] : []), `END:${kind}`];
}

/** The yearly rule that gives exactly these changes ("last Sunday of March, 02:00"), one a year; null when there is none. */
function yearlyRule(changes: Change[]): string | null {
	const at = changes.map((c) => {
		const day = dayOf(c.local);
		const { y, m, d } = fromDayNumber("gregorian", day);
		return { y, m, day: weekday(day), nth: Math.ceil(d / 7), last: fromDayNumber("gregorian", day + 7).m !== m, time: c.local.slice(11), after: c.after, before: c.before };
	});
	const a = at[0];
	if (!a || at.some((b, i) => b.y !== a.y + i || b.m !== a.m || b.day !== a.day || b.time !== a.time || b.after !== a.after || b.before !== a.before)) return null;
	const n = at.every((b) => b.last) ? -1 : at.every((b) => b.nth === a.nth) ? a.nth : null;
	return n === null ? null : `FREQ=YEARLY;BYMONTH=${a.m};BYDAY=${n}${DAY_CODES[a.day]}`;
}

/** A VTIMEZONE that is right from the year of `from` to at least that of `to` (local times). */
function timeZoneLines(zone: string, from: string, to: string): string[] {
	// Before 1900 there was no daylight saving, and nobody can know it for 2200.
	const firstYear = Math.min(Math.max(Number(from.slice(0, 4)), 1900), 2200);
	const newYear = `${firstYear}-01-01T00:00`;
	const begin = zonedToEpoch(newYear, zone);
	const lastYear = Math.max(Math.min(Number(to.slice(0, 4)), 2200), firstYear) + YEARS_AHEAD;
	const changes = transitions(zone, begin, begin + (lastYear - firstYear + 1) * YEAR)
		.map((t): Change => ({ local: wallText(Math.floor((t.at + t.before) / 60_000)), before: t.before, after: t.after }))
		.filter((c) => Number(c.local.slice(0, 4)) <= lastYear);
	const offset = offsetAt(begin, zone);
	const lines = ["BEGIN:VTIMEZONE", `TZID:${zone}`, ...observance({ local: newYear, before: offset, after: offset }, !!changes.length && changes[0].after < offset)];

	// As early as possible the changes follow two yearly rules; the ones before are written one by one.
	let regular: { from: number; rules: [string, string] } | null = null;
	for (let year = firstYear; !regular && year <= lastYear - 5; year++) {
		const rest = changes.filter((c) => Number(c.local.slice(0, 4)) >= year);
		const up = yearlyRule(rest.filter((c) => c.after > c.before));
		const down = yearlyRule(rest.filter((c) => c.after < c.before));
		if (up && down && rest.length === 2 * (lastYear - year + 1)) regular = { from: year, rules: [up, down] };
	}
	const done = new Set<boolean>();
	for (const c of changes) {
		const daylight = c.after > c.before;
		if (!regular || Number(c.local.slice(0, 4)) < regular.from) lines.push(...observance(c, daylight));
		else if (!done.has(daylight)) {
			done.add(daylight);
			lines.push(...observance(c, daylight, regular.rules[daylight ? 0 : 1]));
		}
	}
	return [...lines, "END:VTIMEZONE"];
}

/** A VTIMEZONE for every zone the events use, over the years they need it. */
function timeZones(events: IcsEvent[]): string[] {
	const used = new Map<string, { from: string; to: string }>();
	for (const e of events) {
		const zone = e.allDay ? null : zoneOf(e.timeZone);
		if (!zone) continue;
		const from = e.originalStart !== null && e.originalStart < e.start ? e.originalStart : e.start;
		const known = used.get(zone);
		used.set(zone, { from: known && known.from < from ? known.from : from, to: known && known.to > e.end ? known.to : e.end });
	}
	return [...used].flatMap(([zone, { from, to }]) => timeZoneLines(zone, from, to));
}

// ---------- Events ----------

function alarmLines(alert: Alert, title: string): string[] {
	const lines = ["BEGIN:VALARM", `ACTION:${alert.style === "alarm" ? "AUDIO" : "DISPLAY"}`, `TRIGGER:${alert.before > 0 ? "-" : ""}PT${Math.abs(alert.before)}M`];
	if (alert.style !== "alarm") lines.push(`DESCRIPTION:${escape(title || "Reminder")}`);
	if (alert.style !== "notification" && alert.nagMax > 0) lines.push(`REPEAT:${alert.nagMax}`, `DURATION:PT${alert.nagEveryMin}M`);
	return [...lines, "END:VALARM"];
}

/** UID, SEQUENCE and which occurrence: what says which event it is. */
function identity(e: IcsEvent, series: IcsEvent | undefined, now: number): string[] {
	const lines = [`UID:${escape(e.uid)}`, `DTSTAMP:${utc(now)}`, `SEQUENCE:${e.sequence}`];
	const { allDay, timeZone } = series ?? e;
	if (e.originalStart !== null) lines.push(`RECURRENCE-ID${timeValue([e.originalStart], allDay && e.originalStart.length === 10, timeZone)}`);
	return lines;
}

const times = (e: IcsEvent) => [`DTSTART${timeValue([e.start], e.allDay, e.timeZone)}`, `DTEND${timeValue([e.end], e.allDay, e.timeZone)}`];

const PARTSTAT: Record<AttendeeStatus, string> = { accepted: "ACCEPTED", tentative: "TENTATIVE", declined: "DECLINED", "needs-action": "NEEDS-ACTION" };

function eventLines(e: IcsEvent, series: IcsEvent | undefined, now: number): string[] {
	const rrule = rruleValue(e);
	const lines = ["BEGIN:VEVENT", ...identity(e, series, now), ...times(e)];
	if (rrule) lines.push(`RRULE:${rrule}`);
	if (rrule && e.exdates.length) lines.push(`EXDATE${timeValue(e.exdates, e.allDay, e.timeZone)}`);
	lines.push(`SUMMARY:${escape(e.title)}`);
	if (e.location) lines.push(`LOCATION:${escape(e.location)}`);
	if (e.notes) lines.push(`DESCRIPTION:${escape(e.notes)}`);
	if (e.url) lines.push(`URL:${oneLine(e.url)}`);
	lines.push(`STATUS:${e.status.toUpperCase()}`, `TRANSP:${e.busy ? "OPAQUE" : "TRANSPARENT"}`);
	if (e.organizer) lines.push(`ORGANIZER${address(e.organizer)}`);
	for (const a of e.attendees) lines.push(`ATTENDEE;PARTSTAT=${PARTSTAT[a.status]}${address(a)}`);
	for (const alert of e.alerts ?? []) lines.push(...alarmLines(alert, e.title));
	return [...lines, "END:VEVENT"];
}

function calendarText(method: string, options: WriteIcsOptions, body: string[]): string {
	const head = ["BEGIN:VCALENDAR", "VERSION:2.0", `PRODID:${escape(options.prodId ?? PROD_ID)}`, "CALSCALE:GREGORIAN", `METHOD:${method.replace(/[^A-Z-]/gi, "")}`];
	if (options.name) head.push(`X-WR-CALNAME:${escape(options.name)}`);
	return [...head, ...body, "END:VCALENDAR"].map((l) => `${fold(l)}\r\n`).join("");
}

/** The series an event with `originalStart` belongs to, among `events`. */
const seriesIn = (events: IcsEvent[]) => new Map(events.filter((e) => e.originalStart === null).map((e) => [e.uid, e]));

/** Events (a series with the rows that replace its occurrences, or many) as an .ics file. */
export function writeIcs(events: IcsEvent[], options: WriteIcsOptions = {}): string {
	const now = options.now ?? Date.now();
	const series = seriesIn(events);
	return calendarText(options.method ?? "PUBLISH", options, [
		...timeZones(events),
		...events.flatMap((e) => eventLines(e, e.originalStart === null ? undefined : series.get(e.uid), now)),
	]);
}

/**
 * The answer to an invitation, for the organizer (iMIP `METHOD:REPLY`): the event's identity and only the one who
 * answers. For a single occurrence pass its series too when it is known: RECURRENCE-ID is in the series' form.
 */
export function buildReply(
	event: IcsEvent,
	attendee: Mailbox,
	response: Exclude<AttendeeStatus, "needs-action">,
	options: Pick<WriteIcsOptions, "prodId" | "now"> & { series?: IcsEvent } = {},
): string {
	const body = ["BEGIN:VEVENT", ...identity(event, options.series, options.now ?? Date.now()), ...times(event), `SUMMARY:${escape(event.title)}`];
	if (event.organizer) body.push(`ORGANIZER${address(event.organizer)}`);
	body.push(`ATTENDEE;PARTSTAT=${PARTSTAT[response]}${address(attendee)}`, "END:VEVENT");
	return calendarText("REPLY", options, [...timeZones(options.series ? [event, options.series] : [event]), ...body]);
}
