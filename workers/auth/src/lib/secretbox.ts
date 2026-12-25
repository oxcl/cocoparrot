// Encrypts small secrets at rest (TOTP seeds). The AES-256-GCM key is derived with HKDF from a PASSWORD_PEPPER
// secret, so no extra secret is needed and a leaked database alone does not reveal the seeds. The pepper id is kept
// next to the ciphertext so the pepper can be rotated. The user id is bound as associated data.
//   v1.<pepperId>.<iv base64url>.<ciphertext base64url>
import { b64url, unb64url, utf8 } from "./encoding";
import type { Pepper } from "./password";

async function boxKey(secret: string) {
	const ikm = await crypto.subtle.importKey("raw", utf8(secret), "HKDF", false, ["deriveKey"]);
	return crypto.subtle.deriveKey(
		{ name: "HKDF", hash: "SHA-256", salt: utf8("coco-auth"), info: utf8("totp-secret-v1") },
		ikm,
		{ name: "AES-GCM", length: 256 },
		false,
		["encrypt", "decrypt"],
	);
}

export async function seal(pepper: Pepper, plain: string, aad: string): Promise<string> {
	const iv = crypto.getRandomValues(new Uint8Array(12));
	const key = await boxKey(pepper.keys[pepper.current]);
	const ct = await crypto.subtle.encrypt({ name: "AES-GCM", iv, additionalData: utf8(aad) }, key, utf8(plain));
	return `v1.${pepper.current}.${b64url(iv)}.${b64url(ct)}`;
}

export async function open(pepper: Pepper, sealed: string, aad: string): Promise<string> {
	const [v, id, iv, ct] = sealed.split(".");
	const secret = pepper.keys[id];
	if (v !== "v1" || !secret) throw new Error("cannot open sealed value (unknown pepper id)");
	const key = await boxKey(secret);
	const pt = await crypto.subtle.decrypt({ name: "AES-GCM", iv: unb64url(iv), additionalData: utf8(aad) }, key, unb64url(ct));
	return new TextDecoder().decode(pt);
}
