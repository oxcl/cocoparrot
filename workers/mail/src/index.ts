import { Hono, type Context } from "hono";
import { getCookie, setCookie, deleteCookie } from "hono/cookie";
import type { Env } from "./types";
import { base64, clampLimit, cocoSecureHeaders, decryptString, encryptString, jsonErrorHandler, noStore, randomToken, signToken, timingSafeEqual, verifyToken } from "@coco/worker-kit";
import { agenticSearchRoute, translateRoutes, voiceRoutes } from "@coco/ai-sdk";
import { ACCENTS, webAssets } from "@coco/web-ui";
import { cocoAuth, csrfAllowed, isAuthError, isMfaChallenge, webCompleteMfa, webLogin, webLogout, type AuthError, type Identity, type PublicUser, type WebLoginResult } from "@coco/auth-sdk";
import { authUrl, exchangeCode, idTokenClaims } from "./google";
import { msAuthUrl, msExchangeCode, msProfile, msConfigured, msFetchOne } from "./microsoft";
import * as P from "./providers";
import { imapConnect } from "./imap/connect";
import { refresh as refreshProton, loadState } from "./proton/api";
import { protonLogin } from "./proton/login";
import { verifyPushJwt } from "./pubsub";
import { listRows } from "./rows";
import { APP, SCOPES, needs, allowedAccount, accountClause, unreadExpr, principalFor, loadPerson, PERSON_COLS, type AppVars, type PersonRow, type Principal } from "./keys";
import { prefetchHtml, renderHtml, processQueue } from "./images";
import { group, searchRoute, sidebar, view } from "@coco/items";

import { announce } from "./hub";
export { Hub } from "./hub";
import { countDrafts, draftsApi, forgetOldDrafts, sendDue } from "./drafts";
export { Outbox } from "./drafts";
import { contacts } from "./people";
import { replyTo } from "./addresses";
export { MailAccounts } from "./calendar-rpc";
export { PushHub } from "@coco/push";
import { deviceApi } from "./device";
import { dropUserPush, trimPush } from "./push";
import { notices } from "./storage";
import { searchAdapter, initialLoad } from "./search";
import { inviteOf, inviteRoutes } from "./invite";
import { parseUnsubscribe, handleDeliveryEvents, deliveryInfo } from "./domain";
import { receive as receiveDomainMail } from "./domain";

const app = new Hono<{ Bindings: Env; Variables: AppVars }>();

// Never serve anything over plain HTTP: send browsers (and Microsoft/Google redirects) straight to HTTPS.
app.use("*", async (c, next) => {
  const u = new URL(c.req.url);
  if (u.protocol === "http:" && c.env.BASE_URL.startsWith("https://") && !["localhost", "127.0.0.1"].includes(u.hostname)) { u.protocol = "https:"; return c.redirect(u.toString(), 301); }
  await next();
});

// The files every Coco web page loads (/coco.css in mail's orange, /coco.js, /icon.svg, /parrot.svg); the pages themselves are public/.
app.route("/", webAssets(ACCENTS.orange, "mail"));

const esc = (x: string) => x.replace(/[&<>"']/g, (ch) => `&#${ch.charCodeAt(0)};`);
const secure = (env: Env) => env.BASE_URL.startsWith("https://");

// The web UI and the Android app show these messages (provider errors such as "token revoked"), so they stay exposed.
app.onError(jsonErrorHandler({ exposeInternalErrors: true }));

// Security headers + no-store on everything the Worker answers itself (not /img: the sandboxed mail iframe loads those
// from an opaque origin, so they keep their own headers; not /ws: a WebSocket upgrade).
for (const path of ["/api/*", "/auth/*"]) app.use(path, cocoSecureHeaders(), noStore());

// ---------- signing in: Coco Auth (one Coco account for every app), through this origin's own routes ----------
// The browser never sees a token: webLogin sets HttpOnly cookies (coco_at / coco_rt). Coco Auth throttles failed sign-ins
// per IP and username and never says whether a username exists. These routes take JSON from this origin only.
const signInRoute = (c: any) => (csrfAllowed(c) && (c.req.header("Content-Type") ?? "").toLowerCase().startsWith("application/json") ? null : c.json({ error: "expected a JSON request from this site" }, 403));
const signInReply = (c: any, r: WebLoginResult) => {
  if (isMfaChallenge(r)) return c.json(r);
  if (!isAuthError(r)) return c.json({ ok: true, user: { username: r.user.username, kind: r.user.kind } });
  const message: Record<string, string> = {
    invalid_credentials: "wrong username or password", rate_limited: `too many attempts, try again in ${Math.ceil((r.retryAfter ?? 60) / 60)} minute(s)`,
    app_not_allowed: "this account may not use Coco Mail", mfa_enrollment_required: "turn on two-step verification in the Coco Auth console first",
    invalid_code: "wrong code", mfa_expired: "that took too long, sign in again",
  };
  return c.json({ error: message[r.error] ?? r.message ?? r.error, code: r.error, ...(r.retryAfter ? { retryAfter: r.retryAfter } : {}) }, r.status);
};

// The apps ask this before they take a server address someone typed in.
app.get("/health", (c) => c.json({ ok: true }));

app.use("/auth/status", cocoAuth({ app: APP, optional: true }));
app.get("/auth/status", (c) => c.json({ loggedIn: !!c.get("identity") }));

app.post("/auth/login", async (c) => {
  const bad = signInRoute(c); if (bad) return bad;
  const b = await c.req.json<{ username?: unknown; password?: unknown }>().catch(() => ({} as { username?: unknown; password?: unknown }));
  return signInReply(c, await webLogin(c, { username: String(b.username ?? "").trim(), password: String(b.password ?? ""), app: APP }));
});

app.post("/auth/login/mfa", async (c) => {
  const bad = signInRoute(c); if (bad) return bad;
  const b = await c.req.json<{ mfaToken?: unknown; code?: unknown }>().catch(() => ({} as { mfaToken?: unknown; code?: unknown }));
  return signInReply(c, await webCompleteMfa(c, { mfaToken: String(b.mfaToken ?? ""), code: String(b.code ?? "") }));
});

app.post("/auth/logout", async (c) => {
  if (!csrfAllowed(c)) return c.json({ error: "expected a request from this site" }, 403);
  await webLogout(c);
  return c.json({ ok: true });
});

// ---------- connecting Gmail accounts (must already be logged in to Cocomail) ----------
/** Who started an OAuth flow: the Coco Auth user id, and their people row unless they are the owner. Carried inside the signed
 *  state, so the callback needs no session cookie (the app's browser tab has none). Re-checked at the callback. */
type Who = { a: number; p?: number };
const whoOf = (identity: Identity, p: Principal): Who => (p.kind === "owner" ? { a: identity.userId } : { a: identity.userId, p: p.personId });
const deep = (q: string) => `cocomail://connected?${q}`;

/** Single-use, 5-minute ticket that lets the app open a connect URL in a Custom Tab without our session cookie. */
async function issueTicket(env: Env, who: Who, provider: string, lite: boolean, hint?: string) {
  const jti = randomToken(16);
  return signToken(env.SESSION_SECRET, { t: "connect", jti, who, provider, lite, hint }, 300);
}
async function consumeTicket(env: Env, ticket: string, provider: string) {
  const t = await verifyToken<{ t: string; jti: string; who: Who; provider: string; lite: boolean; hint?: string; exp: number }>(env.SESSION_SECRET, ticket);
  if (!t || t.t !== "connect" || t.provider !== provider) return null;
  await env.DB.prepare("DELETE FROM mail_connect_tickets WHERE exp<?").bind(Math.floor(Date.now() / 1000)).run();
  try { await env.DB.prepare("INSERT INTO mail_connect_tickets (jti,exp) VALUES (?,?)").bind(t.jti, t.exp).run(); } catch { return null; } // already used
  return t;
}
/** Resolve the identity for a connect request: a ticket (app) or the web's Coco Auth cookies (anyone with the connect permission). */
async function connectWho(c: any, provider: string): Promise<{ who: Who; app: boolean; lite: boolean; hint?: string } | null> {
  const ticket = c.req.query("ticket");
  if (ticket) { const t = await consumeTicket(c.env, ticket, provider); return t ? { who: t.who, app: true, lite: !!t.lite, hint: t.hint } : null; }
  const identity = c.get("identity") as Identity | undefined;
  if (!identity) return null;
  const p = await principalFor(c.env, identity);
  return p.scopes.has("connect") ? { who: whoOf(identity, p), app: false, lite: c.req.query("lite") === "1", hint: c.req.query("hint") } : null;
}
/** May the user who started this flow still connect accounts? (Still enabled with mail in Coco Auth; owner or a grant with connect.) */
async function whoMayConnect(env: Env, who: Who): Promise<PersonRow | "owner" | null> {
  if (!Number.isInteger(who?.a)) return null;
  const [u] = await env.AUTH.getUsers([who.a]);
  if (!u || u.disabled || !u.apps.includes(APP)) return null;
  if (u.kind === "owner") return "owner";
  const person = who.p ? await loadPerson(env, who.p) : null;
  if (!person || person.auth_user_id !== who.a) return null;
  const scopes: unknown = JSON.parse(person.scopes);
  return Array.isArray(scopes) && scopes.includes("connect") ? person : null;
}
async function beginOAuth(c: any, who: Who, app: boolean) {
  const state = await signToken(c.env.SESSION_SECRET, { n: randomToken(12), who, app }, 600);
  setCookie(c, "oauth_state", state, { httpOnly: true, secure: secure(c.env), sameSite: "Lax", path: "/auth", maxAge: 600 });
  return state;
}
/** Callback preamble: verifies the signed state against the browser's oauth_state cookie. Returns the decoded state, or a Response to send. */
async function endOAuth(c: any, providerName: string): Promise<{ who: Who; app: boolean } | Response> {
  const state = c.req.query("state");
  const st = await verifyToken<{ who: Who; app?: boolean }>(c.env.SESSION_SECRET, state);
  const app = !!st?.app;
  const fail = (msg: string, html?: string) => (app ? c.redirect(deep(`status=error&message=${encodeURIComponent(msg)}`)) : html ? c.html(html, 400) : c.text(msg, 400));
  const err = c.req.query("error");
  if (err) {
    const d = c.req.query("error_description") ?? "";
    const web = providerName === "Microsoft"
      ? `<meta name=viewport content="width=device-width"><body style="font:16px system-ui;max-width:34em;margin:2em auto;padding:0 1em"><p>Microsoft returned an error: <b>${esc(err)}</b><br><small>${esc(d)}</small></p><p>If you pressed Cancel/No, just <a href="/auth/microsoft/connect">try again</a> and accept. If this is a school or work account, its admin may block broad permissions: <a href="/auth/microsoft/connect?lite=1">connect with mail-only permissions</a>.</p>`
      : undefined;
    return fail(`${providerName} returned an error: ${err}${d ? " - " + d : ""}`, web);
  }
  if (!st?.who || state !== getCookie(c, "oauth_state")) return fail("bad state");
  deleteCookie(c, "oauth_state", { path: "/auth" });
  if (!(await whoMayConnect(c.env, st.who))) return fail("this login may not connect accounts");
  return { who: st.who, app };
}
/** Whoever connects an account gets access to it (people limited to a list of accounts get the new one added). */
async function grantAccess(env: Env, p: { personId?: number; accounts: number[] | null }, accountId: number) {
  if (!p.personId || !p.accounts || p.accounts.includes(accountId)) return;
  await env.DB.prepare("UPDATE mail_people SET accounts=? WHERE id=?").bind(JSON.stringify([...p.accounts, accountId]), p.personId).run();
}
const grantWho = async (env: Env, who: Who, accountId: number) => {
  if (!who.p) return;
  const person = await loadPerson(env, who.p);
  const accounts: unknown = person?.accounts ? JSON.parse(person.accounts) : null;
  if (person && Array.isArray(accounts)) await grantAccess(env, { personId: person.id, accounts: accounts.map(Number) }, accountId);
};
for (const path of ["/auth/google/connect", "/auth/microsoft/connect"]) app.use(path, cocoAuth({ app: APP, optional: true }));
const done = (c: any, app: boolean, email: string) => (app ? c.redirect(deep(`status=ok&email=${encodeURIComponent(email)}`)) : c.redirect("/"));

app.get("/auth/google/connect", async (c) => {
  const r = await connectWho(c, "google");
  if (!r) return c.req.query("ticket") ? c.text("This link expired or was already used. Start again from the app.", 400) : c.redirect("/login.html");
  return c.redirect(authUrl(c.env, await beginOAuth(c, r.who, r.app), r.hint));
});

app.get("/auth/callback", async (c) => {
  const e = await endOAuth(c, "Google");
  if (e instanceof Response) return e;
  const fail = (msg: string) => (e.app ? c.redirect(deep(`status=error&message=${encodeURIComponent(msg)}`)) : c.text(msg, 400));
  try {
    const tok = await exchangeCode(c.env, c.req.query("code") ?? "");
    const email = idTokenClaims(tok.id_token).email.toLowerCase();
    if (!tok.refresh_token) return fail("Google did not return a refresh token. Revoke the app at myaccount.google.com/permissions and retry.");
    const enc = await encryptString(c.env.TOKEN_ENC_KEY, tok.refresh_token);
    await c.env.DB.prepare(
      `INSERT INTO mail_accounts (email, refresh_token_enc, scopes) VALUES (?,?,?)
       ON CONFLICT(email) DO UPDATE SET refresh_token_enc=excluded.refresh_token_enc, scopes=excluded.scopes, status='ok', last_error=NULL`,
    ).bind(email, enc, tok.scope).run();
    const acc = await c.env.DB.prepare("SELECT id FROM mail_accounts WHERE email=?").bind(email).first<{ id: number }>();
    await grantWho(c.env, e.who, acc!.id);
    c.executionCtx.waitUntil(
      (async () => {
        await P.sync(c.env, acc!.id);
        if (await P.canWatch(c.env, acc!.id)) await P.watch(c.env, acc!.id);
        await announce(c.env, { type: "accounts" });
      })().catch((er) => console.error("post-connect setup failed", er)),
    );
    return done(c, e.app, email);
  } catch (er) { console.error("google connect failed", er); return fail(String((er as Error).message ?? er).slice(0, 200)); }
});

// ---------- connecting Microsoft accounts ----------
app.get("/auth/microsoft/connect", async (c) => {
  if (!msConfigured(c.env)) return c.text("Microsoft is not configured yet (MS_CLIENT_ID / MS_CLIENT_SECRET).", 501);
  const r = await connectWho(c, "microsoft");
  if (!r) return c.req.query("ticket") ? c.text("This link expired or was already used. Start again from the app.", 400) : c.redirect("/login.html");
  return c.redirect(msAuthUrl(c.env, await beginOAuth(c, r.who, r.app), r.hint, r.lite));
});

app.get("/auth/microsoft/callback", async (c) => {
  const e = await endOAuth(c, "Microsoft");
  if (e instanceof Response) return e;
  const fail = (msg: string) => (e.app ? c.redirect(deep(`status=error&message=${encodeURIComponent(msg)}`)) : c.text(msg, 400));
  try {
    const tok = await msExchangeCode(c.env, c.req.query("code") ?? "");
    if (!tok.refresh_token) return fail("Microsoft did not return a refresh token (offline_access missing?).");
    const { email } = await msProfile(tok.access_token);
    const enc = await encryptString(c.env.TOKEN_ENC_KEY, tok.refresh_token);
    await c.env.DB.prepare(
      `INSERT INTO mail_accounts (email, refresh_token_enc, scopes, provider) VALUES (?,?,?,'microsoft')
       ON CONFLICT(email) DO UPDATE SET refresh_token_enc=excluded.refresh_token_enc, scopes=excluded.scopes, status='ok', last_error=NULL`,
    ).bind(email, enc, tok.scope).run();
    const acc = await c.env.DB.prepare("SELECT id FROM mail_accounts WHERE email=?").bind(email).first<{ id: number }>();
    await grantWho(c.env, e.who, acc!.id);
    c.executionCtx.waitUntil((async () => {
      await P.sync(c.env, acc!.id);
      await P.watch(c.env, acc!.id);
      await announce(c.env, { type: "accounts" });
    })().catch((er) => console.error("post-connect setup failed (microsoft)", er)));
    return done(c, e.app, email);
  } catch (er) { console.error("microsoft connect failed", er); return fail(String((er as Error).message ?? er).slice(0, 200)); }
});

/** Graph change notifications. No session: authenticated by the per-subscription clientState secret. */
app.post("/ms/notify", async (c) => {
  const vt = c.req.query("validationToken"); // subscription handshake: echo it back as plain text within 10 seconds
  if (vt) return c.text(vt, 200);
  const body = await c.req.json<{ value?: { subscriptionId: string; clientState?: string; changeType: string; resourceData?: { id: string } }[] }>();
  const touched = new Set<number>();
  const work: Promise<unknown>[] = [];
  for (const n of body.value ?? []) {
    const acc = await c.env.DB.prepare("SELECT id, client_state FROM mail_accounts WHERE subscription_id=?").bind(n.subscriptionId).first<{ id: number; client_state: string | null }>();
    if (!acc?.client_state || !(await timingSafeEqual(n.clientState ?? "", acc.client_state))) continue; // unknown or forged: ignore
    const msgId = n.resourceData?.id;
    if (!msgId) continue;
    touched.add(acc.id);
    work.push(n.changeType === "deleted"
      ? c.env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(acc.id, msgId).run()
      : msFetchOne(c.env, acc.id, msgId));
  }
  // Graph wants a 2xx within ~3s; do the work after responding
  c.executionCtx.waitUntil(Promise.all(work).then(() => Promise.all([...touched].map((id) => announce(c.env, { type: "mailbox", accountId: id })))).then(() => processQueue(c.env))
    .catch((e) => console.error("ms notify failed", e)));
  return c.body(null, 202);
});

// ---------- Pub/Sub push (no session; authenticated by Google's OIDC token) ----------
app.post("/pubsub", async (c) => {
  if (!(await verifyPushJwt(c.env, c.req.header("Authorization") ?? null))) return c.text("unauthorized", 401);
  const body = await c.req.json<{ message?: { data?: string } }>();
  if (!body.message?.data) return c.body(null, 204);
  const { emailAddress } = JSON.parse(atob(body.message.data)) as { emailAddress: string; historyId: string };
  const acc = await c.env.DB.prepare("SELECT id FROM mail_accounts WHERE email=?").bind(emailAddress.toLowerCase()).first<{ id: number }>();
  if (!acc) return c.body(null, 204); // ack events for accounts we no longer track
  const r = await P.sync(c.env, acc.id); // throws -> 500 -> Pub/Sub retries
  if (r.changed || r.deleted) await announce(c.env, { type: "mailbox", accountId: acc.id, ...r });
  c.executionCtx.waitUntil(processQueue(c.env).catch((e) => console.error("prefetch queue", e))); // fetch the new mail's images now, at delivery
  return c.body(null, 204);
});

// ---------- prefetched images: signed, short-lived links (the sandboxed email iframe cannot send our cookie) ----------
app.get("/img/:t", async (c) => {
  const t = await verifyToken<{ k: string; m: string }>(c.env.SESSION_SECRET, c.req.param("t"));
  if (!t || !t.k.startsWith("img/")) return c.text("gone", 404);
  const o = await c.env.IMAGES.get(t.k);
  if (!o) return c.text("not found", 404);
  return new Response(o.body, { headers: { "Content-Type": t.m, "X-Content-Type-Options": "nosniff", "Content-Security-Policy": "sandbox; default-src 'none'; style-src 'unsafe-inline'", "Cache-Control": "private, max-age=86400" } });
});

/** Permission check for everyone but the owner (people and their API keys). Returns an error Response, or null when allowed. */
const enforce = async (c: any, who: Principal): Promise<Response | null> => {
    const n = needs(c.req.method, c.req.path);
    if (!n || (n.login && who.kind === "key")) return c.json({ error: "this endpoint is not available to this login or key" }, 403);
    if (n.scope && !who.scopes.has(n.scope)) return c.json({ error: `this login/key lacks the '${n.scope}' permission` }, 403);
    if (c.req.path === "/ws" && who.accounts !== null) return c.json({ error: "live events are only available to keys that cover all accounts" }, 403);
    const acct = n.acct === "path" ? Number(c.req.path.match(/^\/api\/(?:messages|accounts)\/(\d+)/)?.[1])
      : n.acct === "query" ? Number(c.req.query("account"))
      : n.acct === "body" ? Number(((await c.req.raw.clone().json().catch(() => ({}))) as any).account) : undefined;
    if (acct !== undefined && !allowedAccount(who, acct)) return c.json({ error: "this key has no access to that account" }, 403);
  return null;
};

// ---------- everything below needs a Coco Auth identity ----------
// Bearer access token (the Android app) or ck_ API key (agents), or the web's cookies; sessions must be opened for mail.
// Cookie-authenticated writes need JSON or a same-origin signal (CSRF, checked by cocoAuth). Permissions are read fresh
// on every request, so the owner's edits take effect at once.
const requireAuth = cocoAuth({ app: APP });
const requireSession = async (c: any, next: any) => {
  const identity = c.get("identity") as Identity;
  const p = await principalFor(c.env, identity);
  if (p.kind !== "owner") {
    const denied = await enforce(c, p);
    if (denied) return denied;
  }
  c.set("owner", identity.username);
  c.set("p", p);
  touchDevices(c, identity);
  await next();
};
/** Push devices remember when their session was last used (at most hourly): long-unused ones get no pushes. */
function touchDevices(c: any, identity: Identity) {
  const now = Date.now();
  if (identity.via !== "session" || !identity.sessionId) return;
  c.executionCtx.waitUntil(c.env.DB.prepare("UPDATE mail_devices SET last_seen=? WHERE session_id=? AND auth_user_id=? AND last_seen<?")
    .bind(now, identity.sessionId, identity.userId, now - 3600_000).run().catch((e: unknown) => console.error("device touch failed", e)));
}
app.use("/api/*", requireAuth, requireSession);
// Translation through Coco AI (cached server-side, docs/ai/API.md). For logins that may read mail; `needs` refuses scoped keys.
app.route("/api/translate", translateRoutes());
app.route("/api/transcribe", voiceRoutes());
app.use("/ws", requireAuth, requireSession);
// The phone's push registration, its push socket and its own check for new mail.
app.route("/api/device", deviceApi);
// What people write, until it is sent.
app.route("/api/drafts", draftsApi);

app.get("/ws", (c) => c.env.HUB.get(c.env.HUB.idFromName("main")).fetch(c.req.raw));

// Proton login is a small state machine driven by the UI: password -> (CAPTCHA) -> (2FA) -> connected.
/** The app asks for a link it can open in a Custom Tab (the tab has no session cookie; the ticket stands in for it). */
app.post("/api/connect/start", async (c) => {
  const b = await c.req.json<{ provider?: string; lite?: boolean; hint?: string }>();
  if (b.provider !== "google" && b.provider !== "microsoft") return c.json({ error: "provider must be google or microsoft" }, 400);
  const p = c.get("p");
  if (p.kind === "key") return c.json({ error: "API keys cannot start a connect flow; use a login" }, 403);
  const who = whoOf(c.get("identity"), p);
  const ticket = await issueTicket(c.env, who, b.provider, !!b.lite, b.hint?.slice(0, 200));
  return c.json({ url: `${c.env.BASE_URL}/auth/${b.provider}/connect?ticket=${encodeURIComponent(ticket)}`, expiresInSec: 300 });
});

app.post("/api/proton/login", async (c) => {
  const b = await c.req.json<{ email?: string; password?: string; id?: string; code?: string }>();
  const r = await protonLogin(c.env, c.executionCtx, b, async (id) => {
    await P.sync(c.env, id);
    await announce(c.env, { type: "accounts" });
  });
  if (r.status === "ok") await grantAccess(c.env, c.get("p"), r.accountId);
  return c.json(r);
});

app.post("/api/imap/connect", async (c) => {
  const r = await imapConnect(c.env, await c.req.json(), async (id) => { await P.sync(c.env, id); await announce(c.env, { type: "accounts" }); }, c.executionCtx);
  if (r.status === "ok") await grantAccess(c.env, c.get("p"), r.accountId);
  return c.json(r);
});

// ---------- tiers: the address decides; a message can be moved ----------
/** The importance scale, most to least important. Ids are stable; names are for display. */
const TIER_DEFS: { id: string; name: string }[] = [
  { id: "urgent", name: "Urgent" }, { id: "important", name: "Important" }, { id: "normal", name: "Normal" },
  { id: "updates", name: "Updates" }, { id: "noise", name: "Noise" }, { id: "disposable", name: "Disposable" },
];
const TIERS = TIER_DEFS.map((t) => t.id);
const EFF = "COALESCE(m.tier, a.tier)";
const NOT_ARCHIVE = `m.labels NOT LIKE '%"INBOX"%' AND m.labels NOT LIKE '%"SENT"%' AND m.labels NOT LIKE '%"DRAFT"%' AND m.labels NOT LIKE '%"SPAM"%' AND m.labels NOT LIKE '%"TRASH"%'`;
const NOT_JUNK = `m.labels NOT LIKE '%"SPAM"%' AND m.labels NOT LIKE '%"TRASH"%'`;
const ARCHIVE = `(m.labels LIKE '%"ARCHIVE"%' OR (a.provider='google' AND ${NOT_ARCHIVE}))`; // Gmail's archive is "no Inbox label"

/** The sidebar, described by the server so clients don't hard-code it. Render groups in order, views in order.
 *  A view's `id` is what you pass to GET /api/inbox?view=. `tiers` is the list a "move to…" menu offers. */
app.get("/api/views", async (c) => {
  const [n, drafts] = await Promise.all([unreadCounts(c.env, c.get("p")), countDrafts(c.env, c.get("identity").userId)]);
  return c.json(sidebar([
    group("attention", "", [view("inbox", "Inbox", n.inbox), view("unread", "Unread", n.anywhere), view("STARRED", "Starred", n.starred),
      view("all", "All mail"), view("archive", "Archive")]),
    group("importance", "Importance", TIER_DEFS.map((t) => view(t.id, t.name, n.tiers.get(t.id) ?? 0, { tier: true }))),
    group("mailbox", "Mailbox", [view("SENT", "Sent"), view("DRAFT", "Drafts", drafts), view("SPAM", "Spam"), view("TRASH", "Trash")]),
  ], { tiers: TIER_DEFS }));
});

/** Unread mail from the caller's point of view: in the inboxes (also by tier), starred, and anywhere but spam and trash. */
async function unreadCounts(env: Env, p: Principal) {
  // People's counts are kept by the database (migration 0024). An agent's own are counted: its unread mail starts with its grant.
  const counts = p.perspective === "agent" && p.personId
    ? `(SELECT m.account_id, COALESCE(m.tier,'') AS tier, SUM(m.labels LIKE '%"INBOX"%') AS inbox, SUM(m.labels LIKE '%"STARRED"%') AS starred, SUM(${NOT_JUNK}) AS anywhere
       FROM mail_messages m WHERE m.internal_date>=${Number(p.since)} AND ${unreadExpr(p)}=1 GROUP BY 1, 2)`
    : "mail_unread_counts";
  const { results } = await env.DB.prepare(
    `SELECT COALESCE(NULLIF(n.tier,''), a.tier) AS tier, SUM(n.inbox) AS inbox, SUM(n.starred) AS starred, SUM(n.anywhere) AS anywhere
     FROM ${counts} n JOIN mail_accounts a ON a.id=n.account_id WHERE 1=1${accountClause(p, "n.account_id")} GROUP BY 1`).all<{ tier: string; inbox: number; starred: number; anywhere: number }>();
  const sum = (k: "inbox" | "starred" | "anywhere") => results.reduce((n, r) => n + r[k], 0);
  return { inbox: sum("inbox"), starred: sum("starred"), anywhere: sum("anywhere"), tiers: new Map(results.map((r) => [r.tier, r.inbox])) };
}

/** One list across every account. view = a tier id, "inbox" (unread inbox mail, from the caller's point of view), "unread" (unread mail anywhere
 *  but spam/trash), "all" (everything except spam/trash), "archive", or a folder label (STARRED, SENT, DRAFT, SPAM, TRASH...). See GET /api/views. */
app.get("/api/inbox", async (c) => {
  const p = c.get("p");
  const view = c.req.query("view") ?? "";
  const isTier = TIERS.includes(view), special = ["all", "inbox", "unread", "archive"].includes(view);
  if (!isTier && !special && !/^[A-Z_]{3,20}$/.test(view)) return c.json({ error: "bad view" }, 400);
  const before = Number(c.req.query("before") ?? Number.MAX_SAFE_INTEGER);
  const limit = clampLimit(c.req.query("limit"), 30, 50);
  const U = unreadExpr(p);
  const INB = `m.labels LIKE '%"INBOX"%'`;
  const where = isTier ? `${INB} AND ${EFF}=?` : view === "inbox" ? `${INB} AND ${U}=1 AND ?=?` : view === "unread" ? `${NOT_JUNK} AND ${U}=1 AND ?=?` : view === "all" ? `${NOT_JUNK} AND ?=?`
    : view === "archive" ? `${ARCHIVE} AND ?=?` : `m.labels LIKE ?`;
  const binds = isTier ? [view] : special ? [1, 1] : [`%"${view}"%`];
  const { results } = await c.env.DB.prepare(
    `SELECT m.account_id,a.email AS account_email,m.id,m.thread_id,m.internal_date,m.subject,m.from_addr,m.to_addr,m.snippet,m.delivery,${U} AS unread,${EFF} AS tier,m.labels
     FROM mail_messages m CROSS JOIN mail_accounts a ON a.id=m.account_id -- in this order: newest first, until the page is full
     WHERE ${where}${accountClause(p, "m.account_id")} AND m.internal_date<? ORDER BY m.internal_date DESC LIMIT ?`).bind(...binds, before, limit).all();
  return c.json({ items: await listRows(c.env, results as any[]), hasMore: results.length >= limit });
});

/** Search, the shared contract (docs/SHARED.md §3): ?q=&tier=index|upstream&cursor=&limit=&container=<account id>.
 *  index = everything synced (FTS); upstream = every account's provider search in parallel, hits stored in D1. */
app.get("/api/search", searchRoute(searchAdapter));
/** Agentic search (docs/ai/API.md): { q, tz?, people?, container? } → NDJSON. For logins that may read mail; `needs` refuses scoped keys. */
app.post("/api/search/agent", agenticSearchRoute(searchAdapter));

app.post("/api/accounts/:id/tier", async (c) => {
  const { tier } = await c.req.json<{ tier: string }>();
  if (!TIERS.includes(tier)) return c.json({ error: "bad tier" }, 400);
  await c.env.DB.prepare("UPDATE mail_accounts SET tier=? WHERE id=?").bind(tier, Number(c.req.param("id"))).run();
  c.executionCtx.waitUntil(announce(c.env, { type: "accounts" }));
  return c.json({ ok: true });
});

/** Announced beside the answer, which doesn't wait for it. */
const mailboxChanged = (c: Context<{ Bindings: Env; Variables: AppVars }>, accountId: number) => c.executionCtx.waitUntil(announce(c.env, { type: "mailbox", accountId }));

/** tier: one of TIERS, or null to go back to the address's own tier. */
app.post("/api/messages/:account/:id/tier", async (c) => {
  const { tier } = await c.req.json<{ tier: string | null }>();
  if (tier !== null && !TIERS.includes(tier)) return c.json({ error: "bad tier" }, 400);
  await c.env.DB.prepare("UPDATE mail_messages SET tier=? WHERE account_id=? AND id=?").bind(tier, Number(c.req.param("account")), c.req.param("id")).run();
  mailboxChanged(c, Number(c.req.param("account")));
  return c.json({ ok: true });
});

app.get("/api/me", (c) => { const p = c.get("p"); return c.json({ owner: c.get("owner"), kind: p.kind, name: p.name, scopes: [...p.scopes], accounts: p.accounts, perspective: p.perspective }); });

app.get("/api/accounts", async (c) => {
  const p = c.get("p");
  const { results } = await c.env.DB.prepare(`SELECT id,email,watch_expiration,status,provider,tier FROM mail_accounts WHERE 1=1${accountClause(p, "id")} ORDER BY id`).all();
  return c.json(results);
});

/** The account's own folders / labels / categories, as its provider names them. */
app.get("/api/accounts/:id/folders", async (c) => c.json({ folders: await P.folders(c.env, Number(c.req.param("id"))) }));

/** One page of a native folder, newest first. Paging is by opaque `cursor` (pass back `next`). Same item shape as the other lists. */
app.get("/api/accounts/:id/folders/:fid/messages", async (c) => {
  const acct = Number(c.req.param("id")), limit = clampLimit(c.req.query("limit"), 30, 30);
  const page = await P.folderPage(c.env, acct, c.req.param("fid"), c.req.query("cursor") || null, limit);
  if (!page.ids.length) return c.json({ items: [], next: null, hasMore: false });
  const { results } = await c.env.DB.prepare(
    `SELECT m.id,m.thread_id,m.internal_date,m.subject,m.from_addr,m.to_addr,m.snippet,m.delivery,${unreadExpr(c.get("p"))} AS unread,m.labels FROM mail_messages m
     WHERE m.account_id=? AND m.id IN (${page.ids.map(() => "?").join(",")})`).bind(acct, ...page.ids).all<any>();
  const order = new Map(page.ids.map((id, i) => [id, i]));
  results.sort((a, b) => order.get(a.id)! - order.get(b.id)!); // keep the provider's order
  return c.json({ items: await listRows(c.env, results), next: page.next, hasMore: !!page.next });
});

app.get("/api/messages", async (c) => {
  const account = Number(c.req.query("account"));
  const label = c.req.query("label") ?? "INBOX";
  const before = Number(c.req.query("before") ?? Number.MAX_SAFE_INTEGER);
  const limit = clampLimit(c.req.query("limit"), 30, 30); // <=30 keeps a backfill under the free plan's 50-subrequest cap
  if (!/^[A-Z_a-z0-9-]+$/.test(label)) return c.json({ error: "bad label" }, 400);
  const query = () =>
    c.env.DB.prepare(
      `SELECT m.id,m.thread_id,m.internal_date,m.subject,m.from_addr,m.to_addr,m.snippet,m.delivery,${unreadExpr(c.get("p"))} AS unread,m.labels FROM mail_messages m
       WHERE m.account_id=? AND m.labels LIKE ? AND m.internal_date<? ORDER BY m.internal_date DESC LIMIT ?`,
    ).bind(account, `%"${label}"%`, before, limit).all<{ internal_date: number }>();
  let { results } = await query();
  if (results.length < limit && before !== Number.MAX_SAFE_INTEGER) {
    // local copy ran out while scrolling: fetch the next older page from Gmail, then re-read
    const oldest = results.length ? results[results.length - 1].internal_date : before;
    if ((await P.backfill(c.env, account, label, oldest, limit - results.length)) > 0) ({ results } = await query());
  }
  return c.json({ items: await listRows(c.env, results), hasMore: results.length >= limit });
});

app.get("/api/messages/:account/:id/attachments/:att", async (c) => {
  const a = await P.getAttachment(c.env, Number(c.req.param("account")), c.req.param("id"), c.req.param("att"));
  // Served from our own origin: never let the browser render it (html/svg/xml could run script) -> force download + sandbox
  const safeType = /html|svg|xml|javascript/i.test(a.mimeType) ? "application/octet-stream" : a.mimeType;
  const name = a.filename.replace(/[\r\n"\\]/g, "_");
  return new Response(a.bytes, { headers: {
    "Content-Type": safeType, "X-Content-Type-Options": "nosniff", "Content-Security-Policy": "sandbox",
    "Content-Disposition": `attachment; filename="${name.replace(/[^\x20-\x7e]/g, "_")}"; filename*=UTF-8''${encodeURIComponent(a.filename)}`,
    "Cache-Control": "private, no-store",
  } });
});

app.get("/api/messages/:account/:id", async (c) => {
  const acct = Number(c.req.param("account")), id = c.req.param("id");
  const m: any = await P.readMessage(c.env, acct, id);
  const invite = inviteOf(c.env, c.get("identity").userId, acct, id, { calendar: m.calendar, attachments: m.attachments ?? [] }); // beside the images
  if (m.html) {
    // inline (cid:) images -> data: URIs, only those the HTML actually references
    const cids = new Map<string, string>();
    let budget = 4_000_000;
    const want = ((m.inline ?? []) as { cid: string; attachmentId: string; mimeType: string; size: number }[]).filter((i) => {
      if (!/^image\/(png|jpe?g|gif|webp|bmp)$/i.test(i.mimeType) || i.size > 1_500_000 || budget < i.size) return false;
      if (!m.html.toLowerCase().includes("cid:" + i.cid.toLowerCase())) return false;
      budget -= i.size; return true;
    });
    await Promise.all(want.map(async (i) => {
      try {
        const a = await P.getAttachment(c.env, acct, id, i.attachmentId);
        cids.set(i.cid.toLowerCase(), `data:${i.mimeType.toLowerCase()};base64,${base64(a.bytes)}`);
      } catch (e) { console.error("inline image failed", e); }
    }));
    await prefetchHtml(c.env, acct, id, m.html, 2000).catch((e) => console.error("prefetch on open failed", e)); // no-op when already done at delivery
    m.html = await renderHtml(c.env, acct, id, m.html, cids);
    m.attachments = (m.attachments ?? []).filter((a: any) => !(m.inline ?? []).some((i: any) => i.attachmentId === a.attachmentId && cids.has(i.cid.toLowerCase())));
  }
  delete m.inline;
  m.invite = await invite;
  delete m.calendar;
  m.delivery = await deliveryInfo(c.env, acct, id); // { status, recipients:[…] } for mail sent from domain accounts, else null
  m.unsubscribe = parseUnsubscribe(m.listUnsubscribe, m.listUnsubscribePost); // { https?, mailto?, oneClick } or null
  delete m.listUnsubscribe; delete m.listUnsubscribePost;
  // Who an answer goes to: { to, all: { to, cc } | null }.
  const { results: accounts } = await c.env.DB.prepare("SELECT id,email FROM mail_accounts").all<{ id: number; email: string }>();
  m.reply = replyTo(m, accounts.find((a) => a.id === acct)?.email ?? "", accounts.map((a) => a.email));
  delete m.replyTo;
  // domain accounts: which of your addresses this arrived at (the SMTP recipient, not the To header) and its state, so a client can offer "disable this address"
  const al = await c.env.DB.prepare(
    `SELECT al.address,al.enabled,al.tier,al.count FROM mail_messages m JOIN mail_aliases al ON al.account_id=m.account_id AND al.address=m.to_addr WHERE m.account_id=? AND m.id=?`).bind(acct, id).first<any>();
  if (al) m.alias = { address: al.address, enabled: !!al.enabled, tier: al.tier, count: al.count };
  const pr = c.get("p");
  if (pr.perspective === "agent") { // the provider's UNREAD flag is the human's; show this agent's own state
    const u = await c.env.DB.prepare(`SELECT ${unreadExpr(pr)} AS u FROM mail_messages m WHERE m.account_id=? AND m.id=?`).bind(acct, id).first<{ u: number }>();
    m.labels = (m.labels ?? []).filter((l: string) => l !== "UNREAD").concat(u?.u ? ["UNREAD"] : []);
  }
  return c.json(m);
});

inviteRoutes(app);

/** The conversation a message belongs to, oldest first, in the shape of the lists: all but spam, trash and drafts, and always the message itself. */
app.get("/api/messages/:account/:id/thread", async (c) => {
  const acct = Number(c.req.param("account")), id = c.req.param("id");
  const row = await c.env.DB.prepare("SELECT thread_id FROM mail_messages WHERE account_id=? AND id=?").bind(acct, id).first<{ thread_id: string }>();
  if (!row) return c.json({ items: [] });
  // The provider knows of mail that was never listed here. If it doesn't answer, there is what we have.
  await Promise.race([P.loadThread(c.env, acct, row.thread_id), new Promise((_, no) => setTimeout(() => no(new Error("timeout")), 6000))]).catch((e) => console.error("conversation", acct, String(e)));
  const { results } = await c.env.DB.prepare(
    `SELECT m.account_id,a.email AS account_email,m.id,m.thread_id,m.internal_date,m.subject,m.from_addr,m.to_addr,m.snippet,m.delivery,${unreadExpr(c.get("p"))} AS unread,${EFF} AS tier,m.labels
     FROM mail_messages m JOIN mail_accounts a ON a.id=m.account_id
     WHERE m.account_id=? AND m.thread_id=? AND (m.id=? OR (${NOT_JUNK} AND m.labels NOT LIKE '%"DRAFT"%')) ORDER BY m.internal_date DESC LIMIT 100`).bind(acct, row.thread_id, id).all<any>();
  return c.json({ items: (await listRows(c.env, results)).reverse() });
});

/** People to suggest while an address is typed, the likeliest first. */
app.get("/api/contacts", async (c) => c.json({ items: await contacts(c.env, c.get("p")) }));

app.post("/api/messages/:account/:id/modify", async (c) => {
  const acc = Number(c.req.param("account"));
  let { add = [], remove = [] } = await c.req.json<{ add?: string[]; remove?: string[] }>();
  const pr = c.get("p"), id = c.req.param("id");
  if (pr.perspective === "agent" && pr.personId) { // an agent's read/unread never touches the real mailbox
    if (remove.includes("UNREAD")) await setSeen(c.env, pr.personId, acc, id, true);
    if (add.includes("UNREAD")) await setSeen(c.env, pr.personId, acc, id, false);
    add = add.filter((l) => l !== "UNREAD"); remove = remove.filter((l) => l !== "UNREAD");
  }
  if (add.length || remove.length) {
    const undo = await P.modify(c.env, acc, id, add, remove);
    mailboxChanged(c, acc);
    return c.json({ ok: true, undo });
  }
  return c.json({ ok: true, undo: null });
});

const setSeen = (env: Env, personId: number, acct: number, id: string, seen: boolean) => seen
  ? env.DB.prepare("INSERT OR IGNORE INTO mail_person_seen (person_id,account_id,msg_id) VALUES (?,?,?)").bind(personId, acct, id).run()
  : env.DB.prepare("DELETE FROM mail_person_seen WHERE person_id=? AND account_id=? AND msg_id=?").bind(personId, acct, id).run();

/** Mark a message seen/unseen from the caller's own point of view (agents: private; humans: the real mailbox). */
app.post("/api/messages/:account/:id/seen", async (c) => {
  const { seen = true } = await c.req.json<{ seen?: boolean }>().catch(() => ({} as { seen?: boolean }));
  const pr = c.get("p"), acct = Number(c.req.param("account")), id = c.req.param("id");
  if (pr.perspective === "agent" && pr.personId) await setSeen(c.env, pr.personId, acct, id, seen);
  else {
    await P.modify(c.env, acct, id, seen ? [] : ["UNREAD"], seen ? ["UNREAD"] : []);
    mailboxChanged(c, acct);
  }
  return c.json({ ok: true });
});

app.post("/api/send", async (c) => {
  const b = await c.req.json<{ account: number; from?: string; references?: string; to: string; cc?: string; bcc?: string; subject: string; text: string; threadId?: string; inReplyTo?: string; attachments?: { filename: string; mimeType: string; data: string }[] }>();
  if ((b.attachments ?? []).reduce((n, a) => n + a.data.length, 0) > 34_000_000) return c.json({ error: "attachments too large (25 MB max in total)" }, 413);
  const acc = await c.env.DB.prepare("SELECT email FROM mail_accounts WHERE id=?").bind(b.account).first<{ email: string }>();
  if (!acc) return c.json({ error: "unknown account" }, 404);
  const sent = await P.send(c.env, { id: b.account, email: acc.email }, b);
  mailboxChanged(c, b.account);
  return c.json(sent);
});

app.delete("/api/accounts/:id", async (c) => {
  const id = Number(c.req.param("id"));
  // best effort: stop Gmail push and revoke the token at Google, then forget everything locally
  try { await P.stop(c.env, id); } catch (e) { console.error("watch stop failed", e); }
  try {
    const row = await c.env.DB.prepare("SELECT refresh_token_enc, provider FROM mail_accounts WHERE id=?").bind(id).first<{ refresh_token_enc: string; provider: string }>();
    if (row?.provider === "google") await fetch("https://oauth2.googleapis.com/revoke", { method: "POST", body: new URLSearchParams({ token: await decryptString(c.env.TOKEN_ENC_KEY, row.refresh_token_enc) }) });
  } catch (e) { console.error("revoke failed", e); }
  await c.env.DB.batch([
    c.env.DB.prepare("DELETE FROM mail_messages WHERE account_id=?").bind(id),
    c.env.DB.prepare("DELETE FROM mail_person_seen WHERE account_id=?").bind(id),
    c.env.DB.prepare("DELETE FROM mail_accounts WHERE id=?").bind(id),
  ]);
  await trimPush(c.env); // nothing of this account stays waiting for a phone
  await announce(c.env, { type: "accounts" });
  return c.json({ ok: true });
});

app.get("/api/push/log", async (c) => c.json((await c.env.DB.prepare("SELECT ts,device,event,detail FROM mail_push_log ORDER BY id DESC LIMIT 100").all()).results));

// ---------- administration: owner only. Identity is Coco Auth's (via RPC, the owner's identity as actor); mail keeps the grants ----------
const ownerOnly = async (c: any, next: any) => (c.get("p").kind === "owner" ? next() : c.json({ error: "owner only" }, 403));
app.use("/api/keys", ownerOnly);
app.use("/api/domains", ownerOnly);
app.use("/api/push/log", ownerOnly);
app.use("/api/members", ownerOnly);
app.use("/api/members/*", ownerOnly);
app.use("/api/keys/*", ownerOnly);

/** A Coco Auth failure as this API's error. */
const authFail = (c: any, e: AuthError) => c.json({ error: e.message ?? e.error.replace(/_/g, " "), code: e.error }, e.status);
const genPassword = () => { const A = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"; return Array.from(crypto.getRandomValues(new Uint8Array(20)), (b) => A[b % A.length]).join(""); };
const cleanScopes = (x: unknown) => (Array.isArray(x) ? x : []).filter((s): s is string => (SCOPES as readonly string[]).includes(s));
const cleanAccounts = (x: unknown) => (Array.isArray(x) ? x.map(Number).filter(Number.isInteger) : null);
const grantJson = (r: PersonRow) => ({ scopes: JSON.parse(r.scopes) as string[], accounts: r.accounts ? (JSON.parse(r.accounts) as number[]) : null, perspective: r.perspective });

/** The people row for a Coco Auth user the owner just created or added, with this grant. */
async function upsertPerson(env: Env, u: PublicUser, g: { scopes: string[]; accounts: number[] | null; perspective: string }): Promise<number> {
  const row = await env.DB.prepare(
    `INSERT INTO mail_people (auth_user_id,kind,scopes,accounts,perspective,created_at) VALUES (?,?,?,?,?,?)
     ON CONFLICT(auth_user_id) DO UPDATE SET kind=excluded.kind, scopes=excluded.scopes, accounts=excluded.accounts, perspective=excluded.perspective
     RETURNING id`,
  ).bind(u.id, u.kind === "agent" ? "agent" : "member", JSON.stringify(g.scopes), g.accounts ? JSON.stringify(g.accounts) : null, g.perspective === "human" ? "human" : "agent", Date.now())
    .first<{ id: number }>();
  return row!.id;
}

/** Profiles from Coco Auth by id (max 500 per call). */
async function profiles(env: Env, ids: number[]) {
  const out = new Map<number, PublicUser>();
  const all = [...new Set(ids)];
  for (let i = 0; i < all.length; i += 500) for (const u of await env.AUTH.getUsers(all.slice(i, i + 500))) out.set(u.id, u);
  return out;
}

/** Agents and API keys. Keys live in Coco Auth; a key acts as its user, so its permissions are that user's grant. */
app.get("/api/keys", async (c) => {
  const r = await c.env.AUTH.listApiKeys(c.get("identity"));
  if (isAuthError(r)) return authFail(c, r);
  const userIds = [...new Set(r.keys.map((k) => k.userId))];
  const { results } = await c.env.DB.prepare(`SELECT ${PERSON_COLS} FROM mail_people WHERE auth_user_id IN (SELECT value FROM json_each(?))`)
    .bind(JSON.stringify(userIds)).all<PersonRow>();
  const people = new Map(results.map((p) => [p.auth_user_id, p]));
  const names = await profiles(c.env, userIds);
  const me = c.get("identity").userId;
  const list = r.keys.flatMap((k) => {
    const person = people.get(k.userId);
    const grant = k.userId === me ? { scopes: [...SCOPES], accounts: null, perspective: "human" } : person ? grantJson(person) : null;
    if (!grant) return []; // keys of users who have nothing in mail
    return [{ id: k.id, name: k.name, userId: k.userId, personId: person?.id ?? null, username: names.get(k.userId)?.username ?? `user ${k.userId}`, ...grant, created_at: k.createdAt, last_used: k.lastUsedAt, revoked_at: k.revokedAt }];
  });
  list.sort((a, b) => Number(a.revoked_at !== null) - Number(b.revoked_at !== null) || b.id - a.id);
  return c.json(list);
});
/** body { name, scopes, accounts, perspective } creates an agent (a Coco Auth agent user with the mail app, this grant) and its key;
 *  body { name, userId } adds another key to an existing Coco Auth user (their grant is unchanged). */
app.post("/api/keys", async (c) => {
  const b = await c.req.json<{ name?: string; scopes?: string[]; accounts?: number[] | null; perspective?: string; userId?: number }>();
  const name = String(b.name ?? "").trim().slice(0, 60);
  if (!name) return c.json({ error: "name required" }, 400);
  const actor = c.get("identity");
  let userId = b.userId, personId: number | null = null, username: string | undefined;
  if (userId === undefined) {
    const scopes = cleanScopes(b.scopes);
    if (!scopes.length) return c.json({ error: "pick at least one permission" }, 400);
    const slug = name.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 40) || "agent";
    const made = await c.env.AUTH.createUser(actor, { username: `mail-agent-${slug}-${randomToken(4).toLowerCase().replace(/[^a-z0-9]/g, "x")}`, kind: "agent", apps: [APP] });
    if (isAuthError(made)) return authFail(c, made);
    userId = made.user.id; username = made.user.username;
    personId = await upsertPerson(c.env, made.user, { scopes, accounts: cleanAccounts(b.accounts), perspective: b.perspective === "human" ? "human" : "agent" });
  }
  const k = await c.env.AUTH.createApiKey(actor, { name, userId });
  if (isAuthError(k)) return authFail(c, k);
  return c.json({ id: k.id, key: k.key, userId: k.userId, personId, ...(username ? { username } : {}) });
});
app.delete("/api/keys/:id", async (c) => {
  const r = await c.env.AUTH.revokeApiKey(c.get("identity"), Number(c.req.param("id")));
  if (isAuthError(r)) return authFail(c, r);
  return c.json({ ok: true });
});

/** People: a Coco account (username + password, shared with the other Coco apps) with limited access to mail. */
app.get("/api/members", async (c) => {
  const { results } = await c.env.DB.prepare(`SELECT ${PERSON_COLS} FROM mail_people WHERE kind='member' ORDER BY id DESC`).all<PersonRow>();
  const prof = await profiles(c.env, results.map((r) => r.auth_user_id));
  const list = results.map((r) => {
    const u = prof.get(r.auth_user_id);
    const disabled = !u || u.disabled || !u.apps.includes(APP);
    return { id: r.id, authUserId: r.auth_user_id, username: u?.username ?? `user ${r.auth_user_id}`, ...grantJson(r), created_at: r.created_at, disabled };
  });
  list.sort((a, b) => Number(a.disabled) - Number(b.disabled));
  return c.json(list);
});
/** body { username, password?, scopes, accounts, perspective } creates the Coco account (mail app) with this grant; a generated
 *  password is returned once. body { authUserId, scopes, … } gives an existing Coco account (e.g. a messenger user) mail access. */
app.post("/api/members", async (c) => {
  const b = await c.req.json<{ username?: string; password?: string; scopes?: string[]; accounts?: number[] | null; perspective?: string; authUserId?: number }>();
  const scopes = cleanScopes(b.scopes);
  if (!scopes.length) return c.json({ error: "pick at least one permission" }, 400);
  const actor = c.get("identity");
  let user: PublicUser, password: string | undefined;
  if (b.authUserId !== undefined) {
    const found = (await profiles(c.env, [Number(b.authUserId)])).get(Number(b.authUserId));
    if (!found || found.kind !== "member") return c.json({ error: "no such member in Coco Auth" }, 404);
    if (found.apps.includes(APP)) user = found;
    else { const r = await c.env.AUTH.updateUser(actor, found.id, { apps: [...found.apps, APP] }); if (isAuthError(r)) return authFail(c, r); user = r.user; }
  } else {
    password = b.password ? String(b.password) : genPassword();
    const r = await c.env.AUTH.createUser(actor, { username: String(b.username ?? "").trim().toLowerCase(), kind: "member", password, apps: [APP] });
    if (isAuthError(r)) return authFail(c, r);
    user = r.user;
  }
  const id = await upsertPerson(c.env, user, { scopes, accounts: cleanAccounts(b.accounts), perspective: b.perspective === "human" ? "human" : "agent" });
  await trimPush(c.env, user.id); // an existing grant may just have shrunk
  return c.json({ id, authUserId: user.id, username: user.username, ...(password ? { password } : {}) });
});
/** Change what a person or agent may do in mail: body { scopes?, accounts?, perspective? }. */
app.patch("/api/members/:id", async (c) => {
  const id = Number(c.req.param("id"));
  const b = await c.req.json<{ scopes?: string[]; accounts?: number[] | null; perspective?: string }>();
  const person = await loadPerson(c.env, id);
  if (!person) return c.json({ error: "no such person" }, 404);
  const g = grantJson(person);
  const next = { scopes: b.scopes !== undefined ? cleanScopes(b.scopes) : g.scopes, accounts: b.accounts !== undefined ? cleanAccounts(b.accounts) : g.accounts, perspective: b.perspective === "human" || b.perspective === "agent" ? b.perspective : g.perspective };
  await c.env.DB.prepare("UPDATE mail_people SET scopes=?, accounts=?, perspective=? WHERE id=?").bind(JSON.stringify(next.scopes), next.accounts ? JSON.stringify(next.accounts) : null, next.perspective, id).run();
  await trimPush(c.env, person.auth_user_id);
  return c.json({ ok: true, ...next });
});
const personOr404 = async (c: any): Promise<PersonRow | Response> =>
  (await loadPerson(c.env, Number(c.req.param("id")))) ?? c.json({ error: "no such person" }, 404);
/** A new generated password, set in Coco Auth (ends their sessions), returned once. */
app.post("/api/members/:id/password", async (c) => {
  const person = await personOr404(c);
  if (person instanceof Response) return person;
  const password = genPassword();
  const r = await c.env.AUTH.updateUser(c.get("identity"), person.auth_user_id, { password });
  if (isAuthError(r)) return authFail(c, r);
  await dropUserPush(c.env, person.auth_user_id); // their sessions just ended
  return c.json({ password });
});
/** Disable: turns the Coco account off (every Coco app; sessions and keys end). Their mail grant stays for a re-enable. */
app.delete("/api/members/:id", async (c) => {
  const person = await personOr404(c);
  if (person instanceof Response) return person;
  const r = await c.env.AUTH.updateUser(c.get("identity"), person.auth_user_id, { disabled: true });
  if (isAuthError(r)) return authFail(c, r);
  await dropUserPush(c.env, person.auth_user_id);
  return c.json({ ok: true });
});

/** Diagnostics: rotate a Proton session's tokens right now (normally only happens when the access token expires). */
app.post("/api/accounts/:id/refresh", async (c) => {
  const id = Number(c.req.param("id"));
  if (c.get("p").kind !== "owner") return c.json({ error: "owner only" }, 403);
  const st = await loadState(c.env, id);
  const v = c.req.query("v") !== undefined ? Number(c.req.query("v")) : undefined;
  const next = await refreshProton(c.env, id, st, v, v !== undefined);
  return c.json({ ok: true, refreshes: next.n ?? null, sessionAgeMin: next.born ? Math.round((Date.now() - next.born) / 60000) : null });
});

app.post("/api/accounts/:id/sync", async (c) => {
  const r = await P.sync(c.env, Number(c.req.param("id")));
  if (r.changed || r.deleted) mailboxChanged(c, Number(c.req.param("id")));
  c.executionCtx.waitUntil(processQueue(c.env).catch((e) => console.error("prefetch queue", e)));
  return c.json(r);
});
// ---------- own domains: one account per domain, aliases inside ----------
app.post("/api/domains", async (c) => {
  const b = await c.req.json<{ domain: string; catchAll?: boolean; tier?: string }>();
  const domain = String(b.domain ?? "").trim().toLowerCase();
  if (!/^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$/.test(domain)) return c.json({ error: "bad domain" }, 400);
  if (b.tier && !TIERS.includes(b.tier)) return c.json({ error: "bad tier" }, 400);
  const old = await c.env.DB.prepare("SELECT provider FROM mail_accounts WHERE email=?").bind(domain).first<{ provider: string }>();
  if (old) return c.json({ error: "an account with that name already exists" }, 409);
  const r = await c.env.DB.prepare("INSERT INTO mail_accounts (email, refresh_token_enc, provider, tier, catch_all) VALUES (?,?,?,?,?)")
    .bind(domain, "-", "domain", b.tier ?? "disposable", b.catchAll === false ? 0 : 1).run();
  await announce(c.env, { type: "accounts" });
  return c.json({ ok: true, accountId: r.meta.last_row_id });
});

const domainAcct = (env: Env, id: number) => env.DB.prepare("SELECT id,email,catch_all,open_prefix FROM mail_accounts WHERE id=? AND provider='domain'").bind(id).first<{ id: number; email: string; catch_all: number; open_prefix: string | null }>();

app.get("/api/accounts/:id/aliases", async (c) => {
  const a = await domainAcct(c.env, Number(c.req.param("id")));
  if (!a) return c.json({ error: "not a domain account" }, 400);
  const { results } = await c.env.DB.prepare(
    `SELECT al.address,al.enabled,al.tier,al.note,al.created_at,al.last_at,al.count,
       (SELECT COUNT(*) FROM mail_messages m WHERE m.account_id=al.account_id AND m.to_addr=al.address AND ${unreadExpr(c.get("p"))}=1 AND m.labels LIKE '%"INBOX"%') AS unread
     FROM mail_aliases al WHERE al.account_id=? ORDER BY COALESCE(al.last_at, al.created_at*1000) DESC`).bind(a.id).all();
  return c.json({ domain: a.email, catchAll: !!a.catch_all, openPrefix: a.open_prefix, aliases: results.map((r: any) => ({ ...r, enabled: !!r.enabled })) });
});

/** Create an alias on purpose (catch-all also creates them by itself). body: { address | local, tier?, note? } */
app.post("/api/accounts/:id/aliases", async (c) => {
  const a = await domainAcct(c.env, Number(c.req.param("id")));
  if (!a) return c.json({ error: "not a domain account" }, 400);
  const b = await c.req.json<{ address?: string; local?: string; tier?: string | null; note?: string }>();
  const local = String(b.local ?? b.address?.split("@")[0] ?? "").trim().toLowerCase();
  if (!/^[a-z0-9][a-z0-9._+-]{0,63}$/.test(local)) return c.json({ error: "bad address" }, 400);
  if (b.tier && !TIERS.includes(b.tier)) return c.json({ error: "bad tier" }, 400);
  const address = `${local}@${a.email}`;
  await c.env.DB.prepare("INSERT OR IGNORE INTO mail_aliases (account_id,address,tier,note) VALUES (?,?,?,?)").bind(a.id, address, b.tier ?? null, b.note ?? null).run();
  return c.json({ ok: true, address });
});

/** body: { enabled?, tier? (null = the domain's own), note? }. A tier change also re-files that alias's existing mail unless it was moved by hand. */
app.patch("/api/accounts/:id/aliases/:address", async (c) => {
  const a = await domainAcct(c.env, Number(c.req.param("id")));
  if (!a) return c.json({ error: "not a domain account" }, 400);
  const address = decodeURIComponent(c.req.param("address")).toLowerCase();
  const cur = await c.env.DB.prepare("SELECT tier FROM mail_aliases WHERE account_id=? AND address=?").bind(a.id, address).first<{ tier: string | null }>();
  if (!cur) return c.json({ error: "no such alias" }, 404);
  const b = await c.req.json<{ enabled?: boolean; tier?: string | null; note?: string }>();
  if (b.tier && !TIERS.includes(b.tier)) return c.json({ error: "bad tier" }, 400);
  const st = [];
  if (b.enabled !== undefined) st.push(c.env.DB.prepare("UPDATE mail_aliases SET enabled=? WHERE account_id=? AND address=?").bind(b.enabled ? 1 : 0, a.id, address));
  if (b.note !== undefined) st.push(c.env.DB.prepare("UPDATE mail_aliases SET note=? WHERE account_id=? AND address=?").bind(b.note, a.id, address));
  if (b.tier !== undefined) {
    st.push(c.env.DB.prepare("UPDATE mail_aliases SET tier=? WHERE account_id=? AND address=?").bind(b.tier, a.id, address));
    st.push(c.env.DB.prepare("UPDATE mail_messages SET tier=? WHERE account_id=? AND to_addr=? AND (tier IS NULL OR tier IS ?)").bind(b.tier, a.id, address, cur.tier));
  }
  if (st.length) await c.env.DB.batch(st);
  if (b.tier !== undefined) mailboxChanged(c, a.id);
  return c.json({ ok: true });
});

/** One-click unsubscribe. https + one-click support: we POST the RFC 8058 body ourselves. Otherwise mailto: is sent from the account (the alias for
 *  domain accounts). If neither can be done automatically the link is returned for the user to open. For a domain alias the alias is then disabled
 *  (body { disableAlias: false } to keep it). */
app.post("/api/messages/:account/:id/unsubscribe", async (c) => {
  const acct = Number(c.req.param("account")), id = c.req.param("id"), p = c.get("p");
  const body = await c.req.json<{ disableAlias?: boolean }>().catch(() => ({} as { disableAlias?: boolean }));
  const m: any = await P.readMessage(c.env, acct, id);
  const u = parseUnsubscribe(m.listUnsubscribe, m.listUnsubscribePost);
  if (!u) return c.json({ error: "this message has no unsubscribe link" }, 404);
  let method = "", url: string | undefined;
  if (u.oneClick && u.https) {
    const h = new URL(u.https).hostname;
    if (/^(localhost|.*\.local|.*\.internal)$/i.test(h) || /^[\d.]+$/.test(h) || h.includes(":")) return c.json({ error: "refusing to call that address" }, 400);
    const r = await fetch(u.https, { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" }, body: "List-Unsubscribe=One-Click", redirect: "manual", signal: AbortSignal.timeout(10_000) });
    if (r.status >= 400) return c.json({ error: `the sender answered ${r.status}`, url: u.https }, 502);
    method = "one-click";
  } else if (u.mailto) {
    if (!p.scopes.has("send")) return c.json({ error: "this login may not send mail (needed for a mailto: unsubscribe)", url: u.https }, 403);
    const mt = new URL(u.mailto), acc = await c.env.DB.prepare("SELECT email,provider FROM mail_accounts WHERE id=?").bind(acct).first<{ email: string; provider: string }>();
    const alias = await c.env.DB.prepare("SELECT m.to_addr AS a FROM mail_messages m WHERE m.account_id=? AND m.id=?").bind(acct, id).first<{ a: string }>();
    await P.send(c.env, { id: acct, email: acc!.email }, { from: acc!.provider === "domain" ? alias?.a : undefined, to: decodeURIComponent(mt.pathname), subject: mt.searchParams.get("subject") || "unsubscribe", text: mt.searchParams.get("body") || "unsubscribe" });
    method = "mailto";
  } else { return c.json({ ok: false, method: "manual", url: u.https }); }
  let disabled: string | null = null;
  const al = await c.env.DB.prepare("SELECT al.address FROM mail_messages m JOIN mail_aliases al ON al.account_id=m.account_id AND al.address=m.to_addr WHERE m.account_id=? AND m.id=?").bind(acct, id).first<{ address: string }>();
  if (al && body.disableAlias !== false) { await c.env.DB.prepare("UPDATE mail_aliases SET enabled=0 WHERE account_id=? AND address=?").bind(acct, al.address).run(); disabled = al.address; }
  return c.json({ ok: true, method, disabledAlias: disabled });
});

app.use("/api/notices", ownerOnly);
app.get("/api/notices", async (c) => c.json(await notices(c.env)));

app.post("/api/accounts/:id/watch", async (c) => c.json(await P.watch(c.env, Number(c.req.param("id")))));

app.all("*", (c) => c.env.ASSETS.fetch(c.req.raw));

export default {
  fetch: app.fetch,
  /** Mail for our own domains (Cloudflare Email Routing). */
  /** Cloudflare Email Sending events (delivered / deferred / bounced …) for mail sent from our domains. */
  async queue(batch: MessageBatch<any>, env: Env) { await handleDeliveryEvents(batch, env); },
  async email(msg: ForwardableEmailMessage, env: Env, ctx: ExecutionContext) {
    await receiveDomainMail(msg, env);
  },
  /** Cron: renew Gmail watches (they expire after 7 days) and catch up on anything push may have missed. */
  async scheduled(evt: ScheduledController, env: Env, ctx: ExecutionContext) {
    if (evt.cron === "*/2 * * * *") { // Proton has no push: poll its change feed (1 small API call per account when nothing changed)
      ctx.waitUntil((async () => {
        const { results } = await env.DB.prepare("SELECT id FROM mail_accounts WHERE provider IN ('proton','imap') AND status='ok'").all<{ id: number }>();
        for (const a of results) {
          try {
            const r = await P.sync(env, a.id);
            if (r.changed || r.deleted) await announce(env, { type: "mailbox", accountId: a.id, ...r });
          } catch (e) { console.error("poll failed for account", a.id, e); }
        }
        await sendDue(env).catch((e) => console.error("outbox", e)); // what its alarm missed
        await processQueue(env).catch((e) => console.error("prefetch queue", e));
        await initialLoad(env).catch((e) => console.error("initial load", e));
      })());
      return;
    }
    ctx.waitUntil((async () => {
      const soon = Date.now() + 2 * 86400_000;
      const { results } = await env.DB.prepare("SELECT id, watch_expiration FROM mail_accounts").all<{ id: number; watch_expiration: number | null }>();
      for (const a of results) {
        try {
          await P.keepAlive(env, a.id); // keep-alive: Google drops refresh tokens unused for 6 months, Microsoft after 90 days
          if ((await P.canWatch(env, a.id)) && (!a.watch_expiration || a.watch_expiration < soon)) await P.watch(env, a.id);
          const r = await P.sync(env, a.id);
          if (r.changed || r.deleted) await announce(env, { type: "mailbox", accountId: a.id, ...r });
        } catch (e) { console.error("cron failed for account", a.id, e); }
      }
      await forgetOldDrafts(env);
      await processQueue(env, 10).catch((e) => console.error("prefetch queue", e));
    })());
  },
};
