// What a person set in an app, kept so that all their phones have it and a new one gets it. The server doesn't read it: a setting is a
// name and a text of the phone's (android/core/settings), and the latest change counts. Each app has a table of its own for it:
// (user_id, name, value, at), PRIMARY KEY (user_id, name).
import { HttpError } from "./hono";

export interface Setting {
	name: string;
	/** Null: as usual again. */
	value: string | null;
	/** When it was changed. */
	at: number;
}

const MAX_NAME = 1000;
const MAX_VALUE = 1000;
const MAX_SETTINGS = 5000;

function parse(raw: unknown): Setting[] {
	const wrong = () => new HttpError(400, "Expected { settings: [{ name, value?: string | null, at }] }");
	if (!Array.isArray(raw)) throw wrong();
	if (raw.length > MAX_SETTINGS) throw new HttpError(413, `At most ${MAX_SETTINGS} settings`);
	const t = Date.now();
	return raw.map((s) => {
		if (!s || typeof s.name !== "string" || !s.name || s.name.length > MAX_NAME) throw wrong();
		const value = s.value ?? null;
		if (value !== null && (typeof value !== "string" || value.length > MAX_VALUE)) throw wrong();
		if (!Number.isSafeInteger(s.at) || s.at < 0) throw wrong();
		// A phone whose clock is ahead must not win for ever.
		return { name: s.name, value, at: Math.min(s.at, t) };
	});
}

/** Keeps what is newer than what is here. Answers all there is then, and whether anything changed. */
export async function saveSettings(db: D1Database, table: `${string}_settings`, userId: number, raw: unknown): Promise<{ settings: Setting[]; changed: boolean }> {
	const mine = parse(raw);
	let changed = false;
	if (mine.length) {
		const r = await db.prepare(
			`INSERT INTO ${table} (user_id, name, value, at)
			 SELECT ?1, j.value ->> 'name', j.value ->> 'value', j.value ->> 'at' FROM json_each(?2) j
			 WHERE EXISTS (SELECT 1 FROM ${table} WHERE user_id = ?1 AND name = j.value ->> 'name')
			    OR (SELECT COUNT(*) FROM ${table} WHERE user_id = ?1) + ?3 <= ${MAX_SETTINGS}
			 ON CONFLICT (user_id, name) DO UPDATE SET value = excluded.value, at = excluded.at WHERE excluded.at > ${table}.at`,
		)
			.bind(userId, JSON.stringify(mine), mine.length)
			.run();
		changed = r.meta.changes > 0;
	}
	const { results } = await db.prepare(`SELECT name, value, at FROM ${table} WHERE user_id = ? ORDER BY name`).bind(userId).all<Setting>();
	return { settings: results, changed };
}
