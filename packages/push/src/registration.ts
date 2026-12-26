/**
 * What a phone says about how it wants its pushes: `{ transport, token? }` in the product's register call and in its
 * `PUT …/push`. The transports are the {@link SENDERS}, plus "none" (the phone only checks now and then by itself).
 */
import { HttpError } from "@coco/worker-kit";
import { SENDERS, type PushEnv, type SendingTransport } from "./senders";

export type PushTransport = SendingTransport | "none";

export interface PushRegistration {
	transport: PushTransport;
	/** Where to send, for a transport that needs an address (FCM's registration token, a Web Push address). */
	token: string | null;
}

const sending = (transport: string): transport is SendingTransport => Object.hasOwn(SENDERS, transport);

/** Checks a registration sent by a phone. Throws {@link HttpError} 400 saying what is wrong. */
export function parsePushRegistration(value: unknown): PushRegistration {
	if (!value || typeof value !== "object" || Array.isArray(value)) throw new HttpError(400, "push must be { transport, token? }");
	const { transport, token } = value as { transport?: unknown; token?: unknown };
	if (typeof transport !== "string" || (transport !== "none" && !sending(transport))) {
		throw new HttpError(400, `push.transport must be one of ${[...Object.keys(SENDERS), "none"].join(", ")}`);
	}
	const validToken = transport === "none" ? null : SENDERS[transport].validToken;
	if (!validToken) {
		if (token !== undefined) throw new HttpError(400, `push.token doesn't belong to "${transport}"`);
		return { transport, token: null };
	}
	if (typeof token !== "string" || !validToken(token)) throw new HttpError(400, `"${transport}" needs a valid push.token`);
	return { transport, token };
}

/** The transports this deployment can deliver through (the `pushTransports` a phone is told). */
export function supportedTransports(env: PushEnv): SendingTransport[] {
	return (Object.keys(SENDERS) as SendingTransport[]).filter((t) => SENDERS[t].available(env));
}

/** "none" always works: nothing has to be delivered. */
export function isSupported(env: PushEnv, transport: PushTransport): boolean {
	return transport === "none" || SENDERS[transport].available(env);
}

/**
 * The answer to a phone that asks for a transport this server can't deliver through (it has to choose another one):
 * 409 `push_unsupported`. Null when it can.
 */
export function refuseUnsupported(env: PushEnv, push: PushRegistration): Response | null {
	if (isSupported(env, push.transport)) return null;
	const body = { error: "push_unsupported", message: "This server can't send notifications that way", pushTransports: supportedTransports(env) };
	return Response.json(body, { status: 409 });
}
