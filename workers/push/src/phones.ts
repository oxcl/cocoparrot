// The phones, the addresses their apps have here, and the person's Firebase project.
import { connectSocket, deliver, endPush, parsePushRegistration, refuseUnsupported, supportedTransports, type PushRegistration, type PushTransport } from "@coco/push";
import { encryptString, FCM_SCOPE, googleAccessToken, HttpError, parseServiceAccount, randomToken } from "@coco/worker-kit";
import { wakeAt } from "./hub";
import { APP, sender, type AppEnv } from "./lib";

const INSTALLATION_ID = /^[A-Za-z0-9_-]{16,128}$/;
/** More apps than a phone has; every one can have an address per account. */
const MAX_ADDRESSES = 500;

export interface Phone {
	id: string;
	session_id: string;
	push_transport: PushTransport;
	push_token: string | null;
}
const COLUMNS = "id, session_id, push_transport, push_token";

/** What a session says about itself: the user and the Coco Auth session. */
export interface Session {
	userId: number;
	sessionId: string;
}

const end = (env: AppEnv, p: Phone) => endPush(env, { id: p.id, sessionId: p.session_id, transport: p.push_transport });

const firebaseOf = (env: AppEnv, userId: number) =>
	env.DB.prepare("SELECT project, sealed_key FROM firebase WHERE user_id = ?").bind(userId).first<{ project: string; sealed_key: string }>();

async function setPush(env: AppEnv, before: Phone, push: PushRegistration) {
	await env.DB.prepare("UPDATE phones SET push_transport = ?, push_token = ? WHERE id = ?").bind(push.transport, push.token, before.id).run();
	if (before.push_transport !== push.transport) await end(env, before);
}

/** The phone signed in with this session says that it is here, and how to reach it. */
export async function registerPhone(env: AppEnv, s: Session, body: Record<string, unknown>): Promise<Response> {
	const { installationId } = body;
	if (typeof installationId !== "string" || !INSTALLATION_ID.test(installationId)) throw new HttpError(400, "installationId must be 16–128 characters of A-Z, a-z, 0-9, _ and -");
	const push = body.push === undefined ? undefined : parsePushRegistration(body.push);
	const firebase = await firebaseOf(env, s.userId);
	const can = await sender(env, firebase?.sealed_key);
	const refused = push && refuseUnsupported(can, push);
	if (refused) return refused;
	// What this phone was under an older session, and what this session was under another installation.
	const { results: old } = await env.DB.prepare(`DELETE FROM phones WHERE (user_id = ?1 AND installation_id = ?2) <> (session_id = ?3) AND (session_id = ?3 OR (user_id = ?1 AND installation_id = ?2)) RETURNING ${COLUMNS}`)
		.bind(s.userId, installationId, s.sessionId)
		.all<Phone>();
	await Promise.all(old.map((p) => end(env, p)));
	await env.DB.prepare("INSERT INTO phones (id, user_id, session_id, installation_id) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
		.bind(crypto.randomUUID(), s.userId, s.sessionId, installationId)
		.run();
	const phone = await phoneOf(env, s);
	if (push) await setPush(env, phone, push);
	const { results } = await env.DB.prepare("SELECT id FROM addresses WHERE phone_id = ?").bind(phone.id).all<{ id: string }>();
	return Response.json({ addresses: results.map((a) => a.id), firebaseProject: firebase?.project ?? null, pushTransports: supportedTransports(can) });
}

async function phoneOf(env: AppEnv, s: Session): Promise<Phone> {
	const phone = await env.DB.prepare(`SELECT ${COLUMNS} FROM phones WHERE user_id = ? AND session_id = ?`).bind(s.userId, s.sessionId).first<Phone>();
	if (!phone) throw new HttpError(403, "Register this phone first");
	return phone;
}

export async function removePhone(env: AppEnv, s: Session): Promise<void> {
	const phone = await env.DB.prepare(`DELETE FROM phones WHERE user_id = ? AND session_id = ? RETURNING ${COLUMNS}`).bind(s.userId, s.sessionId).first<Phone>();
	if (phone) await end(env, phone);
}

export async function openSocket(env: AppEnv, s: Session): Promise<Response> {
	const phone = await phoneOf(env, s);
	if (phone.push_transport !== "socket") {
		return Response.json({ error: "push_not_registered", message: 'Choose this connection first: POST /api/v1/phone with push {"transport":"socket"}.' }, { status: 409 });
	}
	return connectSocket(env, { id: phone.id, sessionId: s.sessionId });
}

/** When this phone's next alarm is due: { at } in epoch ms, null for none. It is pushed to then. */
export async function setWake(env: AppEnv, s: Session, { at }: Record<string, unknown>): Promise<void> {
	if (at !== null && !(Number.isSafeInteger(at) && (at as number) > 0)) throw new HttpError(400, "at must be a time in epoch milliseconds, or null");
	await wakeAt(env, (await phoneOf(env, s)).id, at as number | null);
}

/** A notice to this phone, to see that it arrives. */
export async function sendTest(env: AppEnv, s: Session): Promise<void> {
	const phone = await phoneOf(env, s);
	const via = await sender(env, (await firebaseOf(env, s.userId))?.sealed_key);
	let failed = phone.push_transport === "none";
	const data = { kind: "notice", app: APP, notice: "test", message: "This is a test. Your apps' notifications reach this phone.", expiresAt: String(Date.now() + 600_000) };
	await deliver(via, [{ id: phone.id, sessionId: phone.session_id, transport: phone.push_transport, token: phone.push_token }], data, (_, r) => {
		failed = !r.ok;
	});
	if (failed) throw new HttpError(503, "This phone can't be reached that way now");
}

/** A new address for an app on this phone. */
export async function addAddress(env: AppEnv, s: Session): Promise<string> {
	const phone = await phoneOf(env, s);
	const id = randomToken(24);
	const { meta } = await env.DB.prepare("INSERT INTO addresses (id, phone_id) SELECT ?1, ?2 WHERE (SELECT COUNT(*) FROM addresses WHERE phone_id = ?2) < ?3")
		.bind(id, phone.id, MAX_ADDRESSES)
		.run();
	if (!meta.changes) throw new HttpError(409, "This phone has too many addresses");
	return id;
}

export async function removeAddress(env: AppEnv, s: Session, id: string): Promise<void> {
	await env.DB.prepare("DELETE FROM addresses WHERE id = ? AND phone_id = ?").bind(id, (await phoneOf(env, s)).id).run();
}

/** Takes the service-account key of the person's Firebase project, once Google says that it works. */
export async function setFirebase(env: AppEnv, userId: number, body: Record<string, unknown>): Promise<{ firebaseProject: string }> {
	const { project_id, client_email, private_key } = body;
	if (body.type !== "service_account" || typeof project_id !== "string" || typeof client_email !== "string" || typeof private_key !== "string") {
		throw new HttpError(400, "That isn't the key of a service account. In Firebase: Project settings, Service accounts, Generate new private key.");
	}
	// Only what is needed; above all not the address in the file that the key would be sent to.
	const key = parseServiceAccount({ project_id, client_email, private_key });
	try {
		await googleAccessToken(key, FCM_SCOPE);
	} catch (err) {
		console.warn("Firebase key refused", String(err).slice(0, 300));
		throw new HttpError(400, "Google doesn't accept this key. Make a new one and try again.");
	}
	await env.DB.prepare("INSERT INTO firebase (user_id, project, sealed_key) VALUES (?1, ?2, ?3) ON CONFLICT (user_id) DO UPDATE SET project = ?2, sealed_key = ?3")
		.bind(userId, project_id, await encryptString(env.SEALING_KEY, JSON.stringify(key)))
		.run();
	return { firebaseProject: project_id };
}

/** Forgets the key. Phones that used Google's push hear nothing until they choose another way. */
export async function removeFirebase(env: AppEnv, userId: number): Promise<void> {
	await env.DB.batch([
		env.DB.prepare("DELETE FROM firebase WHERE user_id = ?").bind(userId),
		env.DB.prepare("UPDATE phones SET push_transport = 'none', push_token = NULL WHERE user_id = ? AND push_transport = 'fcm'").bind(userId),
	]);
}
