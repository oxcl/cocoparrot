// How a phone is reached: its own connection and the like (@coco/push), or Google with the Firebase key the person brought.
import { deliver, endPush, parsePushRegistration, TRANSPORTS, type PushTarget, type PushTransport } from "@coco/push";
import { decryptString, HttpError } from "@coco/worker-kit";
import { createFcm } from "./fcm";
import type { AppEnv } from "./lib";

export type Transport = PushTransport | "fcm";

export interface Phone {
	id: string;
	session_id: string;
	push_transport: Transport;
	push_token: string | null;
}

/** A phone with its person's Firebase key, if it is reached with that: `SELECT ${REACHABLE}`. */
export type ReachablePhone = Phone & { sealed_key: string | null };
export const REACHABLE = `p.id, p.session_id, p.push_transport, p.push_token, f.sealed_key FROM push_phones p
	LEFT JOIN push_firebase f ON f.user_id = p.user_id AND p.push_transport = 'fcm'`;

export interface Registration {
	transport: Transport;
	token: string | null;
}

export function parseRegistration(push: unknown): Registration {
	const { transport, token } = (push ?? {}) as Record<string, unknown>;
	if (transport !== "fcm") return parsePushRegistration(push);
	if (typeof token !== "string" || token.length < 8 || token.length > 4096) throw new HttpError(400, '"fcm" needs a valid push.token');
	return { transport, token };
}

/** The ways this server can reach a person's phones. */
export const transportsOf = (firebase: unknown): Transport[] => (firebase ? [...TRANSPORTS, "fcm"] : TRANSPORTS);

const targetOf = (p: Phone, transport: PushTransport): PushTarget => ({ id: p.id, sessionId: p.session_id, transport, token: p.push_token });

/** Sends one data message, or keeps it for a phone that is away. False when that can't be done now. Never throws. */
export async function send(env: AppEnv, phone: ReachablePhone, data: Record<string, string>): Promise<boolean> {
	if (phone.push_transport === "fcm") return sendFcm(env, phone, data);
	let sent = false;
	await deliver(env, [targetOf(phone, phone.push_transport)], data, (_, r) => {
		sent = r.ok;
	});
	return sent;
}

async function sendFcm(env: AppEnv, phone: ReachablePhone, data: Record<string, string>): Promise<boolean> {
	try {
		const ttlSec = data.expiresAt ? (Number(data.expiresAt) - Date.now()) / 1000 : undefined;
		const r = await createFcm(await decryptString(env.SEALING_KEY, phone.sealed_key!)).send(phone.push_token!, data, { ttlSec });
		if (!r.ok) console.error("push failed", "fcm", phone.id, `${r.status} ${r.error}`);
		return r.ok;
	} catch (err) {
		console.error("push failed", "fcm", phone.id, String(err));
		return false;
	}
}

/** The phone's registration ended: what is held for it goes. */
export async function end(env: AppEnv, phone: Phone): Promise<void> {
	if (phone.push_transport !== "fcm") await endPush(env, targetOf(phone, phone.push_transport));
}
