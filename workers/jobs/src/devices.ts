import { connectSocket, endPush, isSupported, parsePushRegistration, supportedTransports, type PushTarget } from "@coco/push";
import type { Owner } from "./caller";
import { HttpError, now, type AppEnv } from "./lib";

/** The app's stable id for this phone installation (Android: Settings.Secure.ANDROID_ID). */
const INSTALLATION_ID = /^[A-Za-z0-9_-]{16,128}$/;

/** Phones that haven't talked to us for this long get nothing (their Coco Auth session can't still be alive). */
export const MAX_IDLE_MS = 30 * 86_400_000;

export interface Device {
	id: string;
	name: string;
	lastSeenAt: number;
	/** `fcm`, `socket`, or `none`: it gets no notifications. */
	transport: string;
}

const PHONE = "id, session_id AS sessionId, push_transport AS transport, push_token AS token";

/** What a phone is told about this server: how it can be notified. */
const abilities = (env: AppEnv) => ({ pushTransports: supportedTransports(env) });

/**
 * Registers (or refreshes) the phone the owner is signed in on: one row per installation, pointing at the session that is
 * current. It replaces what was known about the phone, so it is only ever reached one way. A session and a token
 * belong to one phone: another row that has them lost them.
 */
export async function registerDevice(env: AppEnv, owner: Owner, body: { installationId?: unknown; name?: unknown; push?: unknown }): Promise<Response> {
	if (typeof body.installationId !== "string" || !INSTALLATION_ID.test(body.installationId)) {
		throw new HttpError(400, "installationId must be 16–128 characters of A-Z, a-z, 0-9, _ and -");
	}
	const push = parsePushRegistration(body.push);
	if (!isSupported(env, push.transport)) {
		return Response.json({ error: "push_unsupported", message: "This server can't send notifications that way", ...abilities(env) }, { status: 409 });
	}
	const name = ((typeof body.name === "string" && body.name.trim()) || owner.clientName || "Android phone").slice(0, 100);
	const [before, , , saved] = await env.DB.batch<PushTarget>([
		env.DB.prepare(`SELECT ${PHONE} FROM devices WHERE installation_id = ? OR session_id = ?`).bind(body.installationId, owner.sessionId),
		env.DB.prepare("DELETE FROM devices WHERE session_id = ? AND installation_id <> ?").bind(owner.sessionId, body.installationId),
		env.DB.prepare("UPDATE devices SET push_transport = 'none', push_token = NULL WHERE push_transport = ? AND push_token = ? AND installation_id <> ?").bind(push.transport, push.token, body.installationId),
		env.DB.prepare(
			`INSERT INTO devices (id, user_id, name, installation_id, session_id, push_transport, push_token, created_at, last_seen_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?8)
			 ON CONFLICT (installation_id) DO UPDATE SET user_id = ?2, name = ?3, session_id = ?5, push_transport = ?6, push_token = ?7, last_seen_at = ?8
			 RETURNING ${PHONE}`,
		).bind(crypto.randomUUID(), owner.userId, name, body.installationId, owner.sessionId, push.transport, push.token, now()),
	]);
	const [phone] = saved.results;
	await Promise.all(before.results.filter((old) => old.id !== phone.id || old.sessionId !== phone.sessionId || old.transport !== phone.transport).map((old) => endPush(env, old)));
	return Response.json({ deviceId: phone.id, ...abilities(env) });
}

export async function listDevices(env: AppEnv): Promise<Device[]> {
	return (await env.DB.prepare("SELECT id, name, last_seen_at AS lastSeenAt, push_transport AS transport FROM devices ORDER BY last_seen_at DESC").all<Device>()).results;
}

/** Removes a phone and signs it out: still signed in it would only register again. */
export async function removeDevice(env: AppEnv, id: string): Promise<void> {
	const phone = await env.DB.prepare(`DELETE FROM devices WHERE id = ? RETURNING ${PHONE}`).bind(id).first<PushTarget>();
	if (!phone) throw new HttpError(404, "No such phone");
	await env.AUTH.logout(phone.sessionId);
	await endPush(env, phone);
}

/** The phones that want to be told. */
export async function phonesToTell(env: AppEnv): Promise<PushTarget[]> {
	return (await env.DB.prepare(`SELECT ${PHONE} FROM devices WHERE push_transport <> 'none' AND last_seen_at > ?`).bind(now() - MAX_IDLE_MS).all<PushTarget>()).results;
}

/** Nothing more is sent to this phone until it registers again, unless it just did with another session, transport or token. */
export async function dropPhone(env: AppEnv, phone: PushTarget): Promise<void> {
	const { meta } = await env.DB.prepare("UPDATE devices SET push_transport = 'none', push_token = NULL WHERE id = ? AND session_id = ? AND push_transport = ? AND push_token IS ?")
		.bind(phone.id, phone.sessionId, phone.transport, phone.token)
		.run();
	if (meta.changes) await endPush(env, phone);
}

/** Opens the socket of the phone the owner is signed in on: the one that registered with this very session. */
export async function connectPhone(env: AppEnv, owner: Owner, request: Request): Promise<Response> {
	if (request.headers.get("upgrade")?.toLowerCase() !== "websocket") throw new HttpError(426, "This address only opens a WebSocket");
	const origin = request.headers.get("origin");
	if (origin !== null && origin !== new URL(request.url).origin) throw new HttpError(403, "Not from another site");
	const phone = await env.DB.prepare(`UPDATE devices SET last_seen_at = ? WHERE session_id = ? AND user_id = ? AND push_transport = 'socket' RETURNING ${PHONE}`)
		.bind(now(), owner.sessionId, owner.userId)
		.first<PushTarget>();
	// Nothing would ever arrive here: the phone has to say first that it uses the socket.
	if (!phone) return Response.json({ error: "push_not_registered", message: 'Choose this connection first: POST /api/devices with push {"transport":"socket"}.' }, { status: 409 });
	return connectSocket(env, phone);
}
