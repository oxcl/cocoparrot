// The pictures behind chats, which a setting names (packages/worker-kit/src/settings.ts) as `picture:<id>`.
import { Buffer } from "node:buffer";
import { ApiError } from "./core";
import { now, type AppEnv } from "./lib";

/** As base64 it has to fit into one row of D1 (2 MB). */
export const MAX_BACKGROUND = 1_400_000;
const MAX_BACKGROUNDS = 40;
const PICTURE_ID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const DAY = 24 * 3_600_000;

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
