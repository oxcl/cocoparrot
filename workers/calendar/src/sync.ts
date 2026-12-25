// POST /sync: what a phone changed, by the rules of docs/calendar/API.md "Sync", and what it has to know.
import { now, type AppEnv } from "./lib";
import { isTombstone, type Calendar, type Event, type EventAlerts, type EventMark, type Rejected, type SyncRequest, type Tombstone } from "./model";
import { calendarRow, calendarRows, calendarTombstone, Changes, eventAlertsByKey, eventMarksByKey, eventRow, eventRowsById, pullSince, syncedCalendar, syncedEvent, type CalendarRow, type EventRow, type Pulled } from "./store";

const READ_ONLY = "This calendar is read only";

export interface Synced extends Pulled {
	rejected: Rejected[];
	/** Something was written: the other phones have to hear of it. */
	changed: boolean;
}

/** Both ways in one call. The user must exist (getSettings). */
export async function sync(env: AppEnv, userId: number, req: SyncRequest): Promise<Synced> {
	const rejected = [...req.rejected];
	let changed = false;
	if (req.calendars.length || req.events.length || req.alerts.length || req.marks.length) changed = await apply(env, userId, req, rejected);
	const pulled = await pullSince(env, userId, req.cursor);
	await addOverruled(env, userId, req, rejected, pulled);
	return { ...pulled, rejected, changed };
}

async function apply(env: AppEnv, userId: number, req: SyncRequest, rejected: Rejected[]): Promise<boolean> {
	const changes = new Changes(env, userId);
	const { own, foreign } = await applyCalendars(env, userId, req, rejected, changes);
	await applyEvents(env, userId, req, rejected, changes, own, foreign);
	changes.putEventAlerts(req.alerts);
	changes.putEventMarks(req.marks);
	if (req.calendars.length || req.events.length) changes.tidy(now());
	return changes.commit();
}

/** Calendars. Returns the ids of the own calendars there are afterwards, and of the ones that aren't ours. */
async function applyCalendars(env: AppEnv, userId: number, req: SyncRequest, rejected: Rejected[], changes: Changes): Promise<{ own: Set<string>; foreign: Set<string> }> {
	const known = new Map((await calendarRows(env, userId, true)).map((c) => [c.id, c]));
	const isOwn = (c: CalendarRow | undefined) => c?.kind === "own" && !c.deleted;
	const own = new Set([...known.values()].filter(isOwn).map((c) => c.id));
	let defaultId = [...known.values()].find((c) => isOwn(c) && c.is_default)?.id;
	const reject = (id: string, error: string) => void rejected.push({ kind: "calendar", id, error });

	const rows: CalendarRow[] = [];
	const looks: CalendarRow[] = [];
	for (const c of req.calendars) {
		if (isTombstone(c)) continue;
		const before = known.get(c.id);
		if (before && before.kind !== "own") {
			if (before.deleted) reject(c.id, "This calendar is gone");
			else looks.push(calendarRow({ ...c, kind: before.kind, isDefault: false }));
			continue;
		}
		if (c.kind !== "own") {
			reject(c.id, "Only own calendars can be made here");
			continue;
		}
		if (before && before.updated_at > c.updatedAt) continue;
		rows.push(calendarRow({ ...c, kind: "own", isDefault: false }));
		own.add(c.id);
		if (c.isDefault && !before?.is_default) defaultId = c.id;
	}
	// Deletions last: the default calendar can go when the same call makes another one the default.
	for (const c of req.calendars) {
		if (!isTombstone(c)) continue;
		const before = known.get(c.id);
		if (before && !before.deleted && before.kind !== "own") reject(c.id, "This calendar can only be hidden here");
		else if (c.id === defaultId) reject(c.id, "The default calendar can't be deleted");
		else if (!before || (before.kind === "own" && before.updated_at <= c.updatedAt)) {
			rows.push(calendarTombstone(c));
			own.delete(c.id);
		}
	}
	changes.putCalendars(rows);
	changes.putCalendars(looks, true);
	if (defaultId) changes.setDefault(defaultId);
	return { own, foreign: new Set([...known.values()].filter((c) => c.kind !== "own").map((c) => c.id)) };
}

async function applyEvents(env: AppEnv, userId: number, req: SyncRequest, rejected: Rejected[], changes: Changes, own: Set<string>, foreignCalendars: Set<string>): Promise<void> {
	if (!req.events.length) return;
	const ids = req.events.flatMap((e) => (isTombstone(e) || !e.seriesId ? [e.id] : [e.id, e.seriesId]));
	const known = new Map((await eventRowsById(env, userId, ids)).map((e) => [e.id, e]));
	const reject = (id: string, error: string) => void rejected.push({ kind: "event", id, error });
	const foreign = (e: EventRow | undefined) => !!e && !e.deleted && foreignCalendars.has(e.calendar_id);

	const accepted = new Map<string, Event>();
	const gone: (Tombstone & { calendarId?: string })[] = [];
	const deleted = new Set<string>();
	// A deletion only counts when it wins: an older one must not take a series from the rows that need it.
	for (const e of req.events) {
		if (!isTombstone(e)) continue;
		const before = known.get(e.id);
		if (foreign(before)) reject(e.id, READ_ONLY);
		else {
			gone.push({ ...e, calendarId: before?.calendar_id });
			if (!before || before.updated_at <= e.updatedAt) deleted.add(e.id);
		}
	}
	const take = (e: Event) => {
		if (foreign(known.get(e.id))) reject(e.id, READ_ONLY);
		else if (!own.has(e.calendarId)) reject(e.id, "The event's calendar isn't one of yours, or is gone");
		else accepted.set(e.id, e);
	};
	const events = req.events.filter((e): e is Event => !isTombstone(e));
	for (const e of events) if (!e.seriesId) take(e);
	// Then the ones that replace an occurrence: their series may have come in this call.
	for (const e of events) {
		if (!e.seriesId) continue;
		const stored = known.get(e.seriesId);
		const isSeries = accepted.has(e.seriesId) || (!!stored && !stored.deleted && stored.series_id === null && own.has(stored.calendar_id));
		if (!isSeries || deleted.has(e.seriesId)) reject(e.id, "The series this event belongs to is gone");
		else take(e);
	}
	changes.putEvents([...accepted.values()].map((e) => eventRow(e)));
	changes.deleteEvents(gone);
}

/**
 * Rows the phone sent that aren't what the server has now (rejected, or older than the server's) are in the answer
 * whatever its cursor is, else the phone would keep its version for ever. What the server doesn't have is a tombstone.
 */
async function addOverruled(env: AppEnv, userId: number, req: SyncRequest, rejected: Rejected[], pulled: Pulled): Promise<void> {
	const at = now();
	const refused = (kind: Rejected["kind"]) => new Set(rejected.filter((r) => r.kind === kind && r.id).map((r) => r.id));

	async function add<T extends { updatedAt: number }>(kind: Rejected["kind"], idOf: (row: T) => string, sent: T[], answer: T[], load: (ids: string[]) => Promise<T[]>, none: (id: string) => T) {
		const no = refused(kind);
		const sentAt = new Map(sent.map((r) => [idOf(r), r.updatedAt]));
		const inAnswer = new Set(answer.map(idOf));
		const ask = [...new Set([...sentAt.keys(), ...no])].filter((id) => !inAnswer.has(id));
		if (!ask.length) return;
		const stored = new Map((await load(ask)).map((r) => [idOf(r), r]));
		for (const id of ask) {
			const row = stored.get(id);
			if (row ? no.has(id) || row.updatedAt !== sentAt.get(id) : no.has(id)) answer.push(row ?? none(id));
		}
	}
	const tombstone = (id: string): Tombstone => ({ id, deleted: true, updatedAt: at });
	await add<Calendar | Tombstone>(
		"calendar",
		(c) => c.id,
		// Only its updatedAt is compared.
		req.calendars as Tombstone[],
		pulled.calendars,
		async (ids) => (await calendarRows(env, userId, true)).filter((c) => ids.includes(c.id)).map(syncedCalendar),
		tombstone,
	);
	await add<Event | Tombstone>("event", (e) => e.id, req.events, pulled.events, async (ids) => (await eventRowsById(env, userId, ids)).map(syncedEvent), tombstone);
	await add<EventAlerts>("alerts", (a) => a.key, req.alerts, pulled.alerts, (keys) => eventAlertsByKey(env, userId, keys), (key) => ({ key, alerts: null, updatedAt: at }));
	await add<EventMark>("mark", (m) => m.key, req.marks, pulled.marks, (keys) => eventMarksByKey(env, userId, keys), (key) => ({ key, icon: null, label: "", updatedAt: at }));
}
