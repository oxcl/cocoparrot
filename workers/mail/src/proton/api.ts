// Thin Proton API client with transparent session refresh.
// Identity matters: Proton answers the web client's identity (web-mail appversion + browser UA) normally,
// but treats "unknown client" identities as suspicious (CAPTCHA loops, 2028 lockouts, bogus WrongPassword).
import type { Env } from "../types";
import { decryptString, encryptString, randomHex } from "@coco/worker-kit";

const BASE = "https://mail.proton.me/api";
const APPVERSION = "web-mail@5.0.99.0";
const UA = "Mozilla/5.0 (X11; Linux x86_64; rv:101.0) Gecko/20100101 Firefox/101.0";

export class PmError extends Error {
  constructor(public status: number, public code: number, msg: string, public details?: any) { super(msg); }
}

export interface PState { uid: string; at: string; rt: string; pass: string; keys: string[]; born?: number; n?: number; lastOk?: number }

export async function pmBinary(env: Env, id: number, path: string): Promise<Uint8Array> {
  let st = await loadState(env, id);
  for (let attempt = 0; ; attempt++) {
    const r = await fetch(BASE + path, { headers: { "x-pm-appversion": APPVERSION, "User-Agent": UA, "x-pm-uid": st.uid, Authorization: `Bearer ${st.at}` } });
    if (r.status === 401 && attempt === 0) {
      const stale = st;
      let p = refreshing.get(id);
      if (!p) { p = refresh(env, id, stale).finally(() => refreshing.delete(id)); refreshing.set(id, p); }
      st = await p;
      continue;
    }
    if (!r.ok) throw new PmError(r.status, 0, `proton ${path}: ${r.status}`);
    return new Uint8Array(await r.arrayBuffer());
  }
}

export async function pmRaw(path: string, o: { method?: string; json?: unknown; uid?: string; at?: string; hv?: string } = {}) {
  const h: Record<string, string> = { Accept: "application/vnd.protonmail.v1+json", "x-pm-appversion": APPVERSION, "User-Agent": UA };
  if (o.json !== undefined) h["Content-Type"] = "application/json";
  if (o.uid && o.at) { h["x-pm-uid"] = o.uid; h.Authorization = `Bearer ${o.at}`; }
  if (o.hv) { h["x-pm-human-verification-token"] = o.hv; h["x-pm-human-verification-token-type"] = "captcha"; }
  const r = await fetch(BASE + path, { method: o.method ?? (o.json !== undefined ? "POST" : "GET"), headers: h, body: o.json !== undefined ? JSON.stringify(o.json) : undefined });
  const text = await r.text();
  let body: any;
  try { body = JSON.parse(text); } catch { body = { Code: 0, Error: text.slice(0, 200) }; }
  return { status: r.status, body };
}

export async function loadState(env: Env, id: number): Promise<PState> {
  const row = await env.DB.prepare("SELECT proton_state FROM accounts WHERE id=?").bind(id).first<{ proton_state: string | null }>();
  if (!row?.proton_state) throw new Error("proton account has no session");
  return JSON.parse(await decryptString(env.TOKEN_ENC_KEY, row.proton_state));
}
export async function saveState(env: Env, id: number, st: PState) {
  await env.DB.prepare("UPDATE accounts SET proton_state=?, status='ok', last_error=NULL WHERE id=?").bind(await encryptString(env.TOKEN_ENC_KEY, JSON.stringify(st)), id).run();
}

const refreshing = new Map<number, Promise<PState>>();

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** Refresh tokens ROTATE: using one twice kills the session. Several isolates (cron, UI poll, image queue) can hit an expired
 *  access token at the same moment, so the refresh is single-flight ACROSS isolates via a lock row in D1. */
const refreshBody = (v: number, st: PState) => {
  const base = { ResponseType: "token", GrantType: "refresh_token", RefreshToken: st.rt };
  const state = randomHex(12);
  if (v === 1) return { ...base, UID: st.uid, RedirectURI: "http://protonmail.ch", State: state };
  if (v === 2) return { ...base, RedirectURI: "http://protonmail.ch" };
  if (v === 3) return { ...base, UID: st.uid, RedirectURI: "https://protonmail.com" };
  return { ...base, RedirectURI: "https://protonmail.com" };
};
export const REFRESH_VARIANT = 3; // UID in the body is REQUIRED (without it Proton answers 400 2001 "Invalid input" and the session dies at the first token expiry)

export async function refresh(env: Env, id: number, stale: PState, variant = REFRESH_VARIANT, probe = false): Promise<PState> {
  for (let i = 0; i < 15; i++) {
    const cur = await loadState(env, id);
    if (cur.rt !== stale.rt) return cur; // somebody already rotated it
    const now = Date.now();
    const claim = await env.DB.prepare("UPDATE accounts SET refresh_lock=? WHERE id=? AND (refresh_lock IS NULL OR refresh_lock<?)").bind(now, id, now - 20_000).run();
    if (!claim.meta.changes) { await sleep(800); continue; } // another isolate is refreshing: wait for its result
    try {
      const fresh = await loadState(env, id); // re-read under the lock
      if (fresh.rt !== stale.rt) return fresh;
      const { status, body } = await pmRaw("/auth/refresh", {
        method: "POST", uid: fresh.uid, json: refreshBody(variant, fresh),
      });
      if (body.Code !== 1000) {
        const again = await loadState(env, id);
        if (again.rt !== fresh.rt) return again;
        // everything we know about why, kept in last_error so it can be investigated later
        const diag = JSON.stringify({ at: new Date().toISOString(), status, code: body.Code, error: body.Error, details: body.Details, sessionAgeMin: fresh.born ? Math.round((Date.now() - fresh.born) / 60000) : null, refreshesBefore: fresh.n ?? null, minSinceLastOk: fresh.lastOk ? Math.round((Date.now() - fresh.lastOk) / 60000) : null });
        console.error("proton refresh rejected", id, diag);
        if (!probe && status >= 400 && status < 500 && status !== 429)
          await env.DB.prepare("UPDATE accounts SET status='needs_reconnect', last_error=? WHERE id=?").bind(`proton refresh: ${diag}`.slice(0, 600), id).run();
        throw new PmError(status, body.Code, `proton refresh failed: ${body.Error}`);
      }
      const next = { ...fresh, at: body.AccessToken, rt: body.RefreshToken, n: (fresh.n ?? 0) + 1, lastOk: Date.now() };
      await saveState(env, id, next);
      return next;
    } finally {
      await env.DB.prepare("UPDATE accounts SET refresh_lock=NULL WHERE id=?").bind(id).run().catch(() => {});
    }
  }
  throw new PmError(503, 0, "proton refresh busy, try again");
}

export async function pm<T = any>(env: Env, id: number, path: string, o: { method?: string; json?: unknown } = {}): Promise<T> {
  let st = await loadState(env, id);
  for (let attempt = 0; ; attempt++) {
    const { status, body } = await pmRaw(path, { ...o, uid: st.uid, at: st.at });
    if (status === 401 && attempt === 0) {
      const stale = st;
      let p = refreshing.get(id);
      if (!p) { p = refresh(env, id, stale).finally(() => refreshing.delete(id)); refreshing.set(id, p); }
      st = await p;
      continue;
    }
    if (body.Code !== 1000 && body.Code !== 1001) throw new PmError(status, body.Code, `proton ${path}: ${status} ${body.Code} ${String(body.Error ?? "").slice(0, 200)}`, body.Details);
    return body as T;
  }
}

/** multipart upload (attachments) with the same transparent session refresh */
export async function pmForm<T = any>(env: Env, id: number, path: string, form: FormData): Promise<T> {
  let st = await loadState(env, id);
  for (let attempt = 0; ; attempt++) {
    const r = await fetch(BASE + path, { method: "POST", body: form, headers: { Accept: "application/vnd.protonmail.v1+json", "x-pm-appversion": APPVERSION, "User-Agent": UA, "x-pm-uid": st.uid, Authorization: `Bearer ${st.at}` } });
    if (r.status === 401 && attempt === 0) {
      const stale = st;
      let p = refreshing.get(id);
      if (!p) { p = refresh(env, id, stale).finally(() => refreshing.delete(id)); refreshing.set(id, p); }
      st = await p;
      continue;
    }
    const body: any = await r.json().catch(() => ({ Code: 0, Error: "bad response" }));
    if (body.Code !== 1000 && body.Code !== 1001) throw new PmError(r.status, body.Code, `proton ${path}: ${r.status} ${body.Code} ${String(body.Error ?? "").slice(0, 200)}`);
    return body as T;
  }
}
