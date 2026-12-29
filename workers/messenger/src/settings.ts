// What a person set in the app, kept so that all their phones have it and a new one gets it. The server doesn't read it: a
// setting is a name and a text of the phone's (android/apps/messenger, cloud/SavedSettings.kt), and the latest change counts.
import { Buffer } from "node:buffer";
import { ApiError } from "./core";
import { now, type AppEnv } from "./lib";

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
/** Of a picture: as base64 it has to fit into one row of D1 (2 MB). */
export const MAX_BACKGROUND = 1_400_000;
const MAX_BACKGROUNDS = 40;
const PICTURE_ID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const DAY = 24 * 3_600_000;

function parse(raw: unknown): Setting[] {
	const wrong = () => new ApiError(400, "Expected { settings: [{ name, value?: string | null, at }] }");
	if (!Array.isArray(raw)) throw wrong();
	if (raw.length > MAX_SETTINGS) throw new ApiError(413, `At most ${MAX_SETTINGS} settings`);
	const t = now();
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
export async function saveSettings(env: AppEnv, userId: number, raw: unknown): Promise<{ settings: Setting[]; changed: boolean }> {
	const mine = parse(raw);
	let changed = false;
	if (mine.length) {
		const r = await env.DB.prepare(
			`INSERT INTO messenger_settings (user_id, name, value, at)
			 SELECT ?1, j.value ->> 'name', j.value ->> 'value', j.value ->> 'at' FROM json_each(?2) j
			 WHERE EXISTS (SELECT 1 FROM messenger_settings WHERE user_id = ?1 AND name = j.value ->> 'name')
			    OR (SELECT COUNT(*) FROM messenger_settings WHERE user_id = ?1) + ?3 <= ${MAX_SETTINGS}
			 ON CONFLICT (user_id, name) DO UPDATE SET value = excluded.value, at = excluded.at WHERE excluded.at > messenger_settings.at`,
		)
			.bind(userId, JSON.stringify(mine), mine.length)
			.run();
		changed = r.meta.changes > 0;
	}
	const { results } = await env.DB.prepare("SELECT name, value, at FROM messenger_settings WHERE user_id = ? ORDER BY name").bind(userId).all<Setting>();
	return { settings: results, changed };
}

const pictureId = (id: string) => {
	if (!PICTURE_ID.test(id)) throw new ApiError(404, "Not found");
	return id;
};

/** Keeps a picture before the setting that names it is saved. Those no setting names any more go. */
export async function saveBackground(env: AppEnv, userId: number, id: string, file: Uint8Array) {
	pictureId(id);
	if (file.length > MAX_BACKGROUND) throw new ApiError(413, `At most ${MAX_BACKGROUND} bytes`);
	if (!(file[0] === 0xff && file[1] === 0xd8 && file[2] === 0xff)) throw new ApiError(415, "Expected a JPEG picture");
	const t = now();
	await env.DB.prepare(
		`DELETE FROM messenger_backgrounds WHERE user_id = ?1 AND created_at < ?2
		 AND NOT EXISTS (SELECT 1 FROM messenger_settings s WHERE s.user_id = ?1 AND instr(s.value, 'picture:' || messenger_backgrounds.id) > 0)`,
	)
		.bind(userId, t - DAY)
		.run();
	const r = await env.DB.prepare("SELECT COUNT(*) AS n FROM messenger_backgrounds WHERE user_id = ? AND id <> ?").bind(userId, id).first<{ n: number }>();
	if (r!.n >= MAX_BACKGROUNDS) throw new ApiError(429, `At most ${MAX_BACKGROUNDS} pictures`);
	await env.DB.prepare("INSERT OR REPLACE INTO messenger_backgrounds (user_id, id, data, created_at) VALUES (?, ?, ?, ?)")
		.bind(userId, id, Buffer.from(file).toString("base64"), t)
		.run();
}

export async function background(env: AppEnv, userId: number, id: string): Promise<Uint8Array> {
	const row = await env.DB.prepare("SELECT data FROM messenger_backgrounds WHERE user_id = ? AND id = ?").bind(userId, pictureId(id)).first<{ data: string }>();
	if (!row) throw new ApiError(404, "Not found");
	return Buffer.from(row.data, "base64");
}
