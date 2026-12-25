import { HttpError } from "@coco/worker-kit";
import { now, type AppEnv } from "./lib";

/** The app's stable id for this phone installation (Android: Settings.Secure.ANDROID_ID). */
const INSTALLATION_ID = /^[A-Za-z0-9_-]{16,128}$/;
const validFcmToken = (t: unknown): t is string => typeof t === "string" && t.length >= 8 && t.length <= 4096;

export interface Device {
	id: string;
	name: string;
	lastSeenAt: number;
	push: boolean;
}

/**
 * Registers (or refreshes) the phone of a signed-in session: one row per installation and user, pointing at the
 * session that is current. The row keeps its push token; a token held by another row (the same phone with another
 * account) moves here, because one token belongs to one phone.
 */
export async function registerDevice(
	env: AppEnv,
	userId: number,
	sessionId: string,
	clientName: string,
	body: { installationId?: unknown; name?: unknown; fcmToken?: unknown },
): Promise<{ deviceId: string }> {
	if (typeof body.installationId !== "string" || !INSTALLATION_ID.test(body.installationId)) {
		throw new HttpError(400, "installationId must be 16–128 characters of A-Z, a-z, 0-9, _ and -");
	}
	if (body.fcmToken !== undefined && body.fcmToken !== null && !validFcmToken(body.fcmToken)) throw new HttpError(400, "Bad fcmToken");
	const name = ((typeof body.name === "string" && body.name.trim()) || clientName || "Android phone").slice(0, 100);
	const fcmToken = validFcmToken(body.fcmToken) ? body.fcmToken : null;
	const t = now();
	const id = crypto.randomUUID();
	const row = await env.DB.prepare(
		`INSERT INTO devices (id, user_id, name, installation_id, session_id, fcm_token, created_at, last_seen_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?7)
		 ON CONFLICT (user_id, installation_id) DO UPDATE SET name = ?3, session_id = ?5, fcm_token = COALESCE(?6, fcm_token), last_seen_at = ?7
		 RETURNING id`,
	)
		.bind(id, userId, name, body.installationId, sessionId, fcmToken, t)
		.first<{ id: string }>();
	if (fcmToken) await env.DB.prepare("UPDATE devices SET fcm_token = NULL WHERE fcm_token = ? AND id <> ?").bind(fcmToken, row!.id).run();
	return { deviceId: row!.id };
}

/** When the phone's next alarm is due (null: none is coming); push.ts wakes it then. */
export async function setWake(env: AppEnv, userId: number, sessionId: string | null | undefined, body: { at?: unknown }): Promise<{ ok: true }> {
	const { at } = body;
	if (at !== null && !(Number.isSafeInteger(at) && (at as number) > 0)) throw new HttpError(400, "at must be a time in epoch milliseconds, or null");
	const r = await env.DB.prepare("UPDATE devices SET wake_at = ? WHERE user_id = ? AND session_id = ?").bind(at, userId, sessionId ?? null).run();
	if (!r.meta.changes) throw new HttpError(403, "Only a registered phone can say when to wake it");
	return { ok: true };
}

export async function listDevices(env: AppEnv, userId: number): Promise<Device[]> {
	const { results } = await env.DB.prepare("SELECT id, name, last_seen_at, fcm_token IS NOT NULL AS push FROM devices WHERE user_id = ? ORDER BY last_seen_at DESC")
		.bind(userId)
		.all<{ id: string; name: string; last_seen_at: number; push: number }>();
	return results.map((d) => ({ id: d.id, name: d.name, lastSeenAt: d.last_seen_at, push: !!d.push }));
}

export async function removeDevice(env: AppEnv, userId: number, id: string): Promise<void> {
	const r = await env.DB.prepare("DELETE FROM devices WHERE id = ? AND user_id = ?").bind(id, userId).run();
	if (!r.meta.changes) throw new HttpError(404, "No such phone");
}
