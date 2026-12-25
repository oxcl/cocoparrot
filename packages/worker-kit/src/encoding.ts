/**
 * Byte/text encodings used by every Coco worker. All functions accept a string (encoded as UTF-8) or bytes.
 * The output formats are stable: tokens and blobs already stored in D1 or cookies depend on them.
 */

/** Anything that can be turned into bytes: a string (UTF-8), an ArrayBuffer or a typed-array view. */
export type BytesLike = string | ArrayBuffer | ArrayBufferView;

const encoder = new TextEncoder();
const decoder = new TextDecoder();

/** String → UTF-8 bytes; bytes → the same bytes as a Uint8Array (no copy for Uint8Array input). */
export function toBytes(data: BytesLike): Uint8Array<ArrayBuffer> {
	if (typeof data === "string") return encoder.encode(data) as Uint8Array<ArrayBuffer>;
	if (data instanceof Uint8Array) return data as Uint8Array<ArrayBuffer>;
	if (ArrayBuffer.isView(data)) return new Uint8Array(data.buffer as ArrayBuffer, data.byteOffset, data.byteLength);
	return new Uint8Array(data);
}

export const utf8Encode = (s: string): Uint8Array<ArrayBuffer> => encoder.encode(s) as Uint8Array<ArrayBuffer>;
export const utf8Decode = (b: ArrayBuffer | ArrayBufferView): string => decoder.decode(b);

/** Standard base64 with padding. Chunked, so large inputs (attachments) don't overflow the call stack. */
export function base64(data: BytesLike): string {
	const u = toBytes(data);
	let s = "";
	for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000));
	return btoa(s);
}

/** Decodes standard base64 (padding optional). Throws on invalid input. */
export function fromBase64(s: string): Uint8Array<ArrayBuffer> {
	const bin = atob(s);
	const out = new Uint8Array(bin.length);
	for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
	return out;
}

/** base64url (RFC 4648 §5) without padding: the JWT / URL-safe token form. */
export function base64url(data: BytesLike): string {
	return base64(data).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** Decodes base64url, with or without padding. Throws on invalid input. */
export function fromBase64url(s: string): Uint8Array<ArrayBuffer> {
	return fromBase64(s.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (s.length % 4)) % 4));
}

/** Lower-case hex. */
export function hex(data: BytesLike): string {
	return Array.from(toBytes(data), (b) => b.toString(16).padStart(2, "0")).join("");
}

/** PEM (e.g. "-----BEGIN PRIVATE KEY-----…") → DER bytes. */
export function pemToDer(pem: string): Uint8Array<ArrayBuffer> {
	return fromBase64(pem.replace(/-----[^-]+-----/g, "").replace(/\s+/g, ""));
}
