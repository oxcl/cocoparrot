// The database: rows as the API has them, and one way of writing them. Lists of rows go into one statement as JSON, so
// that a page of a provider's events or a whole sync stays within D1's limits on statements.
import { eventTimes } from "@coco/calendar";
import type { AppEnv } from "./lib";
import { notification, type Calendar, type Event, type EventAlerts, type EventMark, type Tombstone } from "./model";

// ---------- Rows ----------

export interface CalendarRow {
	id: string;
	name: string;
	color: string;
	kind: Calendar["kind"];
	visible: number;
	account_id: number | null;
	account_email: string | null;
	provider: string | null;
	error: string | null;
	is_default: number;
	alerts: string;
	all_day_alerts: string;
	position: number;
	updated_at: number;
	deleted: number;
}
const CALENDAR_COLUMNS = ["id", "name", "color", "kind", "visible", "account_id", "account_email", "provider", "error", "is_default", "alerts", "all_day_alerts", "position", "updated_at", "deleted"] as const satisfies (keyof CalendarRow)[];

export interface EventRow {
	id: string;
	calendar_id: string;
	kind: Event["kind"];
	uid: string;
	title: string;
	location: string;
	notes: string;
	url: string;
	all_day: number;
	starts: string;
	ends: string;
	time_zone: string;
	color: string | null;
	rrule: string | null;
	exdates: string;
	series_id: string | null;
	original_start: string | null;
	alerts: string | null;
	status: Event["status"];
	busy: number;
	organizer: string | null;
	attendees: string;
	response: Event["response"];
	sequence: number;
	link: string | null;
	person: string | null;
	done_at: number | null;
	start_at: number;
	end_at: number;
	remote_id: string | null;
	remote_series_id: string | null;
	inherits: number;
	run: number;
	created_at: number;
	updated_at: number;
	deleted: number;
}
/** What an event is, without its id, its times of change and how far reading has got. */
const EVENT_CONTENT = [
	"calendar_id", "kind", "uid", "title", "location", "notes", "url", "all_day", "starts", "ends", "time_zone", "color", "rrule", "exdates", "series_id", "original_start",
	"alerts", "status", "busy", "organizer", "attendees", "response", "sequence", "link", "person", "done_at", "start_at", "end_at", "remote_id", "remote_series_id", "inherits", "deleted",
] as const satisfies (keyof EventRow)[]; // prettier-ignore
const EVENT_COLUMNS = ["id", ...EVENT_CONTENT, "run", "created_at", "updated_at"] as const satisfies (keyof EventRow)[];

export const toCalendar = (r: CalendarRow): Calendar => ({
	id: r.id,
	name: r.name,
	color: r.color,
	kind: r.kind,
	visible: !!r.visible,
	...(r.kind === "external" ? { accountId: r.account_id!, accountEmail: r.account_email!, provider: r.provider as Calendar["provider"], error: r.error } : {}),
	isDefault: !!r.is_default,
	alerts: JSON.parse(r.alerts),
	allDayAlerts: JSON.parse(r.all_day_alerts),
	position: r.position,
	updatedAt: r.updated_at,
});

/** A calendar's row; `over` is for what only the server sets. */
export const calendarRow = (c: Calendar, over: Partial<CalendarRow> = {}): CalendarRow => ({
	id: c.id,
	name: c.name,
	color: c.color,
	kind: c.kind,
	visible: c.visible ? 1 : 0,
	account_id: c.accountId ?? null,
	account_email: c.accountEmail ?? null,
	provider: c.provider ?? null,
	error: c.error ?? null,
	is_default: c.isDefault ? 1 : 0,
	alerts: JSON.stringify(c.alerts),
	all_day_alerts: JSON.stringify(c.allDayAlerts),
	position: c.position,
	updated_at: c.updatedAt,
	deleted: 0,
	...over,
});

export const calendarTombstone = (t: Tombstone, kind: Calendar["kind"] = "own"): CalendarRow =>
	calendarRow({ id: t.id, name: "", color: "", kind, visible: false, isDefault: false, alerts: [], allDayAlerts: [], position: 0, updatedAt: t.updatedAt }, { deleted: 1 });

export const toEvent = (r: EventRow): Event => ({
	id: r.id,
	calendarId: r.calendar_id,
	kind: r.kind,
	uid: r.uid,
	title: r.title,
	location: r.location,
	notes: r.notes,
	url: r.url,
	allDay: !!r.all_day,
	start: r.starts,
	end: r.ends,
	timeZone: r.time_zone,
	color: r.color,
	rrule: r.rrule,
	exdates: JSON.parse(r.exdates),
	seriesId: r.series_id,
	originalStart: r.original_start,
	alerts: r.alerts === null ? null : JSON.parse(r.alerts),
	status: r.status,
	busy: !!r.busy,
	organizer: r.organizer === null ? null : JSON.parse(r.organizer),
	attendees: JSON.parse(r.attendees),
	response: r.response,
	sequence: r.sequence,
	link: r.link,
	person: r.person === null ? null : JSON.parse(r.person),
	doneAt: r.done_at,
	createdAt: r.created_at,
	updatedAt: r.updated_at,
});

export function eventRow(e: Event, over: Partial<EventRow> = {}): EventRow {
	const { startAt, endAt } = eventTimes(e, "UTC");
	return {
		id: e.id,
		calendar_id: e.calendarId,
		kind: e.kind,
		uid: e.uid,
		title: e.title,
		location: e.location,
		notes: e.notes,
		url: e.url,
		all_day: e.allDay ? 1 : 0,
		starts: e.start,
		ends: e.end,
		time_zone: e.timeZone,
		color: e.color,
		rrule: e.rrule,
		exdates: JSON.stringify(e.exdates),
		series_id: e.seriesId,
		original_start: e.originalStart,
		alerts: e.alerts && JSON.stringify(e.alerts),
		status: e.status,
		busy: e.busy ? 1 : 0,
		organizer: e.organizer && JSON.stringify(e.organizer),
		attendees: JSON.stringify(e.attendees),
		response: e.response,
		sequence: e.sequence,
		link: e.link,
		person: e.person && JSON.stringify(e.person),
		done_at: e.doneAt,
		start_at: startAt,
		end_at: endAt,
		remote_id: null,
		remote_series_id: null,
		inherits: 0,
		run: 0,
		created_at: e.createdAt,
		updated_at: e.updatedAt,
		deleted: 0,
		...over,
	};
}

/** What an external event's row has besides the event: kept when the event is written again. */
export const remotePart = ({ remote_id, remote_series_id, inherits, run }: EventRow) => ({ remote_id, remote_series_id, inherits, run });

/** Nothing of what the event was stays in its tombstone. */
const eventTombstone = (t: Tombstone, calendarId: string): EventRow => ({
	id: t.id, calendar_id: calendarId, kind: "event", uid: "", title: "", location: "", notes: "", url: "", all_day: 0, starts: "", ends: "", time_zone: "", color: null, rrule: null, exdates: "[]",
	series_id: null, original_start: null, alerts: null, status: "cancelled", busy: 0, organizer: null, attendees: "[]", response: null, sequence: 0, link: null, person: null, done_at: null,
	start_at: 0, end_at: 0, remote_id: null, remote_series_id: null, inherits: 0, run: 0, created_at: t.updatedAt, updated_at: t.updatedAt, deleted: 1,
}); // prettier-ignore
/** The same as SET: an external event's `remote_id` stays, its series can still find it. */
const CLEARED = `deleted = 1, kind = 'event', title = '', location = '', notes = '', url = '', uid = '', starts = '', ends = '', time_zone = '', color = NULL, rrule = NULL, exdates = '[]', series_id = NULL, original_start = NULL,
	alerts = NULL, status = 'cancelled', busy = 0, organizer = NULL, attendees = '[]', response = NULL, sequence = 0, link = NULL, person = NULL, done_at = NULL, start_at = 0, end_at = 0, inherits = 0`;

// ---------- Writing ----------

/** The revision the rows of a change get: the counter itself moves at the end, and only when something was written. */
const NEXT = "(SELECT rev + 1 FROM calendar_settings WHERE user_id = ?1)";
/** D1 takes values up to 2 MB; a character is at most 3 bytes. */
const MAX_JSON = 600_000;

/** Rows as JSON lists that each fit into one value. */
function* jsonLists(rows: object[]): Generator<string> {
	let part: string[] = [];
	let size = 0;
	for (const row of rows) {
		const json = JSON.stringify(row);
		if (part.length && size + json.length > MAX_JSON) {
			yield `[${part.join(",")}]`;
			part = [];
			size = 0;
		}
		part.push(json);
		size += json.length + 1;
	}
	if (part.length) yield `[${part.join(",")}]`;
}

/** `INSERT … SELECT` of a JSON list (?2) whose objects have the columns as fields. */
const insertJson = (table: string, columns: readonly string[]) =>
	`INSERT INTO ${table} (user_id, ${columns.join(", ")}, rev) SELECT ?1, ${columns.map((c) => `value ->> '$.${c}'`).join(", ")}, ${NEXT} FROM json_each(?2) WHERE true`;
const setAll = (columns: readonly string[]) => columns.map((c) => `${c} = excluded.${c}`).join(", ");
const differs = (table: string, columns: readonly string[]) => `(${columns.map((c) => `excluded.${c}`).join(", ")}) IS NOT (${columns.map((c) => `${table}.${c}`).join(", ")})`;

/** What a client may change of a calendar, and of one that isn't ours. Which one is the default is set apart (`setDefault`). */
const OWN_COLUMNS = ["name", "color", "visible", "alerts", "all_day_alerts", "position", "deleted"];
const LOOK_COLUMNS = ["name", "color", "visible", "alerts", "all_day_alerts"];
/** What the server itself changes of one that isn't ours. */
const SERVER_COLUMNS = ["name", "color", "account_id", "account_email", "provider", "error", "visible", "alerts", "all_day_alerts", "position", "deleted"];

const newest = (table: string, columns: readonly string[]) =>
	`DO UPDATE SET ${setAll(columns)}, updated_at = excluded.updated_at, rev = excluded.rev WHERE excluded.updated_at >= ${table}.updated_at AND ${differs(table, [...columns, "updated_at"])}`;

const PUT_EVENTS = `${insertJson("calendar_events", EVENT_COLUMNS)} ON CONFLICT (user_id, id) `;
const PUT_CALENDARS = `${insertJson("calendar_calendars", CALENDAR_COLUMNS)} ON CONFLICT (user_id, id) `;
const CHANGED = differs("calendar_events", EVENT_CONTENT);
const PUT_REMOTE_EVENTS = `${PUT_EVENTS} DO UPDATE SET ${setAll(EVENT_CONTENT)}, run = excluded.run,
	updated_at = CASE WHEN ${CHANGED} THEN excluded.updated_at ELSE calendar_events.updated_at END, rev = CASE WHEN ${CHANGED} THEN excluded.rev ELSE calendar_events.rev END
	WHERE calendar_events.run <> excluded.run OR ${CHANGED}`;

/**
 * Changes to one user's data, written in one transaction by `commit`. Every row that really changes gets the user's next
 * revision, inside that transaction, so the order of revisions is the order of commits.
 */
export class Changes {
	private readonly statements: D1PreparedStatement[] = [];
	constructor(
		private readonly env: AppEnv,
		private readonly userId: number,
	) {}

	/** Statements `commit` will run. */
	get size(): number {
		return this.statements.length + 1;
	}

	/** Any statement; ?1 is the user, `values` are ?2 and on. */
	add(sql: string, ...values: unknown[]): void {
		this.statements.push(this.env.DB.prepare(sql).bind(this.userId, ...values));
	}

	/** Own calendars, or the look of others (`look`), as a client changed them: the newest `updated_at` wins, a tie goes to the newcomer. */
	putCalendars(rows: CalendarRow[], look = false): void {
		for (const json of jsonLists(rows)) this.add(PUT_CALENDARS + newest("calendar_calendars", look ? LOOK_COLUMNS : OWN_COLUMNS), json);
	}

	/** Calendars that aren't ours, as the server found them. `updated_at` stays: it belongs to what the user changes. */
	putForeignCalendars(rows: CalendarRow[]): void {
		for (const json of jsonLists(rows)) this.add(`${PUT_CALENDARS} DO UPDATE SET ${setAll(SERVER_COLUMNS)}, rev = excluded.rev WHERE ${differs("calendar_calendars", SERVER_COLUMNS)}`, json);
	}

	/** Makes an own calendar the default one, if it is there. */
	setDefault(id: string): void {
		this.add(
			`UPDATE calendar_calendars SET is_default = (id = ?2), rev = ${NEXT} WHERE user_id = ?1 AND kind = 'own' AND is_default <> (id = ?2)
			 AND EXISTS (SELECT 1 FROM calendar_calendars WHERE user_id = ?1 AND id = ?2 AND kind = 'own' AND deleted = 0)`,
			id,
		);
	}

	/** Own events: the newest `updated_at` wins, a tie goes to the newcomer. */
	putEvents(rows: EventRow[]): void {
		for (const json of jsonLists(rows)) this.add(PUT_EVENTS + newest("calendar_events", EVENT_CONTENT), json);
	}

	/** Events of someone else's calendar as they are there now. A row in which nothing changed keeps its revision. */
	putRemoteEvents(rows: EventRow[]): void {
		for (const json of jsonLists(rows)) this.add(PUT_REMOTE_EVENTS, json);
	}

	deleteEvents(tombstones: (Tombstone & { calendarId?: string })[]): void {
		this.putEvents(tombstones.map((t) => eventTombstone(t, t.calendarId ?? "")));
	}

	/** Turns the live events that `where` finds into tombstones. ?2 is the time; `values` are ?3 and on. */
	clearEvents(at: number, where: string, ...values: unknown[]): void {
		this.add(`UPDATE calendar_events SET ${CLEARED}, updated_at = MAX(updated_at, ?2), rev = ${NEXT} WHERE user_id = ?1 AND deleted = 0 AND ${where}`, at, ...values);
	}

	putEventAlerts(rows: EventAlerts[]): void {
		const columns = ["alerts"];
		for (const json of jsonLists(rows.map((r) => ({ key: r.key, alerts: r.alerts && JSON.stringify(r.alerts), updated_at: r.updatedAt }))))
			this.add(`${insertJson("calendar_event_alerts", ["key", "alerts", "updated_at"])} ON CONFLICT (user_id, key) ${newest("calendar_event_alerts", columns)}`, json);
	}

	putEventMarks(rows: EventMark[]): void {
		for (const json of jsonLists(rows.map((r) => ({ key: r.key, icon: r.icon, label: r.label, updated_at: r.updatedAt }))))
			this.add(`${insertJson("calendar_event_marks", ["key", "icon", "label", "updated_at"])} ON CONFLICT (user_id, key) ${newest("calendar_event_marks", ["icon", "label"])}`, json);
	}

	/** An event made from another one looks the same in the month. */
	copyEventMark(from: string, to: string): void {
		this.add(`INSERT INTO calendar_event_marks (user_id, key, icon, label, updated_at, rev) SELECT user_id, ?3, icon, label, updated_at, ${NEXT} FROM calendar_event_marks WHERE user_id = ?1 AND key = ?2`, from, to);
	}

	/** What follows from other rows of the user's own calendars. Call it last, whenever calendars or events changed. */
	tidy(at: number): void {
		this.clearEvents(at, "calendar_id IN (SELECT id FROM calendar_calendars WHERE user_id = ?1 AND deleted = 1)");
		// Rows that replace one time of a series go with it…
		const replacing = "series_id IS NOT NULL AND original_start IS NOT NULL";
		this.clearEvents(at, `${replacing} AND EXISTS (SELECT 1 FROM calendar_events s WHERE s.user_id = ?1 AND s.id = calendar_events.series_id AND s.deleted = 1)`);
		// …there is one per time (two phones may each have made one without a connection)…
		this.clearEvents(
			at,
			`${replacing} AND EXISTS (SELECT 1 FROM calendar_events o WHERE o.user_id = ?1 AND o.deleted = 0 AND o.series_id = calendar_events.series_id AND o.original_start = calendar_events.original_start AND (o.updated_at, o.id) > (calendar_events.updated_at, calendar_events.id))`,
		);
		// …and they are in the calendar their series is in.
		const calendarOfSeries = "(SELECT s.calendar_id FROM calendar_events s WHERE s.user_id = ?1 AND s.id = calendar_events.series_id AND s.deleted = 0)";
		this.add(`UPDATE calendar_events SET calendar_id = ${calendarOfSeries}, rev = ${NEXT} WHERE user_id = ?1 AND deleted = 0 AND ${replacing} AND calendar_id <> ${calendarOfSeries}`);
	}

	/** Writes everything; true when a row changed. */
	async commit(): Promise<boolean> {
		if (!this.statements.length) return false;
		const newer = (table: string) => `EXISTS (SELECT 1 FROM ${table} t WHERE t.user_id = ?1 AND t.rev > calendar_settings.rev)`;
		this.add(`UPDATE calendar_settings SET rev = rev + 1 WHERE user_id = ?1 AND (${newer("calendar_events")} OR ${newer("calendar_calendars")} OR ${newer("calendar_event_alerts")} OR ${newer("calendar_event_marks")})`);
		const results = await this.env.DB.batch(this.statements);
		return results[results.length - 1].meta.changes > 0;
	}
}

/** Makes sure the user has settings (they also hold the revision counter) and a first calendar. */
export async function ensureUser(env: AppEnv, userId: number, at: number): Promise<void> {
	const first = calendarRow({
		id: crypto.randomUUID(),
		name: "Calendar",
		color: "#d93025",
		kind: "own",
		visible: true,
		isDefault: true,
		alerts: [notification(10)],
		allDayAlerts: [notification(-540)],
		position: 0,
		updatedAt: at,
	});
	const db = env.DB;
	await db.batch([
		db.prepare("INSERT INTO calendar_settings (user_id) VALUES (?) ON CONFLICT DO NOTHING").bind(userId),
		db
			.prepare(`${insertJson("calendar_calendars", CALENDAR_COLUMNS)} AND NOT EXISTS (SELECT 1 FROM calendar_calendars WHERE user_id = ?1 AND kind = 'own')`)
			.bind(userId, JSON.stringify([first])),
		db.prepare("UPDATE calendar_settings SET rev = rev + 1 WHERE user_id = ?1 AND EXISTS (SELECT 1 FROM calendar_calendars t WHERE t.user_id = ?1 AND t.rev > calendar_settings.rev)").bind(userId),
	]);
}

// ---------- Reading ----------

const EVENT_LIST = EVENT_COLUMNS.join(", ");
const CALENDAR_LIST = CALENDAR_COLUMNS.join(", ");

/** The user's calendars in their order; with `deleted`, their tombstones too. */
export async function calendarRows(env: AppEnv, userId: number, deleted = false): Promise<CalendarRow[]> {
	const { results } = await env.DB.prepare(`SELECT ${CALENDAR_LIST} FROM calendar_calendars WHERE user_id = ? ${deleted ? "" : "AND deleted = 0"} ORDER BY position, name COLLATE NOCASE, id`)
		.bind(userId)
		.all<CalendarRow>();
	return results;
}

/** Events that `where` finds (tombstones too, unless it says otherwise); ?1 is the user, `values` are ?2 and on. */
export async function eventRows(env: AppEnv, userId: number, where: string, ...values: unknown[]): Promise<EventRow[]> {
	const { results } = await env.DB.prepare(`SELECT ${EVENT_LIST} FROM calendar_events WHERE user_id = ?1 AND ${where}`)
		.bind(userId, ...values)
		.all<EventRow>();
	return results;
}

export const eventRowsById = (env: AppEnv, userId: number, ids: string[]): Promise<EventRow[]> =>
	ids.length ? eventRows(env, userId, "id IN (SELECT value FROM json_each(?2))", JSON.stringify([...new Set(ids)])) : Promise.resolve([]);

type AlertsRow = { key: string; alerts: string | null; updated_at: number };
const toEventAlerts = (r: AlertsRow): EventAlerts => ({ key: r.key, alerts: r.alerts === null ? null : JSON.parse(r.alerts), updatedAt: r.updated_at });

export async function eventAlertsByKey(env: AppEnv, userId: number, keys: string[]): Promise<EventAlerts[]> {
	if (!keys.length) return [];
	const { results } = await env.DB.prepare("SELECT key, alerts, updated_at FROM calendar_event_alerts WHERE user_id = ? AND key IN (SELECT value FROM json_each(?))").bind(userId, JSON.stringify(keys)).all<AlertsRow>();
	return results.map(toEventAlerts);
}

type MarkRow = { key: string; icon: EventMark["icon"]; label: string; updated_at: number };
const MARK_LIST = "key, icon, label, updated_at";
const toEventMark = (r: MarkRow): EventMark => ({ key: r.key, icon: r.icon, label: r.label, updatedAt: r.updated_at });

export async function eventMarksByKey(env: AppEnv, userId: number, keys: string[]): Promise<EventMark[]> {
	const { results } = await env.DB.prepare(`SELECT ${MARK_LIST} FROM calendar_event_marks WHERE user_id = ? AND key IN (SELECT value FROM json_each(?))`).bind(userId, JSON.stringify(keys)).all<MarkRow>();
	return results.map(toEventMark);
}

/** Rows an answer to /sync holds at most (plus the ones that share the revision of the last). */
export const PULL_LIMIT = 2000;

export interface Pulled {
	cursor: number;
	more: boolean;
	calendars: (Calendar | Tombstone)[];
	events: (Event | Tombstone)[];
	alerts: EventAlerts[];
	marks: EventMark[];
}

const orTombstone = <R extends { id: string; deleted: number; updated_at: number }, T>(to: (r: R) => T) => (r: R) => (r.deleted ? { id: r.id, deleted: true as const, updatedAt: r.updated_at } : to(r));
export const syncedCalendar = orTombstone(toCalendar);
export const syncedEvent = orTombstone(toEvent);

/** Everything changed after revision `cursor`, at most about PULL_LIMIT rows; `cursor` of the answer says how far it got. */
export async function pullSince(env: AppEnv, userId: number, cursor: number): Promise<Pulled> {
	const db = env.DB;
	const current = (await db.prepare("SELECT rev FROM calendar_settings WHERE user_id = ?").bind(userId).first<{ rev: number }>())!.rev;
	if (cursor >= current) return { cursor: current, more: false, calendars: [], events: [], alerts: [], marks: [] };
	const edge = await db
		.prepare(
			`SELECT rev FROM (
				SELECT rev FROM calendar_calendars WHERE user_id = ?1 AND rev > ?2 UNION ALL
				SELECT rev FROM calendar_events WHERE user_id = ?1 AND rev > ?2 UNION ALL
				SELECT rev FROM calendar_event_alerts WHERE user_id = ?1 AND rev > ?2 UNION ALL
				SELECT rev FROM calendar_event_marks WHERE user_id = ?1 AND rev > ?2
			) ORDER BY rev LIMIT 1 OFFSET ?3`,
		)
		.bind(userId, cursor, PULL_LIMIT - 1)
		.first<{ rev: number }>();
	const upper = edge && edge.rev < current ? edge.rev : current;
	const range = (table: string, columns: string) => db.prepare(`SELECT ${columns} FROM ${table} WHERE user_id = ? AND rev > ? AND rev <= ? ORDER BY rev`).bind(userId, cursor, upper);
	const [c, e, a, m] = await db.batch([range("calendar_calendars", CALENDAR_LIST), range("calendar_events", EVENT_LIST), range("calendar_event_alerts", "key, alerts, updated_at"), range("calendar_event_marks", MARK_LIST)]);
	return {
		cursor: upper,
		more: upper < current,
		calendars: (c.results as unknown as CalendarRow[]).map(syncedCalendar),
		events: (e.results as unknown as EventRow[]).map(syncedEvent),
		alerts: (a.results as unknown as AlertsRow[]).map(toEventAlerts),
		marks: (m.results as unknown as MarkRow[]).map(toEventMark),
	};
}
