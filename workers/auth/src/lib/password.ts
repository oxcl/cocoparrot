// Password hashing, verification and the password policy.
//
// Stored format (PHC-style, versioned by algorithm id, version and parameters):
//   $argon2id$v=19$m=19456,t=2,p=1,pep=<pepperId>$<salt, base64 no padding>$<tag, base64 no padding>
// The argon2id input is HMAC-SHA256(pepper[pepperId], utf8(password)), so a stolen database alone cannot be
// brute-forced. A hash whose algorithm, parameters or pepper id differ from the current ones is re-hashed after
// the next successful sign-in.
import { argon2id } from "./argon2";
import { COMMON_PASSWORDS } from "./common-passwords";
import { b64, bytesEqual, hmacSha256, randomBytes, unb64, utf8 } from "./encoding";
import { AuthFailure } from "../errors";

/** OWASP's minimum argon2id configuration (19 MiB, 2 passes, 1 lane). */
export const ARGON2_PARAMS = { m: 19456, t: 2, p: 1 } as const;
const TAG_LENGTH = 32;
const SALT_LENGTH = 16;

export const PASSWORD_MIN = 12;
export const PASSWORD_MAX = 256;

export interface Pepper {
	current: string;
	keys: Record<string, string>;
}

/** PASSWORD_PEPPER = {"current":"<id>","keys":{"<id>":"<secret>", ...}}. Old ids stay listed until no hash uses them. */
export function parsePepper(raw: string | undefined): Pepper {
	let parsed: unknown;
	try {
		parsed = JSON.parse(raw ?? "");
	} catch {
		throw new Error("PASSWORD_PEPPER is missing or not JSON");
	}
	const p = parsed as Pepper;
	if (!p || typeof p.current !== "string" || typeof p.keys !== "object" || typeof p.keys[p.current] !== "string") {
		throw new Error('PASSWORD_PEPPER must look like {"current":"p1","keys":{"p1":"<secret>"}}');
	}
	for (const [id, secret] of Object.entries(p.keys)) {
		if (!/^[a-zA-Z0-9_-]{1,32}$/.test(id)) throw new Error(`PASSWORD_PEPPER: bad id ${id}`);
		if (typeof secret !== "string" || secret.length < 16) throw new Error(`PASSWORD_PEPPER: secret ${id} is shorter than 16 characters`);
	}
	return p;
}

async function peppered(pepper: Pepper, id: string, password: string): Promise<Uint8Array<ArrayBuffer> | null> {
	const secret = pepper.keys[id];
	if (!secret) return null;
	return hmacSha256(utf8(secret), utf8(password.normalize("NFC")));
}

async function argon(input: Uint8Array, salt: Uint8Array, params: { m: number; t: number; p: number }): Promise<Uint8Array> {
	const compute = await argon2id();
	return compute({ password: input, salt, parallelism: params.p, passes: params.t, memorySize: params.m, tagLength: TAG_LENGTH });
}

const noPad = (s: string) => s.replace(/=+$/, "");

export async function hashPassword(pepper: Pepper, password: string): Promise<string> {
	const salt = randomBytes(SALT_LENGTH);
	const input = (await peppered(pepper, pepper.current, password))!;
	const tag = await argon(input, salt, ARGON2_PARAMS);
	const { m, t, p } = ARGON2_PARAMS;
	return `$argon2id$v=19$m=${m},t=${t},p=${p},pep=${pepper.current}$${noPad(b64(salt))}$${noPad(b64(tag))}`;
}

const padB64 = (s: string) => s + "=".repeat((4 - (s.length % 4)) % 4);

export interface VerifyResult {
	ok: boolean;
	/** The hash is valid but its argon2 parameters or pepper id are outdated: store a fresh hash. */
	needsRehash: boolean;
}

/** Checks a password against a stored hash. Never throws on malformed input. */
export async function verifyPassword(pepper: Pepper, password: string, stored: string): Promise<VerifyResult> {
	const fail = { ok: false, needsRehash: false };
	try {
		const parts = stored.split("$");
		if (parts[1] !== "argon2id" || parts.length !== 6 || parts[2] !== "v=19") return fail;
		const params = Object.fromEntries(parts[3].split(",").map((kv) => kv.split("=") as [string, string]));
		const m = Number(params.m), t = Number(params.t), p = Number(params.p);
		if (![m, t, p].every((n) => Number.isInteger(n) && n > 0) || m > 262144 || t > 10 || p > 4) return fail;
		const input = await peppered(pepper, params.pep, password);
		if (!input) return fail; // pepper id no longer configured
		const expected = unb64(padB64(parts[5]));
		const tag = await argon(input, unb64(padB64(parts[4])), { m, t, p });
		const ok = bytesEqual(tag, expected);
		const outdated = m !== ARGON2_PARAMS.m || t !== ARGON2_PARAMS.t || p !== ARGON2_PARAMS.p || params.pep !== pepper.current;
		return { ok, needsRehash: ok && outdated };
	} catch {
		return fail;
	}
}

/** Spends the same work as verifying a current hash, for unknown users and accounts that can't sign in. */
export async function burnPasswordTime(pepper: Pepper, password: string): Promise<void> {
	const input = (await peppered(pepper, pepper.current, password))!;
	await argon(input, DUMMY_SALT, ARGON2_PARAMS);
}
const DUMMY_SALT = utf8("coco-auth-dummy!");

/** Throws 400 weak_password when the password breaks the policy. */
export function checkPasswordPolicy(password: unknown, username: string): asserts password is string {
	const weak = (message: string) => new AuthFailure(400, "weak_password", message);
	if (typeof password !== "string") throw weak("Password is required.");
	const length = [...password].length;
	if (length < PASSWORD_MIN) throw weak(`Use at least ${PASSWORD_MIN} characters.`);
	if (length > PASSWORD_MAX) throw weak(`Use at most ${PASSWORD_MAX} characters.`);
	const lower = password.toLowerCase();
	if (COMMON_PASSWORDS.has(lower)) throw weak("This password is too common.");
	if (new Set(lower).size < 5) throw weak("Use more different characters.");
	if (username && lower.includes(username.toLowerCase())) throw weak("The password must not contain the username.");
}

/** A random password for members created without one (shown once). ~119 bits. */
export function generatePassword(): string {
	const alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
	const out: string[] = [];
	// Rejection sampling keeps every character equally likely.
	while (out.length < 22) {
		for (const b of randomBytes(32)) {
			if (b < 256 - (256 % alphabet.length) && out.length < 22) out.push(alphabet[b % alphabet.length]);
		}
	}
	return out.join("");
}

