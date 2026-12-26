/**
 * One sender per push transport. A new way of reaching phones is one more {@link SENDERS} entry here and one more
 * `PushTransport` in the app's `core:push`; nothing else on the server changes.
 *
 * Who is notified, about what, and whether the phone may still be told stays in the product: it calls {@link deliver}
 * with the phones it has just checked.
 */
import { createFcm, parseServiceAccount } from "@coco/worker-kit";
import { hubFor, type PushHubEnv } from "./hub";
import type { PushTransport } from "./registration";
import { parseWebPushAddress, sendWebPush } from "./webpush";

/** What a worker that pushes needs: the hub binding, and the Firebase key if it offers Google's push. */
export interface PushEnv extends PushHubEnv {
	/** Firebase service-account JSON (a secret); unset = this server has no "fcm". */
	FCM_SERVICE_ACCOUNT?: string;
}

/** One phone to deliver to, as registered. */
export interface PushTarget {
	/** The product's id of the device. */
	id: string;
	/** The Coco Auth session the phone is signed in with. */
	sessionId: string;
	transport: PushTransport;
	token: string | null;
}

/**
 * `waiting`: the phone isn't connected now and gets it when it connects. `gone`: the registration is dead for good (app uninstalled, token rotated), forget it.
 */
export type PushResult = { ok: true; waiting?: boolean } | { ok: false; gone: boolean; error: string };

export interface PushSender {
	/** Can this deployment send through it? */
	available(env: PushEnv): boolean;
	/** Checks the address a phone registers; null for a transport that needs none. */
	validToken: ((token: string) => boolean) | null;
	/** Sends one data message (or accepts it for later). May throw. */
	send(env: PushEnv, to: PushTarget, data: Record<string, string>): Promise<PushResult>;
	/** The phone's registration ended: let go of what is held for it. */
	end?(env: PushEnv, device: { id: string; sessionId: string }): Promise<void>;
	/** The user may now read only these containers: let go of the items held from any other. May throw. */
	keepContainers?(env: PushEnv, deviceId: string, containers: string[]): Promise<void>;
}

const fcm: PushSender = {
	available(env) {
		if (!env.FCM_SERVICE_ACCOUNT) return false;
		try {
			parseServiceAccount(env.FCM_SERVICE_ACCOUNT);
			return true;
		} catch (err) {
			console.error("FCM_SERVICE_ACCOUNT is not a valid service-account JSON", String(err));
			return false;
		}
	},
	validToken: (token) => token.length >= 8 && token.length <= 4096,
	async send(env, to, data) {
		const r = await createFcm(env.FCM_SERVICE_ACCOUNT!).send(to.token!, data, { ttlSec: data.expiresAt ? (Number(data.expiresAt) - Date.now()) / 1000 : undefined });
		return r.ok ? { ok: true } : { ok: false, gone: r.unregistered, error: `${r.status} ${r.error}` };
	},
};

/** The phone's own connection (hub.ts). A phone that is away gets its messages when it connects again. */
const socket: PushSender = {
	available: () => true,
	validToken: null,
	async send(env, to, data) {
		return { ok: true, waiting: !(await hubFor(env, to.id).deliver(to.sessionId, data)) };
	},
	end: (env, device) => hubFor(env, device.id).end(device.sessionId),
	keepContainers: (env, deviceId, containers) => hubFor(env, deviceId).keepContainers(containers),
};

/** UnifiedPush: another app on the phone (Coco Push, ntfy) receives for all of them. The token is a {@link WebPushAddress}. */
const unified: PushSender = {
	available: () => true,
	validToken: (token) => parseWebPushAddress(token) !== null,
	async send(_env, to, data) {
		const res = await sendWebPush(parseWebPushAddress(to.token!)!, data);
		await res.body?.cancel();
		return res.ok ? { ok: true } : { ok: false, gone: res.status === 404 || res.status === 410, error: `the push service answered ${res.status}` };
	},
};

export const SENDERS = { socket, unified, fcm } satisfies Record<string, PushSender>;
export type SendingTransport = keyof typeof SENDERS;

async function sendOne(env: PushEnv, target: PushTarget, transport: SendingTransport, data: Record<string, string>): Promise<PushResult> {
	const sender: PushSender = SENDERS[transport];
	// A phone may still be registered for a transport this deployment has lost (the Firebase key was removed).
	if (!sender.available(env)) return { ok: false, gone: false, error: `this server can't send "${transport}"` };
	try {
		return await sender.send(env, target, data);
	} catch (err) {
		return { ok: false, gone: false, error: String(err) };
	}
}

/**
 * Sends one data message to each phone, through the transport it registered. A message that is worthless after a moment
 * names it in `data.expiresAt` (epoch ms) and isn't given to a phone that comes back later. Failures are logged and never thrown;
 * returns the phones whose registration is gone, for the product to forget. A product that has to know how each send
 * went (to send a message only once, to keep diagnostics) passes `report`.
 */
export async function deliver<T extends PushTarget>(
	env: PushEnv,
	to: T[],
	data: Record<string, string>,
	report?: (target: T, result: PushResult) => void | Promise<void>,
): Promise<T[]> {
	const gone: T[] = [];
	await Promise.all(
		to.map(async (target) => {
			if (target.transport === "none") return;
			const r = await sendOne(env, target, target.transport, data);
			if (!r.ok) {
				console.error("push failed", target.transport, target.id, r.error);
				if (r.gone) gone.push(target);
			}
			await report?.(target, r);
		}),
	);
	return gone;
}

/** A phone's registration ended (signed out, removed, disabled, another transport chosen). Never throws. */
export async function endPush(env: PushEnv, device: { id: string; sessionId: string; transport: PushTransport }): Promise<void> {
	if (device.transport === "none") return;
	try {
		await SENDERS[device.transport].end?.(env, device);
	} catch (err) {
		console.error("ending push failed", device.transport, device.id, String(err));
	}
}

/**
 * The phone's user lost access to something: items still held for the phone are forgotten unless they are from one of
 * these containers. Throws when that failed, so that the change is reported as failed and gets repeated.
 */
export async function keepContainers(env: PushEnv, device: { id: string; transport: PushTransport }, containers: string[]): Promise<void> {
	if (device.transport === "none") return;
	const sender: PushSender = SENDERS[device.transport];
	await sender.keepContainers?.(env, device.id, containers);
}
