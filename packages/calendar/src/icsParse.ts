// Reading .ics files. They come from strangers: the size and every list are bounded, all text handling is linear, nothing
// is run or fetched, and whatever can't be read becomes a note instead of an error.
import { daysInMonth, fromDayNumber } from "./dates";
import type { Alert, Attendee, IcsEvent, Mailbox } from "./ics";
import { dayOf, expand, formatRule, localRule, parseRule, ruleProblem, type Rule } from "./recurrence";
import { WINDOWS_ZONES } from "./windowsZones";
import { epochToZoned, isTimeZone, offsetAt, wallMinutes, wallText, zonedToEpoch } from "./zones";

export const MAX_ICS_BYTES = 1024 * 1024;
export const MAX_ICS_EVENTS = 2000;
const MAX_TITLE = 500;
const MAX_LOCATION = 1000;
const MAX_NOTES = 20_000;
const MAX_ATTENDEES = 200;
const MAX_ALERTS = 10;
const MAX_EXDATES = 2000;
const MAX_REPORTED = 50;
/** No zone's name is longer. */
const MAX_TZID = 200;

export interface ParseIcsOptions {
	/** Events beyond this are left out, with a note. At most and by default 2000. */
	maxEvents?: number;
	/** The zone for times without one ("floating"), unless the file names one. Default UTC. */
	timeZone?: string;
}

export interface ParsedIcs {
	/** "PUBLISH" for a file that names none. */
	method: string;
	events: IcsEvent[];
	/** What could not be read, as short English texts. */
	notes: string[];
}

interface Prop {
	name: string;
	params: Map<string, string>;
	value: string;
}
interface Component {
	name: string;
	props: Prop[];
	children: Component[];
}

const prop = (c: Component, name: string) => c.props.find((p) => p.name === name);
const props = (c: Component, name: string) => c.props.filter((p) => p.name === name);
const valueOf = (c: Component, name: string) => prop(c, name)?.value.trim() ?? "";

// ---------- Lines ----------

function tooBig(text: string): boolean {
	if (text.length > MAX_ICS_BYTES) return true;
	let bytes = 0;
	// Half of a surrogate pair counts 2, so the pair is its 4 bytes.
	for (let i = 0; i < text.length; i++) {
		const c = text.charCodeAt(i);
		bytes += c < 0x80 ? 1 : c < 0x800 || (c >= 0xd800 && c < 0xe000) ? 2 : 3;
	}
	return bytes > MAX_ICS_BYTES;
}

/** The content lines, unfolded. Blank lines (some mail gateways add them) are dropped. */
function unfold(text: string): string[] {
	const out: string[] = [];
	for (const line of text.replace(/^\uFEFF/, "").replace(/\r\n?/g, "\n").split("\n")) {
		if (line === "") continue;
		if ((line[0] === " " || line[0] === "\t") && out.length) out[out.length - 1] += line.slice(1);
		else out.push(line);
	}
	return out;
}

/** `NAME;PARAM="a:b",c;X=y:value`, read character by character; null for a line that isn't one. */
function parseLine(line: string): Prop | null {
	let i = 0;
	const until = (stops: string) => {
		const from = i;
		while (i < line.length && !stops.includes(line[i])) i++;
		return line.slice(from, i);
	};
	// "item1.DTSTART" (a group) is legal in vCards and turns up here too.
	const name = until(";:").trim().toUpperCase().replace(/^.*\./, "");
	const params = new Map<string, string>();
	while (line[i] === ";") {
		i++;
		const key = until("=;:").trim().toUpperCase();
		let value = "";
		if (line[i] === "=") {
			i++;
			while (i < line.length && line[i] !== ";" && line[i] !== ":") {
				if (line[i] === '"') {
					i++;
					value += until('"');
					i++;
				} else value += until('";:');
			}
		}
		// RFC 6868: ^n, ^^ and ^' are a line break, a caret and a quote.
		if (key) params.set(key, value.replace(/\^([n^'])/g, (_, c: string) => (c === "n" ? "\n" : c === "'" ? '"' : c)));
	}
	return name && line[i] === ":" ? { name, params, value: line.slice(i + 1) } : null;
}

const KEPT = new Set(["VCALENDAR", "VEVENT", "VTIMEZONE", "STANDARD", "DAYLIGHT", "VALARM"]);

/** The VCALENDARs of a file, with only the components that matter here. `truncated`: it ends inside one. */
function readTree(text: string): { calendars: Component[]; other: Map<string, number>; truncated: boolean } {
	const calendars: Component[] = [];
	const other = new Map<string, number>();
	const stack: Component[] = [];
	/** Inside a component that is not kept: its name. */
	let skipping: string | null = null;
	for (const line of unfold(text)) {
		const p = parseLine(line);
		if (!p) continue;
		const name = p.value.trim().toUpperCase();
		// An event is never inside anything else than its calendar: what is still being skipped has lost its END.
		if (p.name === "BEGIN" && (name === "VEVENT" || name === "VCALENDAR")) skipping = null;
		if (p.name === "END") {
			if (skipping) {
				if (name === skipping) skipping = null;
				continue;
			}
			// An END closes everything left open inside it; one that closes nothing is ignored.
			const at = stack.findLastIndex((c) => c.name === name);
			if (at >= 0) stack.length = at;
			continue;
		}
		if (skipping) continue;
		if (p.name !== "BEGIN") {
			stack.at(-1)?.props.push(p);
			continue;
		}
		if (!KEPT.has(name)) {
			if (stack.length === 1) other.set(name, (other.get(name) ?? 0) + 1);
			if (stack.length) skipping = name;
			continue;
		}
		const component: Component = { name, props: [], children: [] };
		if (name === "VCALENDAR") {
			stack.length = 0;
			calendars.push(component);
		} else {
			// Events and zones are right in the calendar: one that begins inside another means its END is missing.
			if (name === "VEVENT" || name === "VTIMEZONE") stack.length = Math.min(stack.length, 1);
			const parent = stack.at(-1);
			if (!parent) continue;
			// Calendar, event, alarm: nothing real is deeper.
			if (stack.length > 2) {
				skipping = name;
				continue;
			}
			parent.children.push(component);
		}
		stack.push(component);
	}
	return { calendars, other, truncated: stack.length > 0 };
}

// ---------- Values ----------

const unescape = (s: string) => s.replace(/\\([\\;,nN"])/g, (_, c: string) => (c === "n" || c === "N" ? "\n" : c));

/** Text without control characters, at most `max` long, never cut inside a character. */
function clean(s: string, max: number, onCut?: () => void): string {
	const text = s.replace(/[\u0000-\u0008\u000b-\u001f\u007f]/g, "").trim();
	if (text.length <= max) return text;
	onCut?.();
	const cut = text.slice(0, max);
	return /[\ud800-\udbff]$/.test(cut) ? cut.slice(0, -1) : cut;
}

/** A date or a wall-clock time in a zone. */
interface When {
	date: boolean;
	local: string;
	timeZone: string;
}

/** `20261224` or `20261224T183000Z`, in local form; `utc` says it had the Z. */
function parseTime(value: string): { date: boolean; local: string; utc: boolean } | null {
	const m = /^(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2})(?:\d{2})?(Z?))?$/i.exec(value.trim());
	if (!m) return null;
	const [y, mo, d, h, mi] = [m[1], m[2], m[3], m[4] ?? "0", m[5] ?? "0"].map(Number);
	if (y < 1600 || mo < 1 || mo > 12 || d < 1 || d > daysInMonth("gregorian", y, mo) || h > 23 || mi > 59) return null;
	const date = `${m[1]}-${m[2]}-${m[3]}`;
	return m[4] === undefined ? { date: true, local: date, utc: false } : { date: false, local: `${date}T${m[4]}:${m[5]}`, utc: !!m[6] };
}

/** Minutes of an RFC 5545 duration (`-PT15M`, `P1DT2H`), or null. */
function parseDuration(value: string): number | null {
	const m = /^([+-])?P(?:(\d{1,5})W)?(?:(\d{1,5})D)?(?:T(?:(\d{1,6})H)?(?:(\d{1,7})M)?(?:(\d{1,9})S)?)?$/i.exec(value.trim());
	if (!m) return null;
	const [w, d, h, mi, s] = m.slice(2).map((v) => Number(v ?? 0));
	const minutes = w * 10080 + d * 1440 + h * 60 + mi + Math.floor(s / 60);
	return m[1] === "-" ? -minutes : minutes;
}

const isoDate = (day: number) => wallText(day * 1440).slice(0, 10);

// ---------- Time zones ----------

/** Zones tried first for a VTIMEZONE without a known name, so that the offsets of Berlin give Berlin. */
const LIKELY_ZONES = ["Europe/Berlin", "Europe/London", "America/New_York", "America/Chicago", "America/Denver", "America/Los_Angeles", "Asia/Tehran"];
/** The middle of the months in which nobody changes the clock. */
const SEASONS = ["01-15", "02-15", "05-15", "06-15", "07-15", "08-15", "12-15"];
/** Matching costs time: a file with more unknown zones than this gets only their offsets. */
const MAX_MATCHED = 20;

/** The usual spelling of a zone written all in lower or upper case. */
const spelled = (name: string) =>
	name === name.toLowerCase() || (name.includes("/") && name === name.toUpperCase())
		? new Intl.DateTimeFormat("en-US", { timeZone: name }).resolvedOptions().timeZone
		: name;

/** What a zone's name says by itself: IANA, Windows, or a path that ends in an IANA name. */
function namedZone(tzid: string): string | null {
	const name = tzid.trim().slice(0, 200);
	if (isTimeZone(name)) return spelled(name);
	const windows = WINDOWS_ZONES.get(name.toLowerCase());
	if (windows) return windows;
	if (/^tzone:\/\/microsoft\/utc$/i.test(name)) return "UTC";
	// "/freeassociation.sourceforge.net/Tzfile/Europe/Berlin", "/mozilla.org/20050126_1/America/Argentina/Buenos_Aires"
	const path = name.split("/");
	for (const n of [3, 2, 1]) {
		const end = path.slice(-n).join("/");
		if (path.length > n && isTimeZone(end)) return spelled(end);
	}
	return null;
}

function offsetMinutes(value: string): number | null {
	const m = /^([+-])(\d{2})(\d{2})(?:\d{2})?$/.exec(value.trim());
	return m ? (m[1] === "-" ? -1 : 1) * (Number(m[2]) * 60 + Number(m[3])) : null;
}

/** From this wall-clock minute on, this offset (minutes) holds. */
interface Onset {
	wall: number;
	offset: number;
}

/** The last of the sorted onsets at or before `wall`. */
function lastOnset(onsets: Onset[], wall: number): Onset | null {
	let lo = 0;
	let hi = onsets.length;
	while (lo < hi) {
		const mid = (lo + hi) >> 1;
		if (onsets[mid].wall <= wall) lo = mid + 1;
		else hi = mid;
	}
	return onsets[lo - 1] ?? null;
}

/** The offsets a VTIMEZONE describes. */
class OffsetTable {
	private readonly fixed: Onset[] = [];
	private readonly rules: { rule: Rule; start: string; time: number; offset: number }[] = [];
	private readonly years = new Map<number, Onset[]>();

	constructor(zone: Component) {
		for (const c of zone.children.slice(0, 100)) {
			const start = parseTime(valueOf(c, "DTSTART"));
			const offset = offsetMinutes(valueOf(c, "TZOFFSETTO"));
			if (!start || offset === null) continue;
			this.fixed.push({ wall: wallMinutes(start.local), offset });
			for (const p of props(c, "RDATE").slice(0, 100)) {
				for (const v of p.value.split(",", 100)) {
					const at = parseTime(v);
					if (at) this.fixed.push({ wall: wallMinutes(at.local), offset });
				}
			}
			const rule = parseRule(valueOf(c, "RRULE"));
			// Nobody changes the clock on another rhythm. COUNT would make a far year slow to reach, and isn't used here.
			if (rule?.freq === "YEARLY") this.rules.push({ rule: { ...rule, count: null }, start: start.local, time: wallMinutes(start.local) - dayOf(start.local) * 1440, offset });
		}
		this.fixed.sort((a, b) => a.wall - b.wall);
	}

	/** The offset at a wall-clock minute, null for a table without any. */
	at(wall: number): number | null {
		const year = fromDayNumber("gregorian", Math.floor(wall / 1440)).y;
		let repeated = this.years.get(year);
		if (!repeated) {
			repeated = [];
			for (const { rule, start, time, offset } of this.rules) {
				// A rule that ended long ago still decides what holds after it.
				const from = Math.min(dayOf(`${year - 1}-01-01`), rule.until ? dayOf(rule.until) - 800 : Infinity);
				for (const day of expand(rule, start, from, dayOf(`${year}-12-31`) + 1, 12)) repeated.push({ wall: day * 1440 + time, offset });
			}
			repeated.sort((a, b) => a.wall - b.wall);
			this.years.set(year, repeated);
		}
		const [a, b] = [lastOnset(this.fixed, wall), lastOnset(repeated, wall)];
		return (a && b ? (a.wall > b.wall ? a : b) : (a ?? b ?? this.fixed[0]))?.offset ?? null;
	}
}

/** A TZID as it is looked up, cut before anything else reads it: it is repeated for every time of a list. */
const tzidOf = (text: string) => text.slice(0, MAX_TZID).trim();

/** The zones of one VCALENDAR. */
class FileZones {
	private readonly tables = new Map<string, { offsets: OffsetTable; location: string }>();
	private readonly found = new Map<string, string | null>();
	/** The TZIDs whose zone was guessed from their offsets. */
	private readonly guessed = new Set<string>();

	constructor(
		calendar: Component,
		/** For floating times and zones nobody knows. */
		readonly fallback: string,
		private readonly budget: { matches: number },
		private readonly note: (text: string) => void,
	) {
		for (const c of calendar.children) if (c.name === "VTIMEZONE") this.tables.set(tzidOf(valueOf(c, "TZID")), { offsets: new OffsetTable(c), location: valueOf(c, "X-LIC-LOCATION") });
	}

	/** A date-time value with its TZID as a wall-clock time in an IANA zone. */
	when(value: string, params: Map<string, string>): When | null {
		const t = parseTime(value);
		if (!t) return null;
		if (t.date) return { date: true, local: t.local, timeZone: this.fallback };
		if (t.utc) return { date: false, local: t.local, timeZone: "UTC" };
		const tzid = tzidOf(params.get("TZID") ?? "");
		if (!tzid) return { date: false, local: t.local, timeZone: this.fallback };
		const zone = this.zone(tzid, Number(t.local.slice(0, 4)));
		// A guess counts only where the file's own table says the same.
		const agrees = zone && (!this.guessed.has(tzid) || offsetAt(zonedToEpoch(t.local, zone), zone) === this.tables.get(tzid)!.offsets.at(wallMinutes(t.local))! * 60_000);
		if (zone && agrees) return { date: false, local: t.local, timeZone: zone };
		return this.byOffset(tzid, t.local);
	}

	/** The IANA zone a TZID stands for; null when only its offsets are known. */
	private zone(tzid: string, year: number): string | null {
		const known = this.found.get(tzid);
		if (known !== undefined) return known;
		const table = this.tables.get(tzid);
		let zone = namedZone(tzid) ?? (table ? namedZone(table.location) : null);
		if (!zone && table) {
			zone = this.match(table.offsets, year);
			if (zone) this.guessed.add(tzid);
		}
		this.found.set(tzid, zone);
		return zone;
	}

	/** The zone with the same offsets as a VTIMEZONE on every day of the year, or else one with the same summer and winter time. */
	private match(table: OffsetTable, year: number): string | null {
		if (this.budget.matches-- <= 0) return null;
		const y = Math.min(Math.max(year, 1990), 2037);
		const newYear = dayOf(`${y}-01-01`);
		const daily = Array.from({ length: 365 }, (_, i) => `${isoDate(newYear + i)}T12:00`);
		const seasons = SEASONS.map((d) => `${y}-${d}T12:00`);
		for (const days of [daily, seasons]) {
			const want = days.map((local) => ({ local, offset: table.at(wallMinutes(local)) }));
			for (const zone of [this.fallback, ...LIKELY_ZONES, ...WINDOWS_ZONES.values()])
				if (want.every((w) => w.offset !== null && offsetAt(zonedToEpoch(w.local, zone), zone) === w.offset * 60_000)) return zone;
		}
		return null;
	}

	private byOffset(tzid: string, local: string): When {
		let offset = this.tables.get(tzid)?.offsets.at(wallMinutes(local)) ?? null;
		// "GMT+0100", "UTC-5"
		const m = /^(?:UTC|GMT)?\s?([+-])(\d{1,2}):?(\d{2})?$/i.exec(tzid);
		if (offset === null && m) offset = offsetMinutes(`${m[1]}${m[2].padStart(2, "0")}${m[3] ?? "00"}`);
		if (offset === null) {
			this.note(`The time zone "${clean(tzid, 60)}" is unknown; its times are read as ${this.fallback}`);
			return { date: false, local, timeZone: this.fallback };
		}
		// Etc's signs are the other way round. Without a whole hour there is no such zone: the time moves to UTC.
		if (offset % 60 === 0 && offset >= -720 && offset <= 840) return { date: false, local, timeZone: offset === 0 ? "UTC" : `Etc/GMT${offset > 0 ? "-" : "+"}${Math.abs(offset / 60)}` };
		return { date: false, local: wallText(wallMinutes(local) - offset), timeZone: "UTC" };
	}
}

/** The same moment on the wall clock of another zone. */
const inZone = (w: When, timeZone: string) => (w.timeZone === timeZone ? w.local : epochToZoned(zonedToEpoch(w.local, w.timeZone), timeZone));

/** A start of an occurrence (EXDATE, RECURRENCE-ID) in the form and zone its series uses. */
function asStartOf(w: When, series: { allDay: boolean; start: string; timeZone: string }): string {
	if (series.allDay) return w.local.slice(0, 10);
	return w.date ? w.local + series.start.slice(10) : inZone(w, series.timeZone);
}

// ---------- Events ----------

/** An address of ATTENDEE or ORGANIZER; null when there is none. */
function mailbox(p: Prop): Mailbox | null {
	// The last mailto: also survives an unquoted CN with a colon in it.
	const at = p.value.toLowerCase().lastIndexOf("mailto:");
	let email = at >= 0 ? p.value.slice(at + 7) : (p.params.get("EMAIL") ?? p.value);
	if (email.includes("%")) {
		try {
			email = decodeURIComponent(email);
		} catch {
			// Not encoded after all.
		}
	}
	email = clean(email, 320).replace(/[\s<>"]/g, "");
	if (!/^[^@]+@[^@]+$/.test(email)) return null;
	const name = clean(unescape(p.params.get("CN") ?? ""), 200).replace(/\s+/g, " ");
	return { name: name.toLowerCase() === email.toLowerCase() ? "" : name, email };
}

const PARTSTAT: Record<string, Attendee["status"]> = { ACCEPTED: "accepted", TENTATIVE: "tentative", DECLINED: "declined" };

/** VALARMs as alerts; null when the event has none, so its calendar's apply. */
function readAlerts(event: Component, note: (text: string) => void): Alert[] | null {
	let any = false;
	const befores = new Set<number>();
	for (const alarm of event.children) {
		const action = valueOf(alarm, "ACTION").toUpperCase();
		// Apple writes a placeholder with ACTION:NONE that means "the default".
		if (alarm.name !== "VALARM" || action === "NONE") continue;
		if (action !== "DISPLAY" && action !== "AUDIO") {
			note(`has a reminder of the kind ${clean(action, 20) || "(none)"} that is left out`);
			continue;
		}
		const trigger = prop(alarm, "TRIGGER");
		const minutes = trigger && trigger.params.get("RELATED")?.toUpperCase() !== "END" ? parseDuration(trigger.value) : null;
		if (minutes === null || minutes > 1440 || minutes < -40_320) {
			note("has a reminder that is not counted from the start, or too far from it; it is left out");
			continue;
		}
		any = true;
		befores.add(minutes === 0 ? 0 : -minutes);
	}
	if (!any) return null;
	if (befores.size > MAX_ALERTS) note(`has more than ${MAX_ALERTS} reminders; the rest is left out`);
	return [...befores].slice(0, MAX_ALERTS).map((before) => ({ before, style: "notification", snoozeMin: 10, nagEveryMin: 10, nagMax: 6 }));
}

/** A stable id for an event without a UID, so that reading the file again finds the same one (FNV-1a, twice). */
function madeUpUid(text: string): string {
	const hash = (seed: number) => {
		let h = seed;
		for (let i = 0; i < text.length; i++) h = Math.imul(h ^ text.charCodeAt(i), 0x01000193) >>> 0;
		return h.toString(16).padStart(8, "0");
	};
	return `${hash(0x811c9dc5)}${hash(0x9747b28c)}@ics.coco`;
}

interface Read {
	event: IcsEvent;
	/** RECURRENCE-ID as it was written: its form depends on the series. */
	replaces: When | null;
}

function readEvent(c: Component, zones: FileZones, method: string, report: (text: string) => void): Read | null {
	const title = clean(unescape(valueOf(c, "SUMMARY")), Infinity).replace(/\s+/g, " ");
	// Once: an event can have as many notes as it has lines.
	const shortTitle = clean(title, 60) || "(no title)";
	const note = (text: string) => report(`"${shortTitle}" ${text}`);
	const long = (what: string) => () => note(`has a very long ${what}; the end is left out`);

	const startProp = prop(c, "DTSTART");
	const begin = startProp && zones.when(startProp.value, startProp.params);
	if (!begin) {
		note("has no start that can be read; it is left out");
		return null;
	}
	const endProp = prop(c, "DTEND");
	const finish = endProp ? zones.when(endProp.value, endProp.params) : null;
	const duration = parseDuration(valueOf(c, "DURATION"));

	// Outlook marks some all-day events only by this and midnights.
	const outlookAllDay =
		valueOf(c, "X-MICROSOFT-CDO-ALLDAYEVENT").toUpperCase() === "TRUE" && begin.local.endsWith("T00:00") && !!finish && finish.timeZone === begin.timeZone && finish.local.endsWith("T00:00");
	const allDay = begin.date || outlookAllDay;
	const timeZone = begin.timeZone;
	const start = allDay ? begin.local.slice(0, 10) : begin.local;
	let end: string;
	if (allDay) {
		const first = dayOf(start);
		const last = finish ? dayOf(finish.local) : first + Math.ceil((duration ?? 1440) / 1440);
		end = isoDate(Math.max(last, first + 1));
	} else {
		end = finish ? (finish.date ? `${finish.local}T00:00` : inZone(finish, timeZone)) : wallText(wallMinutes(start) + Math.max(duration ?? 0, 0));
		if (end < start) end = start;
	}
	const series = { allDay, start, timeZone };

	const recurrenceId = prop(c, "RECURRENCE-ID");
	const replaces = recurrenceId ? zones.when(recurrenceId.value, recurrenceId.params) : null;
	if (recurrenceId && !replaces) {
		note("changes one time of a series, but which one can't be read; it is left out");
		return null;
	}
	if (recurrenceId?.params.get("RANGE")) note("changes a series from some time on, which is not supported; only that one time is changed");

	let rrule: string | null = null;
	const rules = replaces ? [] : props(c, "RRULE");
	if (rules.length) {
		const rule = parseRule(rules[0].value);
		if (rule) rrule = formatRule(localRule(rule, allDay ? null : timeZone));
		else note(`repeats in a way that is not supported (${ruleProblem(rules[0].value)}); only the first time is read`);
		if (rules.length > 1) note("has more than one rule for repeating; only the first is read");
	}
	if (prop(c, "RDATE")) note("has extra dates (RDATE), which are not supported; they are left out");
	if (prop(c, "EXRULE")) note("has a rule for exceptions (EXRULE), which is not supported");

	const exdates = new Set<string>();
	if (rrule) {
		for (const p of props(c, "EXDATE")) {
			for (const v of p.value.split(",", MAX_EXDATES)) {
				const w = zones.when(v, p.params);
				if (w && exdates.size < MAX_EXDATES) exdates.add(asStartOf(w, series));
			}
		}
	}

	const attendees: Attendee[] = [];
	const seen = new Set<string>();
	for (const p of props(c, "ATTENDEE")) {
		const who = mailbox(p);
		if (!who || seen.has(who.email.toLowerCase())) continue;
		seen.add(who.email.toLowerCase());
		if (attendees.length < MAX_ATTENDEES) attendees.push({ ...who, status: PARTSTAT[p.params.get("PARTSTAT")?.toUpperCase() ?? ""] ?? "needs-action", self: false });
	}
	if (seen.size > MAX_ATTENDEES) note(`has more than ${MAX_ATTENDEES} attendees; the rest is left out`);

	const organizer = prop(c, "ORGANIZER");
	const status = valueOf(c, "STATUS").toUpperCase();
	const url = [valueOf(c, "URL"), valueOf(c, "X-GOOGLE-CONFERENCE"), valueOf(c, "X-MICROSOFT-SKYPETEAMSMEETINGURL")].find((u) => /^https?:\/\/\S+$/i.test(u) && u.length <= 2000);
	return {
		replaces,
		event: {
			uid: clean(unescape(valueOf(c, "UID")), 1000) || madeUpUid(`${start}\n${end}\n${title}\n${valueOf(c, "LOCATION")}`),
			title: clean(title, MAX_TITLE, long("title")),
			location: clean(unescape(valueOf(c, "LOCATION")), MAX_LOCATION, long("location")),
			notes: clean(unescape(valueOf(c, "DESCRIPTION")), MAX_NOTES, long("description")),
			url: url ?? "",
			allDay,
			start,
			end,
			timeZone,
			color: null,
			rrule,
			exdates: [...exdates].sort(),
			seriesId: null,
			originalStart: null,
			alerts: readAlerts(c, note),
			status: method === "CANCEL" || status === "CANCELLED" ? "cancelled" : status === "TENTATIVE" ? "tentative" : "confirmed",
			busy: valueOf(c, "TRANSP").toUpperCase() !== "TRANSPARENT" && valueOf(c, "X-MICROSOFT-CDO-BUSYSTATUS").toUpperCase() !== "FREE",
			organizer: organizer ? mailbox(organizer) : null,
			attendees,
			response: null,
			sequence: /^\d{1,9}$/.test(valueOf(c, "SEQUENCE")) ? Number(valueOf(c, "SEQUENCE")) : 0,
		},
	};
}

const OTHER_NAMES: Record<string, string> = { VTODO: "task", VJOURNAL: "journal note", VFREEBUSY: "free/busy list" };

/** Reads an .ics text. Never throws: a file that is too big or no calendar gives no events and a note that says so. */
export function parseIcs(text: string, options: ParseIcsOptions = {}): ParsedIcs {
	const notes = new Set<string>();
	const note = (s: string) => {
		if (notes.size < MAX_REPORTED) notes.add(s);
	};
	const result = (method: string, events: IcsEvent[]): ParsedIcs => ({ method, events, notes: [...notes] });
	if (tooBig(text)) {
		note("The file is larger than 1 MB");
		return result("PUBLISH", []);
	}
	const { calendars, other, truncated } = readTree(text);
	if (!calendars.length) {
		note("This is not a calendar file");
		return result("PUBLISH", []);
	}
	const named = calendars.map((c) => valueOf(c, "METHOD").toUpperCase()).find((m) => /^[A-Z-]{1,20}$/.test(m));
	const max = Math.min(options.maxEvents ?? MAX_ICS_EVENTS, MAX_ICS_EVENTS);
	const budget = { matches: MAX_MATCHED };
	const read: Read[] = [];
	let total = 0;
	for (const calendar of calendars) {
		const method = valueOf(calendar, "METHOD").toUpperCase();
		const own = namedZone(valueOf(calendar, "X-WR-TIMEZONE"));
		const zones = new FileZones(calendar, own ?? options.timeZone ?? "UTC", budget, note);
		for (const c of calendar.children) {
			if (c.name !== "VEVENT" || ++total > max) continue;
			const one = readEvent(c, zones, method, note);
			if (!one) continue;
			const { event, replaces } = one;
			// Google writes single events in UTC and the calendar's zone next to them.
			if (own && event.timeZone === "UTC" && !event.allDay && !event.rrule && !replaces) {
				event.start = inZone({ date: false, local: event.start, timeZone: "UTC" }, own);
				event.end = inZone({ date: false, local: event.end, timeZone: "UTC" }, own);
				event.timeZone = own;
			}
			read.push(one);
		}
	}

	const series = new Map<string, IcsEvent>();
	for (const { event, replaces } of read) if (!replaces) series.set(event.uid, event);
	// The newest version of each event, where the first one stood.
	const events = new Map<string, IcsEvent>();
	let older = 0;
	for (const { event, replaces } of read) {
		if (replaces) event.originalStart = asStartOf(replaces, series.get(event.uid) ?? event);
		const key = `${event.originalStart ?? ""} ${event.uid}`;
		const known = events.get(key);
		if (known) older++;
		if (!known || event.sequence >= known.sequence) events.set(key, event);
	}
	// Some programs exclude the time that another event of the file replaces.
	const replaced = new Map<string, Set<string>>();
	for (const e of events.values()) if (e.originalStart !== null) replaced.set(e.uid, (replaced.get(e.uid) ?? new Set()).add(e.originalStart));
	for (const e of events.values()) if (e.exdates.length && replaced.has(e.uid)) e.exdates = e.exdates.filter((x) => !replaced.get(e.uid)!.has(x));

	if (total > max) note(`The file has ${total} events; only the first ${max} are read`);
	if (older) note(`${older} older ${older === 1 ? "version" : "versions"} of events in the file left out`);
	for (const [name, count] of other) if (OTHER_NAMES[name]) note(`${count} ${OTHER_NAMES[name]}${count === 1 ? "" : "s"} left out: only events are read`);
	if (truncated) note("The file ends in the middle; something may be missing");
	return result(named ?? "PUBLISH", [...events.values()]);
}
