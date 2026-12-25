// The public side: a message for one app on one phone, from that app's server (RFC 8030, as UnifiedPush uses it). What is
// in it is encrypted for the app (RFC 8291); here it is only handed on.
import { deliver, endPush, MAX_BODY } from "@coco/push";
import { base64url, HttpError } from "@coco/worker-kit";
import { APP, sender, type AppEnv } from "./lib";
import type { Phone } from "./phones";

/** What the standard lets a message weigh. */
const MAX_MESSAGE = 4096;
const MAX_TTL_SEC = 3 * 86_400;

const SIGNED_OUT = { kind: "notice", app: APP, notice: "signed-out", message: "Coco Push was signed out, so your apps get no notifications. Open it and sign in again." };

export async function receive(env: AppEnv, id: string, request: Request): Promise<Response> {
	if (Number(request.headers.get("content-length") ?? 0) > MAX_MESSAGE) throw new HttpError(413, "At most 4096 bytes");
	if (request.headers.get("content-encoding") !== "aes128gcm") throw new HttpError(415, "Only messages encrypted with aes128gcm");
	const phone = await env.DB.prepare(
		`SELECT p.id, p.session_id, p.push_transport, p.push_token, f.sealed_key FROM addresses a JOIN phones p ON p.id = a.phone_id
		 LEFT JOIN firebase f ON f.user_id = p.user_id AND p.push_transport = 'fcm' WHERE a.id = ?`,
	)
		.bind(id)
		.first<Phone & { sealed_key: string | null }>();
	if (!phone) throw new HttpError(404, "No such address");
	const body = await request.arrayBuffer();
	if (body.byteLength > (phone.push_transport === "fcm" ? MAX_BODY : MAX_MESSAGE)) throw new HttpError(413, "Too long for this phone");

	const via = await sender(env, phone.sealed_key);
	const target = { id: phone.id, sessionId: phone.session_id, transport: phone.push_transport, token: phone.push_token };
	const { sessionIds } = await env.AUTH.liveCredentials({ sessionIds: [phone.session_id] });
	if (!sessionIds.length) {
		// Of several messages at once only one says it.
		const { meta } = await env.DB.prepare("DELETE FROM phones WHERE id = ?").bind(phone.id).run();
		if (meta.changes) await deliver(via, [target], SIGNED_OUT);
		await endPush(via, target);
		throw new HttpError(410, "The phone is signed out");
	}

	const asked = Number(request.headers.get("ttl"));
	const ttl = Number.isFinite(asked) ? Math.min(MAX_TTL_SEC, Math.max(0, asked)) : MAX_TTL_SEC;
	let failed = phone.push_transport === "none";
	await deliver(via, [target], { kind: "web", to: id, body: base64url(body), expiresAt: String(Date.now() + ttl * 1000) }, (_, r) => {
		failed = !r.ok;
	});
	// Also when Google no longer knows the phone: it gets a new token there, and the app keeps its address.
	if (failed) throw new HttpError(503, "The phone can't be reached now");
	return new Response(null, { status: 201, headers: { ttl: String(ttl) } });
}
