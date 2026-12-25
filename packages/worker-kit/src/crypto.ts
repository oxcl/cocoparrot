/**
 * Small WebCrypto helpers shared by the Coco workers: hashing, constant-time comparison, random tokens,
 * short-lived HMAC-signed tokens and AES-GCM string encryption.
 *
 * Wire formats are frozen (existing cookies, OAuth states and encrypted refresh tokens in D1 use them):
 *  - signed token: base64url(JSON payload incl. `exp` in unix seconds) "." base64url(HMAC-SHA256(secret, first part))
 *  - encrypted blob: base64(12-byte IV) "." base64(AES-256-GCM ciphertext+tag)
 */
import { base64, base64url, fromBase64, fromBase64url, hex, toBytes, utf8Decode, utf8Encode, type BytesLike } from "./encoding";

// ---------- hashing / comparison / randomness ----------

export async function sha256(data: BytesLike): Promise<Uint8Array<ArrayBuffer>> {
	return new Uint8Array(await crypto.subtle.digest("SHA-256", toBytes(data)));
}

/** SHA-256 as lower-case hex (how API keys and device tokens are stored). */
export async function sha256Hex(data: BytesLike): Promise<string> {
	return hex(await sha256(data));
}

/**
 * Constant-time equality for secrets of any length: both sides are hashed first, so the comparison never
 * short-circuits on length or content. Uses the Workers `crypto.subtle.timingSafeEqual` when present.
 */
export async function timingSafeEqual(a: BytesLike, b: BytesLike): Promise<boolean> {
	const [ha, hb] = await Promise.all([sha256(a), sha256(b)]);
	const subtle = crypto.subtle as SubtleCrypto & { timingSafeEqual?: (a: ArrayBufferView, b: ArrayBufferView) => boolean };
	if (typeof subtle.timingSafeEqual === "function") return subtle.timingSafeEqual(ha, hb);
	let diff = 0;
	for (let i = 0; i < ha.length; i++) diff |= ha[i] ^ hb[i];
	return diff === 0;
}

export function randomBytes(length: number): Uint8Array<ArrayBuffer> {
	return crypto.getRandomValues(new Uint8Array(length));
}

/** `bytes` random bytes as base64url (32 bytes → 43 chars). */
export function randomToken(bytes = 32): string {
	return base64url(randomBytes(bytes));
}

/** `bytes` random bytes as hex (12 bytes → 24 chars). */
export function randomHex(bytes: number): string {
	return hex(randomBytes(bytes));
}

// ---------- HMAC ----------

const hmacKeys = new Map<string, Promise<CryptoKey>>();
function hmacKey(secret: string): Promise<CryptoKey> {
	let key = hmacKeys.get(secret);
	if (!key) {
		key = crypto.subtle.importKey("raw", utf8Encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
		if (hmacKeys.size > 16) hmacKeys.clear();
		hmacKeys.set(secret, key);
	}
	return key;
}

export async function hmacSha256(secret: string, data: BytesLike): Promise<Uint8Array<ArrayBuffer>> {
	return new Uint8Array(await crypto.subtle.sign("HMAC", await hmacKey(secret), toBytes(data)));
}

/** Verifies an HMAC-SHA256 tag in constant time (WebCrypto verify). */
export async function hmacSha256Verify(secret: string, data: BytesLike, tag: BytesLike): Promise<boolean> {
	return crypto.subtle.verify("HMAC", await hmacKey(secret), toBytes(tag), toBytes(data));
}

const nowSec = () => Math.floor(Date.now() / 1000);

/** A tamper-proof, expiring token carrying `payload` (readable by anyone holding it; not encrypted). */
export async function signToken(secret: string, payload: Record<string, unknown>, ttlSec: number, now = nowSec()): Promise<string> {
	const body = base64url(JSON.stringify({ ...payload, exp: now + ttlSec }));
	return `${body}.${base64url(await hmacSha256(secret, body))}`;
}

/** The payload of a token made by {@link signToken}, or null when missing, forged, malformed or expired. */
export async function verifyToken<T = Record<string, unknown>>(
	secret: string,
	token: string | undefined | null,
	now = Date.now() / 1000,
): Promise<(T & { exp: number }) | null> {
	if (!token) return null;
	const [body, sig, extra] = token.split(".");
	if (!body || !sig || extra !== undefined) return null;
	try {
		if (!(await hmacSha256Verify(secret, body, fromBase64url(sig)))) return null;
		const payload = JSON.parse(utf8Decode(fromBase64url(body)));
		if (!payload || typeof payload.exp !== "number" || payload.exp < now) return null;
		return payload;
	} catch {
		return null;
	}
}

// ---------- AES-GCM ----------

async function aesKey(keyB64: string): Promise<CryptoKey> {
	const raw = fromBase64(keyB64);
	if (raw.length !== 32) throw new Error("AES key must be 32 bytes, base64 (openssl rand -base64 32)");
	return crypto.subtle.importKey("raw", raw, "AES-GCM", false, ["encrypt", "decrypt"]);
}

/** Encrypts a string with AES-256-GCM under a base64 32-byte key. Output: "<iv b64>.<ciphertext b64>". */
export async function encryptString(keyB64: string, plain: string): Promise<string> {
	const iv = randomBytes(12);
	const ct = await crypto.subtle.encrypt({ name: "AES-GCM", iv }, await aesKey(keyB64), utf8Encode(plain));
	return `${base64(iv)}.${base64(ct)}`;
}

/** Reverses {@link encryptString}. Throws when the key is wrong or the blob was altered. */
export async function decryptString(keyB64: string, blob: string): Promise<string> {
	const [iv, ct] = blob.split(".");
	if (!iv || !ct) throw new Error("not an encrypted blob");
	const pt = await crypto.subtle.decrypt({ name: "AES-GCM", iv: fromBase64(iv) }, await aesKey(keyB64), fromBase64(ct));
	return utf8Decode(pt);
}
