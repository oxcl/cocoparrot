// Byte/string encodings and small crypto helpers shared by the whole worker.

const encoder = new TextEncoder();

export const utf8 = (s: string): Uint8Array<ArrayBuffer> => encoder.encode(s);

export function b64(data: ArrayBuffer | Uint8Array): string {
	const u = data instanceof Uint8Array ? data : new Uint8Array(data);
	let s = "";
	for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000));
	return btoa(s);
}

export function unb64(s: string): Uint8Array<ArrayBuffer> {
	const bin = atob(s);
	const out = new Uint8Array(bin.length);
	for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
	return out;
}

export const b64url = (data: ArrayBuffer | Uint8Array): string => b64(data).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");

export const unb64url = (s: string): Uint8Array<ArrayBuffer> =>
	unb64(s.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (s.length % 4)) % 4));

export const hex = (data: ArrayBuffer | Uint8Array): string =>
	Array.from(data instanceof Uint8Array ? data : new Uint8Array(data), (b) => b.toString(16).padStart(2, "0")).join("");

export const randomBytes = (n: number): Uint8Array<ArrayBuffer> => crypto.getRandomValues(new Uint8Array(n));

/** n random bytes, base64url. */
export const randomToken = (n = 32): string => b64url(randomBytes(n));

export async function sha256Hex(value: string): Promise<string> {
	return hex(await crypto.subtle.digest("SHA-256", utf8(value)));
}

export async function hmacSha256(key: Uint8Array<ArrayBuffer>, data: Uint8Array<ArrayBuffer>): Promise<Uint8Array<ArrayBuffer>> {
	const k = await crypto.subtle.importKey("raw", key, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
	return new Uint8Array(await crypto.subtle.sign("HMAC", k, data));
}

/** Constant-time comparison of two byte strings of any length. */
export function bytesEqual(a: Uint8Array, b: Uint8Array): boolean {
	if (a.length !== b.length) return false;
	return crypto.subtle.timingSafeEqual(a, b);
}

/** Constant-time string comparison (hashes first so lengths always match). */
export async function safeEqual(a: string, b: string): Promise<boolean> {
	const [ha, hb] = await Promise.all([crypto.subtle.digest("SHA-256", utf8(a)), crypto.subtle.digest("SHA-256", utf8(b))]);
	return crypto.subtle.timingSafeEqual(ha, hb);
}
