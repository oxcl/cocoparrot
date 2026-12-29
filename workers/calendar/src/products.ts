// The calendars other Coco products fill (docs/calendar/API.md): read only here. The ids of their rows come from the
// products' own, so they stay the same however often they are read.
import { birthdays } from "./birthdays";
import { now, stableId, type AppEnv } from "./lib";
import type { Calendar, Event } from "./model";
import { pills } from "./pills";
import { calendarRow, calendarRows, Changes, eventRow } from "./store";

export interface Product {
	kind: Calendar["kind"];
	name: string;
	color: string;
	/** Column of `settings`: when it was last read. */
	readAt: string;
	/** The events there are now; null: the user has no such calendar. */
	events(env: AppEnv, userId: number, calendarId: string, at: number): Promise<Event[] | null>;
}

const ALL: Product[] = [birthdays, pills];
/** They are read again when the last time is this long ago. */
const READ_EVERY = 60_000;

/** Brings these calendars up to date, each at most once a minute unless `always`. True when something changed. */
export async function refreshProducts(env: AppEnv, userId: number, always = false): Promise<boolean> {
	let changed = false;
	for (const product of ALL) changed = (await refreshProduct(env, userId, product, always)) || changed;
	return changed;
}

export async function refreshProduct(env: AppEnv, userId: number, product: Product, always: boolean): Promise<boolean> {
	const at = now();
	const due = await env.DB.prepare(`UPDATE calendar_settings SET ${product.readAt} = ?1 WHERE user_id = ?2 AND ${product.readAt} <= ?3`)
		.bind(at, userId, always ? at : at - READ_EVERY)
		.run();
	if (!due.meta.changes) return false;
	try {
		const id = await stableId(`${product.kind}\n${userId}`);
		return await store(env, userId, product, id, await product.events(env, userId, id, at), at);
	} catch (err) {
		// What is here stays; the next time will do.
		console.error(`${product.kind} failed`, userId, String(err));
		return false;
	}
}

async function store(env: AppEnv, userId: number, { kind, name, color }: Product, id: string, events: Event[] | null, at: number): Promise<boolean> {
	const calendars = await calendarRows(env, userId);
	const known = calendars.some((c) => c.id === id);
	if (!events && !known) return false;
	const changes = new Changes(env, userId);
	if (!known) {
		const position = Math.max(-1, ...calendars.map((c) => c.position)) + 1;
		changes.putForeignCalendars([calendarRow({ id, name, color, kind, visible: true, isDefault: false, alerts: [], allDayAlerts: [], position, updatedAt: at })]);
	} else if (!events) {
		changes.add("UPDATE calendar_calendars SET deleted = 1, updated_at = MAX(updated_at, ?3), rev = (SELECT rev + 1 FROM calendar_settings WHERE user_id = ?1) WHERE user_id = ?1 AND id = ?2", id, at);
	}
	const rows = events ?? [];
	changes.putRemoteEvents(rows.map((e) => eventRow(e)));
	changes.clearEvents(at, "calendar_id = ?3 AND id NOT IN (SELECT value FROM json_each(?4))", id, JSON.stringify(rows.map((e) => e.id)));
	return changes.commit();
}
