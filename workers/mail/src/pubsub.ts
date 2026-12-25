import type { Env } from "./types";
import { fromBase64url } from "@coco/worker-kit";

interface Jwk { kid: string; n: string; e: string; alg: string }
let jwksCache: { keys: Jwk[]; exp: number } | null = null;

async function jwks(): Promise<Jwk[]> {
  if (jwksCache && jwksCache.exp > Date.now()) return jwksCache.keys;
  const r = await fetch("https://www.googleapis.com/oauth2/v3/certs");
  const j = (await r.json()) as { keys: Jwk[] };
  jwksCache = { keys: j.keys, exp: Date.now() + 3600_000 };
  return j.keys;
}

/** Verify the OIDC bearer token Pub/Sub attaches to push requests. */
export async function verifyPushJwt(env: Env, authHeader: string | null): Promise<boolean> {
  const token = authHeader?.replace(/^Bearer /i, "");
  const parts = token?.split(".");
  if (!token || parts?.length !== 3) return false;
  const dec = new TextDecoder();
  const header = JSON.parse(dec.decode(fromBase64url(parts[0])));
  const claims = JSON.parse(dec.decode(fromBase64url(parts[1])));
  if (header.alg !== "RS256") return false;
  const jwk = (await jwks()).find((k) => k.kid === header.kid);
  if (!jwk) return false;
  const key = await crypto.subtle.importKey("jwk", jwk as any, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
  const ok = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, fromBase64url(parts[2]), new TextEncoder().encode(`${parts[0]}.${parts[1]}`));
  if (!ok) return false;
  const now = Date.now() / 1000;
  return (
    ["https://accounts.google.com", "accounts.google.com"].includes(claims.iss) &&
    claims.aud === env.PUBSUB_AUDIENCE &&
    claims.exp > now &&
    claims.email_verified === true &&
    claims.email === env.PUBSUB_SA_EMAIL
  );
}
