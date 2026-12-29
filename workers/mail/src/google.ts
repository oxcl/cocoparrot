import { announce, needsReconnect } from "./hub";
import { cachedToken, storeToken } from "./tokencache";
import type { Env } from "./types";
import { decryptString, fromBase64url, utf8Decode } from "@coco/worker-kit";

const G = "https://www.googleapis.com/auth/";
// Deliberately broad: one consent now, so Drive/Calendar/etc. can be added to the app later without re-authorizing.
export const SCOPES = [
  "openid",
  "email",
  "profile",
  // Gmail: full access incl. permanent delete, plus filters/forwarding/delegation settings
  "https://mail.google.com/",
  G + "gmail.settings.basic",
  G + "gmail.settings.sharing",
  // Contacts
  G + "contacts",
  G + "contacts.other.readonly",
  // Drive and Workspace-style docs (Colab notebooks are Drive files)
  G + "drive",
  G + "documents",
  G + "spreadsheets",
  G + "presentations",
  G + "forms.body",
  G + "forms.responses.readonly",
  // Calendar, Tasks
  G + "calendar",
  G + "tasks",
  // YouTube, Photos (Google only allows app-created / append access now), Google Cloud APIs
  G + "youtube",
  G + "photoslibrary.appendonly",
  G + "cloud-platform",
];

export function authUrl(env: Env, state: string, loginHint?: string) {
  const p = new URLSearchParams({
    client_id: env.GOOGLE_CLIENT_ID,
    redirect_uri: `${env.BASE_URL}/auth/callback`,
    response_type: "code",
    scope: SCOPES.join(" "),
    access_type: "offline",
    prompt: "select_account consent", // chooser every time (so you can pick another Google account) + always return a refresh token
    include_granted_scopes: "true", // incremental authorization for scopes added later
    state,
  });
  if (loginHint) p.set("login_hint", loginHint);
  return `https://accounts.google.com/o/oauth2/v2/auth?${p}`;
}

export async function exchangeCode(env: Env, code: string) {
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    body: new URLSearchParams({
      code,
      client_id: env.GOOGLE_CLIENT_ID,
      client_secret: env.GOOGLE_CLIENT_SECRET,
      redirect_uri: `${env.BASE_URL}/auth/callback`,
      grant_type: "authorization_code",
    }),
  });
  if (!r.ok) throw new Error(`token exchange failed: ${r.status} ${await r.text()}`);
  return (await r.json()) as { access_token: string; refresh_token?: string; id_token: string; scope: string; expires_in: number };
}

/** Decode the id_token payload. It came straight from Google's token endpoint over TLS, so no signature check is needed. */
export function idTokenClaims(idToken: string): { email: string; email_verified?: boolean; sub: string } {
  return JSON.parse(utf8Decode(fromBase64url(idToken.split(".")[1])));
}

const accessCache = new Map<number, { token: string; exp: number }>();

export async function accessToken(env: Env, accountId: number): Promise<string> {
  const hit = accessCache.get(accountId);
  if (hit && hit.exp > Date.now() + 60_000) return hit.token;
  const shared = await cachedToken(env, accountId);
  if (shared) { accessCache.set(accountId, shared); return shared.token; }
  const row = await env.DB.prepare("SELECT refresh_token_enc FROM mail_accounts WHERE id=?").bind(accountId).first<{ refresh_token_enc: string }>();
  if (!row) throw new Error("unknown account");
  const refresh = await decryptString(env.TOKEN_ENC_KEY, row.refresh_token_enc);
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    body: new URLSearchParams({
      client_id: env.GOOGLE_CLIENT_ID,
      client_secret: env.GOOGLE_CLIENT_SECRET,
      refresh_token: refresh,
      grant_type: "refresh_token",
    }),
  });
  if (!r.ok) {
    const body = await r.text();
    // invalid_grant = Google revoked this one token (password change, manual revoke, ...). Flag only this account; nothing else is affected.
    if (body.includes("invalid_grant")) await needsReconnect(env, accountId, body.slice(0, 300));
    throw new Error(`refresh failed: ${r.status} ${body}`);
  }
  const j = (await r.json()) as { access_token: string; expires_in: number };
  const back = await env.DB.prepare("UPDATE mail_accounts SET status='ok', last_error=NULL WHERE id=? AND status!='ok'").bind(accountId).run();
  if (back.meta.changes) await announce(env, { type: "accounts" });
  const exp = Date.now() + j.expires_in * 1000;
  accessCache.set(accountId, { token: j.access_token, exp });
  await storeToken(env, accountId, j.access_token, exp).catch(() => {});
  return j.access_token;
}

export async function gmail<T = any>(env: Env, accountId: number, path: string, init: RequestInit & { json?: unknown } = {}): Promise<T> {
  const token = await accessToken(env, accountId);
  const headers = new Headers(init.headers);
  headers.set("Authorization", `Bearer ${token}`);
  let body = init.body;
  if (init.json !== undefined) {
    headers.set("Content-Type", "application/json");
    body = JSON.stringify(init.json);
  }
  const r = await fetch(`https://gmail.googleapis.com/gmail/v1/users/me/${path}`, { ...init, headers, body });
  if (!r.ok) {
    const err: any = new Error(`gmail ${path}: ${r.status} ${await r.text()}`);
    err.status = r.status;
    throw err;
  }
  return r.status === 204 ? (undefined as T) : ((await r.json()) as T);
}

export async function startWatch(env: Env, accountId: number) {
  const res = await gmail<{ historyId: string; expiration: string }>(env, accountId, "watch", {
    method: "POST",
    json: { topicName: env.PUBSUB_TOPIC },
  });
  await env.DB.prepare("UPDATE mail_accounts SET watch_expiration=?, history_id=COALESCE(history_id, ?) WHERE id=?")
    .bind(Number(res.expiration), res.historyId, accountId)
    .run();
  return res;
}
