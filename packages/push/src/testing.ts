/** For the tests of products: phones reached through UnifiedPush, and what is sent to them. */
import { base64url, fromBase64url, toBytes, utf8Decode } from "@coco/worker-kit";
import { vi } from "vitest";
import { concat, hkdf } from "./webpush";

/** The keys every such phone has: those of the example in RFC 8291, appendix A. */
const PHONE = {
	p256dh: "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4",
	auth: "BTBZMqHH6r4Tts7J_aSIgg",
	private: "q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94",
};
const SERVICE = "https://push.example.org/";

/** The address of a phone, as it registers it: `push: { transport: "unified", token }`. One named "busy-…" can't be reached now, one named "gone-…" never again. */
export const pushToken = (name: string = crypto.randomUUID()) => JSON.stringify({ endpoint: SERVICE + name, p256dh: PHONE.p256dh, auth: PHONE.auth });

async function open(body: Uint8Array<ArrayBuffer>): Promise<Record<string, string>> {
	const curve = { name: "ECDH", namedCurve: "P-256" };
	const pub = fromBase64url(PHONE.p256dh);
	const jwk = { kty: "EC", crv: "P-256", x: base64url(pub.slice(1, 33)), y: base64url(pub.slice(33)), d: PHONE.private };
	const [salt, theirs, sealed] = [body.slice(0, 16), body.slice(21, 86), body.slice(86)];
	const shared = await crypto.subtle.deriveBits(
		{ name: "ECDH", public: await crypto.subtle.importKey("raw", theirs, curve, false, []) } as unknown as SubtleCryptoDeriveKeyAlgorithm,
		await crypto.subtle.importKey("jwk", jwk, curve, false, ["deriveBits"]),
		256,
	);
	const secret = await hkdf(fromBase64url(PHONE.auth), shared, concat("WebPush: info\0", pub, theirs), 32);
	const key = await crypto.subtle.importKey("raw", await hkdf(salt, secret, "Content-Encoding: aes128gcm\0", 16), "AES-GCM", false, ["decrypt"]);
	const plain = new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: await hkdf(salt, secret, "Content-Encoding: nonce\0", 12) }, key, sealed));
	const packed = new Blob([plain.slice(0, plain.lastIndexOf(2))]).stream().pipeThrough(new DecompressionStream("deflate-raw"));
	return JSON.parse(utf8Decode(await new Response(packed).arrayBuffer()));
}

/** Records the data messages sent to phones with a {@link pushToken}, opened as the phone would. With `fail` none gets through. */
export async function capturePushes<T>(fn: (pushes: { token: string; data: Record<string, string> }[], control: { fail: boolean }) => Promise<T>): Promise<T> {
	const pushes: { token: string; data: Record<string, string> }[] = [];
	const control = { fail: false };
	const realFetch = globalThis.fetch;
	const spy = vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
		const url = input instanceof Request ? input.url : String(input);
		if (!url.startsWith(SERVICE)) return realFetch(input, init);
		const name = url.slice(SERVICE.length);
		if (control.fail || name.startsWith("busy-")) return new Response(null, { status: 503 });
		if (name.startsWith("gone-")) return new Response(null, { status: 410 });
		pushes.push({ token: pushToken(name), data: await open(toBytes(init!.body as Uint8Array)) });
		return new Response(null, { status: 201 });
	});
	try {
		return await fn(pushes, control);
	} finally {
		spy.mockRestore();
	}
}
