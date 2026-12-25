// RFC 6238 TOTP (SHA-1, 6 digits, 30-second steps) and RFC 4648 base32.
import { randomBytes } from "./encoding";

const ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
export const TOTP_PERIOD = 30;

export function base32Encode(bytes: Uint8Array): string {
	let bits = 0, value = 0, out = "";
	for (const b of bytes) {
		value = (value << 8) | b;
		bits += 8;
		while (bits >= 5) {
			out += ALPHABET[(value >>> (bits - 5)) & 31];
			bits -= 5;
		}
	}
	if (bits > 0) out += ALPHABET[(value << (5 - bits)) & 31];
	return out;
}

export function base32Decode(s: string): Uint8Array<ArrayBuffer> {
	const clean = s.toUpperCase().replace(/[\s=-]/g, "");
	const out: number[] = [];
	let bits = 0, value = 0;
	for (const ch of clean) {
		const i = ALPHABET.indexOf(ch);
		if (i < 0) throw new Error("bad base32");
		value = (value << 5) | i;
		bits += 5;
		if (bits >= 8) {
			out.push((value >>> (bits - 8)) & 255);
			bits -= 8;
		}
	}
	return new Uint8Array(out);
}

/** A new 160-bit secret, base32. */
export const newTotpSecret = () => base32Encode(randomBytes(20));

export const totpStep = (nowMs: number) => Math.floor(nowMs / 1000 / TOTP_PERIOD);

export async function totpCode(secretB32: string, step: number): Promise<string> {
	const key = await crypto.subtle.importKey("raw", base32Decode(secretB32), { name: "HMAC", hash: "SHA-1" }, false, ["sign"]);
	const counter = new Uint8Array(8);
	new DataView(counter.buffer).setBigUint64(0, BigInt(step));
	const mac = new Uint8Array(await crypto.subtle.sign("HMAC", key, counter));
	const offset = mac[19] & 0xf;
	const bin = ((mac[offset] & 0x7f) << 24) | (mac[offset + 1] << 16) | (mac[offset + 2] << 8) | mac[offset + 3];
	return String(bin % 1_000_000).padStart(6, "0");
}

/** The step (within ±1 of now) whose code equals `code`, or null. The caller must still reject reused steps. */
export async function matchTotp(secretB32: string, code: string, nowMs: number): Promise<number | null> {
	if (!/^\d{6}$/.test(code)) return null;
	const now = totpStep(nowMs);
	let found: number | null = null;
	for (const step of [now - 1, now, now + 1]) {
		// Check every candidate so timing doesn't depend on which one matched.
		if ((await totpCode(secretB32, step)) === code && found === null) found = step;
	}
	return found;
}

export function otpauthUri(secretB32: string, username: string, issuer = "Coco"): string {
	const label = encodeURIComponent(`${issuer}:${username}`);
	return `otpauth://totp/${label}?secret=${secretB32}&issuer=${encodeURIComponent(issuer)}&algorithm=SHA1&digits=6&period=${TOTP_PERIOD}`;
}
