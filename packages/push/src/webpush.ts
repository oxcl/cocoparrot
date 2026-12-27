/**
 * Web Push (RFC 8030) with its message encryption (RFC 8291): what UnifiedPush apps such as Coco and ntfy receive.
 * The app that receives for the phone sees neither the text nor which of its fields changed, only that something came.
 */
import { fromBase64url, toBytes, utf8Encode, type BytesLike } from "@coco/worker-kit";

/** Where one app on one phone is reached, as the phone sends it (a JSON string in `push.token`). */
export interface WebPushAddress {
	endpoint: string;
	/** The app's public key (P-256, uncompressed) and its shared secret, base64url. */
	p256dh: string;
	auth: string;
}

/**
 * The most an encrypted message may weigh. The standard allows 4096 bytes, but Coco may have to hand it on inside a
 * message of Google's, which carries 4096 bytes of text: this many, in base64url.
 */
export const MAX_BODY = 2900;
/** What encryption adds: salt, record size, our public key, the end mark and the tag. */
const OVERHEAD = 16 + 4 + 1 + 65 + 1 + 16;

export function parseWebPushAddress(token: string): WebPushAddress | null {
	try {
		if (token.length > 2000) return null;
		const { endpoint, p256dh, auth } = JSON.parse(token) as Record<string, unknown>;
		if (typeof endpoint !== "string" || typeof p256dh !== "string" || typeof auth !== "string") return null;
		if (!isPublic(new URL(endpoint))) return null;
		const key = fromBase64url(p256dh);
		if (key.length !== 65 || key[0] !== 4 || fromBase64url(auth).length !== 16) return null;
		return { endpoint, p256dh, auth };
	} catch {
		return null;
	}
}

/** A name on the internet, over https; this machine itself only for local development (out of a worker's reach when deployed). */
function isPublic(url: URL): boolean {
	if (url.username || url.password) return false;
	if (url.protocol === "http:") return url.hostname === "localhost";
	return url.protocol === "https:" && url.hostname.includes(".") && !/^[\d.]+$/.test(url.hostname) && !url.hostname.startsWith("[");
}

export const concat = (...parts: BytesLike[]) => {
	const all = parts.map(toBytes);
	const out = new Uint8Array(all.reduce((n, p) => n + p.length, 0));
	let at = 0;
	for (const p of all) {
		out.set(p, at);
		at += p.length;
	}
	return out;
};

export async function hkdf(salt: BytesLike, key: BytesLike, info: BytesLike, bytes: number): Promise<Uint8Array<ArrayBuffer>> {
	const ikm = await crypto.subtle.importKey("raw", toBytes(key), "HKDF", false, ["deriveBits"]);
	return new Uint8Array(await crypto.subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt: toBytes(salt), info: toBytes(info) }, ikm, bytes * 8));
}

/** One message in the content encoding `aes128gcm`. `fixed` is for the example of the RFC. */
export async function encrypt(plain: BytesLike, to: { p256dh: string; auth: string }, fixed?: { keys: CryptoKeyPair; salt: BytesLike }): Promise<Uint8Array<ArrayBuffer>> {
	const curve = { name: "ECDH", namedCurve: "P-256" };
	const keys = fixed?.keys ?? ((await crypto.subtle.generateKey(curve, true, ["deriveBits"])) as CryptoKeyPair);
	const salt = toBytes(fixed?.salt ?? crypto.getRandomValues(new Uint8Array(16)));
	const theirs = fromBase64url(to.p256dh);
	const ours = new Uint8Array((await crypto.subtle.exportKey("raw", keys.publicKey)) as ArrayBuffer);
	const shared = await crypto.subtle.deriveBits({ name: "ECDH", public: await crypto.subtle.importKey("raw", theirs, curve, false, []) } as unknown as SubtleCryptoDeriveKeyAlgorithm, keys.privateKey, 256);
	const secret = await hkdf(fromBase64url(to.auth), shared, concat("WebPush: info\0", theirs, ours), 32);
	const key = await crypto.subtle.importKey("raw", await hkdf(salt, secret, "Content-Encoding: aes128gcm\0", 16), "AES-GCM", false, ["encrypt"]);
	const iv = await hkdf(salt, secret, "Content-Encoding: nonce\0", 12);
	const sealed = await crypto.subtle.encrypt({ name: "AES-GCM", iv }, key, concat(plain, new Uint8Array([2])));
	// Record size 4096, then the length of our public key and the key itself.
	return concat(salt, new Uint8Array([0, 0, 16, 0, 65]), ours, sealed);
}

async function deflate(text: string): Promise<Uint8Array<ArrayBuffer>> {
	const packed = new Blob([utf8Encode(text)]).stream().pipeThrough(new CompressionStream("deflate-raw"));
	return new Uint8Array(await new Response(packed).arrayBuffer());
}

/** The data message as JSON, deflated. A text that makes it too long is cut: the app reads the whole one from its server. */
export async function packData(data: Record<string, string>): Promise<Uint8Array<ArrayBuffer>> {
	for (let d = data; ; ) {
		const packed = await deflate(JSON.stringify(d));
		if (packed.length + OVERHEAD <= MAX_BODY) return packed;
		const text = [...(d.snippet ?? "")];
		if (text.length < 20) throw new Error("the message is too long to push");
		d = { ...d, snippet: `${text.slice(0, Math.floor(text.length * 0.7)).join("")}…` };
	}
}

/** How long a push service keeps a message for a phone that is away. */
const TTL_SEC = 3 * 86_400;

/** Sends one data message; the push service's answer. */
export async function sendWebPush(to: WebPushAddress, data: Record<string, string>): Promise<Response> {
	const ttl = data.expiresAt ? Math.floor((Number(data.expiresAt) - Date.now()) / 1000) : TTL_SEC;
	const sync = data.kind === "sync";
	return fetch(to.endpoint, {
		method: "POST",
		headers: {
			"content-type": "application/octet-stream",
			"content-encoding": "aes128gcm",
			ttl: String(Math.min(TTL_SEC, Math.max(0, ttl))),
			urgency: "high",
			// "Something changed, refresh": of several that wait, the last one says it all.
			...(sync ? { topic: "sync" } : {}),
		},
		body: await encrypt(await packData(data), to),
		redirect: "manual",
		signal: AbortSignal.timeout(10_000),
	});
}
