// The phones of a user: one row per installation, pointing at the Coco Auth session that is current.
import { connectSocket, parsePushRegistration, refuseUnsupported, supportedTransports, type PushRegistration, type PushTransport } from "@coco/push";
import { HttpError } from "@coco/worker-kit";
import { now, type AppEnv } from "./lib";
import { endPushOf, PUSH_COLUMNS, setPush, type PushRow } from "./push";

/** The app's stable id for this phone installation (Android: Settings.Secure.ANDROID_ID). */
const INSTALLATION_ID = /^[A-Za-z0-9_-]{16,128}$/;

export interface Device {
	id: string;
	name: string;
	lastSeenAt: number;
	/** How it is told about changes. */
	push: PushTransport;
}

export interface Registration {
	installationId: string;
	name: string;
	/** Undefined: stays as it is. */
	push?: PushRegistration;
}

/** Checks what a phone sends to register; a 400 says what is wrong. */
export function parseRegistration(clientName: string, body: { installationId?: unknown; name?: unknown; push?: unknown }): Registration {
	if (typeof body.installationId !== "string" || !INSTALLATION_ID.test(body.installationId)) {
		throw new HttpError(400, "installationId must be 16–128 characters of A-Z, a-z, 0-9, _ and -");
	}
	const name = ((typeof body.name === "string" && body.name.trim()) || clientName || "Android phone").slice(0, 100);
	return { installationId: body.installationId, name, push: body.push === undefined ? undefined : parsePushRegistration(body.push) };
}

/**
 * Registers (or refreshes) the phone of a signed-in session. A new session on the same installation takes the row over,
 * and what was held for the old one ends. Answers 409 `push_unsupported` without changing anything.
 */
export async function registerDevice(env: AppEnv, userId: number, sessionId: string, r: Registration): Promise<Response> {
	const refused = r.push && refuseUnsupported(env, r.push);
	if (refused) return refused;
	const t = now();
	const find = () => env.DB.prepare(`SELECT ${PUSH_COLUMNS} FROM devices WHERE user_id = ? AND installation_id = ?`).bind(userId, r.installationId).first<PushRow>();
	const before = await find();
	await env.DB.prepare(
		`INSERT INTO devices (id, user_id, name, installation_id, session_id, created_at, last_seen_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?6)
		 ON CONFLICT (user_id, installation_id) DO UPDATE SET name = ?3, session_id = ?5, last_seen_at = ?6`,
	)
		.bind(crypto.randomUUID(), userId, r.name, r.installationId, sessionId, t)
		.run();
	const { id } = (await find())!;
	// One session is one phone: a row this session registered under another installation id lets go of it.
	const { results: others } = await env.DB.prepare(`SELECT ${PUSH_COLUMNS} FROM devices WHERE session_id = ? AND id <> ?`).bind(sessionId, id).all<PushRow>();
	if (others.length) await env.DB.prepare("UPDATE devices SET session_id = NULL, push_transport = 'none', push_token = NULL WHERE session_id = ? AND id <> ?").bind(sessionId, id).run();
	const ended = before && before.session_id !== sessionId ? [before, ...others] : others;
	await Promise.all(ended.map((d) => endPushOf(env, d)));
	if (r.push) await setPush(env, id, r.push);
	return Response.json({ deviceId: id, pushTransports: supportedTransports(env) });
}

/** The phone registered with this session. */
async function deviceOfSession(env: AppEnv, userId: number, sessionId: string): Promise<PushRow> {
	const row = await env.DB.prepare(`UPDATE devices SET last_seen_at = ? WHERE user_id = ? AND session_id = ? RETURNING ${PUSH_COLUMNS}`)
		.bind(now(), userId, sessionId)
		.first<PushRow>();
	if (!row) throw new HttpError(403, "Register this phone first");
	return row;
}

/** The phone chose another way to get its pushes. */
export async function changePush(env: AppEnv, userId: number, sessionId: string, body: unknown): Promise<Response> {
	const push = parsePushRegistration(body);
	const refused = refuseUnsupported(env, push);
	if (refused) return refused;
	await setPush(env, (await deviceOfSession(env, userId, sessionId)).id, push);
	return Response.json({ ok: true, pushTransports: supportedTransports(env) });
}

/** The phone's own push connection (transport "socket"), held by its PushHub object. */
export async function openSocket(env: AppEnv, userId: number, sessionId: string): Promise<Response> {
	const row = await deviceOfSession(env, userId, sessionId);
	// Nothing would ever arrive here: the phone has to say first that it uses the socket.
	if (row.push_transport !== "socket") {
		return Response.json({ error: "push_not_registered", message: 'Choose this connection first: PUT /api/v1/push {"transport":"socket"}.' }, { status: 409 });
	}
	return connectSocket(env, { id: row.id, sessionId });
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
	const { results } = await env.DB.prepare("SELECT id, name, last_seen_at, push_transport FROM devices WHERE user_id = ? ORDER BY last_seen_at DESC")
		.bind(userId)
		.all<{ id: string; name: string; last_seen_at: number; push_transport: PushTransport }>();
	return results.map((d) => ({ id: d.id, name: d.name, lastSeenAt: d.last_seen_at, push: d.push_transport }));
}

export async function removeDevice(env: AppEnv, userId: number, id: string): Promise<void> {
	const row = await env.DB.prepare(`DELETE FROM devices WHERE id = ? AND user_id = ? RETURNING ${PUSH_COLUMNS}`).bind(id, userId).first<PushRow>();
	if (!row) throw new HttpError(404, "No such phone");
	await endPushOf(env, row);
}
