// What Coco Mail gives the calendar worker over its service binding (contract: @coco/calendar-sdk, docs/calendar/API.md
// "Between the workers"): the user's mail addresses, their Google and Microsoft accounts, and one call at a time to their calendar APIs. The
// provider tokens stay here: they are never returned or logged, and only go to the two calendar API bases below.
import { WorkerEntrypoint } from "cloudflare:workers";
import type { CalendarAccount, MailAccountsMethods, ProviderRequest, ProviderResponse, ServiceError } from "@coco/calendar-sdk";
import { accessToken } from "./google";
import { APP, OWNER, PERSON_COLS, allowedAccount, personPrincipal, type PersonRow, type Principal } from "./keys";
import { msAccessToken } from "./microsoft";
import type { Env } from "./types";

type Provider = CalendarAccount["provider"];
type AccountRow = { id: number; email: string; provider: Provider; scopes: string; status: string };

const TIMEOUT_MS = 20_000;
const METHODS: readonly string[] = ["GET", "POST", "PATCH"] satisfies ProviderRequest["method"][];
/** The only headers a caller may add. Authorization and Content-Type are set here. */
const PASSED_HEADERS = ["accept", "if-match", "prefer"];

const API: Record<Provider, { base: string; path: RegExp; scope: RegExp; token: (env: Env, id: number) => Promise<string> }> = {
  google: {
    base: "https://www.googleapis.com/calendar/v3/",
    path: /^\/calendar\/v3\//,
    scope: /^https:\/\/www\.googleapis\.com\/auth\/calendar$/,
    token: accessToken,
  },
  microsoft: {
    base: "https://graph.microsoft.com/v1.0/",
    // The same token could read mail and files: only the calendar resources. Graph's own links may write me/calendars('id').
    path: /^\/v1\.0\/me\/(calendar|calendars|calendarView|calendarGroups|events)(\/|\(|$)/,
    // Microsoft names a granted scope with or without the resource in front.
    scope: /^(https:\/\/graph\.microsoft\.com\/)?calendars\.readwrite$/i,
    token: msAccessToken,
  },
};

const fail = (status: number, error: string): ServiceError => ({ error, status });

const hasCalendar = (a: AccountRow) => a.scopes.split(/\s+/).some((s) => API[a.provider].scope.test(s));

/** What the user may do in mail; null when they may not read it at all. Unlike a request to mail, it never creates a people row. */
async function reader(env: Env, userId: number): Promise<Principal | null> {
  const [user] = await env.AUTH.getUsers([userId]);
  if (!user || user.disabled || !user.apps.includes(APP)) return null;
  if (user.kind === "owner") return OWNER(user.username);
  const row = await env.DB.prepare(`SELECT ${PERSON_COLS} FROM mail_people WHERE auth_user_id=?`).bind(user.id).first<PersonRow>();
  const p = row && personPrincipal(row, "member", user.username);
  return p?.scopes.has("read") ? p : null;
}

/** Percent-decoded until nothing changes, so a dot or slash encoded twice is seen as well. */
function decoded(path: string): string {
  for (;;) {
    let next: string;
    try { next = decodeURIComponent(path); } catch { return path; }
    if (next === path) return path;
    path = next;
  }
}

/** The URL to call, or null when `path` leads outside the provider's calendar API. */
export function providerUrl(provider: Provider, path: string): string | null {
  const { base, path: allowed } = API[provider];
  let url: URL;
  try { url = new URL(path, base); } catch { return null; }
  // The URL class has already resolved "..", "%2e%2e", "\" and "//host", so this looks at where the call would really go.
  if (url.origin !== new URL(base).origin || url.username || url.password || !allowed.test(url.pathname)) return null;
  // What it leaves alone is "..%2f", which a server may decode and resolve itself.
  if (decoded(url.pathname).split(/[/\\]/).some((s) => s === "." || s === "..")) return null;
  // An unencoded "#" (Google calendar ids have one) would silently cut the path short.
  if (url.hash) return null;
  return url.href;
}

export class MailAccounts extends WorkerEntrypoint<Env> implements MailAccountsMethods {
  async calendarAccounts(userId: number): Promise<CalendarAccount[]> {
    const p = await reader(this.env, userId);
    if (!p) return [];
    const { results } = await this.env.DB.prepare("SELECT id,email,provider,scopes,status FROM mail_accounts WHERE provider IN ('google','microsoft') ORDER BY id").all<AccountRow>();
    return results.filter((a) => allowedAccount(p, a.id) && hasCalendar(a))
      .map((a) => ({ id: a.id, email: a.email, provider: a.provider, ok: a.status === "ok" }));
  }

  async ownAddresses(userId: number): Promise<string[]> {
    const p = await reader(this.env, userId);
    if (!p) return [];
    // A domain account's "email" is the domain; its addresses are the aliases.
    const { results } = await this.env.DB.prepare("SELECT id,email AS address FROM mail_accounts WHERE provider<>'domain' UNION ALL SELECT account_id,address FROM mail_aliases")
      .all<{ id: number; address: string }>();
    return results.filter((a) => allowedAccount(p, a.id)).map((a) => a.address);
  }

  async calendarRequest(userId: number, accountId: number, request: ProviderRequest): Promise<ProviderResponse | ServiceError> {
    if (!METHODS.includes(request.method)) return fail(400, "method must be GET, POST or PATCH");
    const p = await reader(this.env, userId);
    if (!p) return fail(403, "this user may not read mail accounts");
    // One answer for missing, foreign and mail-only accounts: nothing to learn about accounts one may not use.
    const account = allowedAccount(p, accountId)
      ? await this.env.DB.prepare("SELECT id,email,provider,scopes,status FROM mail_accounts WHERE id=? AND provider IN ('google','microsoft')").bind(accountId).first<AccountRow>()
      : null;
    if (!account || !hasCalendar(account)) return fail(404, "no such account with calendar access");
    if (request.method !== "GET" && !p.scopes.has("organize")) return fail(403, "this user lacks the 'organize' permission");
    const url = providerUrl(account.provider, request.path);
    if (!url) return fail(400, "path is outside the provider's calendar API");

    const reconnect = fail(401, "the account has to be connected again in Coco Mail");
    if (account.status !== "ok") return reconnect;
    let token: string;
    try {
      token = await API[account.provider].token(this.env, account.id);
    } catch (e) {
      // invalid_grant: the refresh token itself was refused (the account is now marked needs_reconnect). Anything else may pass.
      return String(e).includes("invalid_grant") ? reconnect : fail(502, "could not sign in to the provider");
    }

    try {
      const headers = new Headers({ Authorization: `Bearer ${token}` });
      for (const [name, value] of Object.entries(request.headers ?? {})) if (PASSED_HEADERS.includes(name.toLowerCase())) headers.set(name, value);
      const body = request.method === "GET" || request.body === undefined ? undefined : JSON.stringify(request.body);
      if (body !== undefined) headers.set("Content-Type", "application/json");
      // Redirects are not followed: they could take the token to another place.
      const r = await fetch(url, { method: request.method, headers, body, redirect: "manual", signal: AbortSignal.timeout(TIMEOUT_MS) });
      const text = await r.text();
      let json: unknown = null;
      try { json = JSON.parse(text); } catch { /* empty (204) or not JSON */ }
      return { status: r.status, body: json };
    } catch (e) {
      return (e as Error)?.name === "TimeoutError" ? fail(504, "the provider did not answer in time") : fail(502, "could not reach the provider");
    }
  }
}
