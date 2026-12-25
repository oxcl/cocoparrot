// EdDSA (Ed25519) JSON Web Tokens for access tokens, and the JWKS that publishes the verification keys.
import { b64url, unb64url, utf8 } from "./encoding";

export interface AccessClaims {
	iss: string;
	sub: string; // user id
	sid: string; // session id
	usr: string; // username
	knd: "owner" | "member" | "agent";
	app: string;
	iat: number;
	exp: number;
	jti: string;
}

export interface SigningKey {
	kid: string;
	privateKey: CryptoKey;
	publicKey: CryptoKey;
	publicJwk: JsonWebKey & { kid: string; alg: "EdDSA"; use: "sig" };
}

export interface KeyRing {
	active: SigningKey;
	byKid: Map<string, SigningKey>;
	jwks: { keys: SigningKey["publicJwk"][] };
}

type PrivateJwk = JsonWebKey & { kid?: string };

const ED25519 = { name: "Ed25519" } as const;

/** AUTH_SIGNING_KEYS = JSON array of Ed25519 private JWKs with "kid". The first one signs; every one verifies. */
export async function loadKeyRing(raw: string | undefined): Promise<KeyRing> {
	let jwks: PrivateJwk[];
	try {
		jwks = JSON.parse(raw ?? "");
	} catch {
		throw new Error("AUTH_SIGNING_KEYS is missing or not JSON");
	}
	if (!Array.isArray(jwks) || jwks.length === 0) throw new Error("AUTH_SIGNING_KEYS must be a non-empty JSON array");
	const keys: SigningKey[] = [];
	for (const jwk of jwks) {
		if (jwk.kty !== "OKP" || jwk.crv !== "Ed25519" || !jwk.d || !jwk.x || !jwk.kid) {
			throw new Error("AUTH_SIGNING_KEYS: every key must be an Ed25519 private JWK (kty OKP, crv Ed25519, d, x, kid)");
		}
		const { kid } = jwk;
		const privateKey = await crypto.subtle.importKey("jwk", { kty: "OKP", crv: "Ed25519", d: jwk.d, x: jwk.x }, ED25519, false, ["sign"]);
		const publicJwk = { kty: "OKP", crv: "Ed25519", x: jwk.x, kid, alg: "EdDSA" as const, use: "sig" as const };
		const publicKey = await crypto.subtle.importKey("jwk", { kty: "OKP", crv: "Ed25519", x: jwk.x }, ED25519, false, ["verify"]);
		keys.push({ kid, privateKey, publicKey, publicJwk });
	}
	return { active: keys[0], byKid: new Map(keys.map((k) => [k.kid, k])), jwks: { keys: keys.map((k) => k.publicJwk) } };
}

const encodeJson = (v: unknown) => b64url(utf8(JSON.stringify(v)));

export async function signJwt(key: SigningKey, claims: AccessClaims): Promise<string> {
	const header = encodeJson({ alg: "EdDSA", typ: "JWT", kid: key.kid });
	const body = encodeJson(claims);
	const sig = await crypto.subtle.sign(ED25519, key.privateKey, utf8(`${header}.${body}`));
	return `${header}.${body}.${b64url(sig)}`;
}

/** Returns the claims of a valid, unexpired token issued by `issuer`, or null. */
export async function verifyJwt(ring: KeyRing, token: string, issuer: string, nowSec: number): Promise<AccessClaims | null> {
	const parts = token.split(".");
	if (parts.length !== 3 || token.length > 4096) return null;
	try {
		const header = JSON.parse(new TextDecoder().decode(unb64url(parts[0])));
		if (header.alg !== "EdDSA" || typeof header.kid !== "string") return null;
		const key = ring.byKid.get(header.kid);
		if (!key) return null;
		const ok = await crypto.subtle.verify(ED25519, key.publicKey, unb64url(parts[2]), utf8(`${parts[0]}.${parts[1]}`));
		if (!ok) return null;
		const claims = JSON.parse(new TextDecoder().decode(unb64url(parts[1]))) as AccessClaims;
		if (claims.iss !== issuer || typeof claims.exp !== "number" || claims.exp <= nowSec) return null;
		if (typeof claims.sub !== "string" || typeof claims.sid !== "string") return null;
		return claims;
	} catch {
		return null;
	}
}
