// Who is calling and what they may do. Identity (users, passwords, sessions, API keys) lives in Coco Auth; mail keeps
// only each person's mail permissions in its `people` table: scopes, accounts and perspective (docs/ARCHITECTURE.md §4).
//   - The Coco Auth owner may do everything on every account, with the human perspective.
//   - Anyone else gets the grant of their `people` row (linked by auth_user_id; created empty on first sight, so a
//     user who may use mail but was never granted anything has no scopes and no accounts until the owner grants some).
//   - An API key acts as its user, with that user's grant.
import type { Identity } from "@coco/auth-sdk";
import type { Env } from "./types";

/** This product's app name in Coco Auth. */
export const APP = "mail";

export const SCOPES = ["read", "seen", "organize", "send", "connect"] as const;
export type Scope = (typeof SCOPES)[number];

/** The Hono variables of every authenticated request. */
export type AppVars = { owner: string; p: Principal; identity: Identity };

export interface Principal {
  /** owner | member (a person's session) | key (anyone but the owner calling with an API key, e.g. an agent) */
  kind: "owner" | "member" | "key";
  name: string;
  scopes: Set<string>;
  accounts: number[] | null;          // null = every account
  perspective: "human" | "agent";
  personId?: number;                   // people.id (everyone but the owner)
  since?: number;                      // agent unread baseline (ms): when the person's grant was created
}

export const OWNER = (name: string): Principal => ({ kind: "owner", name, scopes: new Set(SCOPES), accounts: null, perspective: "human" });

export type PersonRow = { id: number; auth_user_id: number; kind: "member" | "agent"; scopes: string; accounts: string | null; perspective: "human" | "agent"; created_at: number };

const parse = <T>(s: string | null, fallback: T): T => { try { return s == null ? fallback : JSON.parse(s); } catch { return fallback; } };

/** A person's grant as a principal (scopes outside SCOPES are ignored). */
export function personPrincipal(r: PersonRow, kind: "member" | "key", name: string): Principal {
  const scopes = parse<unknown[]>(r.scopes, []).filter((x): x is string => typeof x === "string" && (SCOPES as readonly string[]).includes(x));
  const accounts = parse<unknown>(r.accounts, null);
  return {
    kind, name, scopes: new Set(scopes),
    accounts: Array.isArray(accounts) ? accounts.map(Number).filter(Number.isInteger) : null,
    perspective: r.perspective === "human" ? "human" : "agent", personId: r.id, since: r.created_at,
  };
}

export const PERSON_COLS = "id,auth_user_id,kind,scopes,accounts,perspective,created_at";
const COLS = PERSON_COLS;

/** The people row of a non-owner Coco Auth identity, created with no scopes and no accounts on first sight. */
export async function personFor(env: Env, identity: Identity): Promise<PersonRow> {
  const kind = identity.kind === "agent" ? "agent" : "member";
  const row = await env.DB.prepare(`SELECT ${COLS} FROM mail_people WHERE auth_user_id=?`).bind(identity.userId).first<PersonRow>()
    ?? await env.DB.prepare(
      `INSERT INTO mail_people (auth_user_id,kind,scopes,accounts,perspective,created_at) VALUES (?,?,'[]','[]','agent',?)
       ON CONFLICT(auth_user_id) DO UPDATE SET kind=excluded.kind RETURNING ${COLS}`)
      .bind(identity.userId, kind, Date.now()).first<PersonRow>();
  if (!row) throw new Error("could not create the people row");
  return row;
}

/** The principal of an authenticated Coco Auth identity. */
export async function principalFor(env: Env, identity: Identity): Promise<Principal> {
  if (identity.kind === "owner") return OWNER(identity.username);
  return personPrincipal(await personFor(env, identity), identity.via === "key" ? "key" : "member", identity.username);
}

export async function loadPerson(env: Env, id: number): Promise<PersonRow | null> {
  return env.DB.prepare(`SELECT ${COLS} FROM mail_people WHERE id=?`).bind(id).first<PersonRow>();
}

/** What a request needs. scope null = any signed-in caller. acct: where the account id is. login: people only, no API keys.
 *  null result = owner-only. */
export function needs(method: string, path: string): { scope: Scope | null; acct?: "path" | "query" | "body" | "filter"; login?: true } | null {
  const get = method === "GET" || method === "HEAD";
  if (get && path === "/api/me") return { scope: null };
  if (get && (path === "/api/accounts" || path === "/api/views" || path === "/api/inbox")) return { scope: "read", acct: "filter" };
  if (get && path === "/api/contacts") return { scope: "read", acct: "filter" };
  if (get && path === "/api/search") return { scope: "read", acct: "filter" };
  if (get && path === "/api/messages") return { scope: "read", acct: "query" };
  if (get && /^\/api\/messages\/\d+\/[^/]+(\/attachments\/[^/]+|\/thread)?$/.test(path)) return { scope: "read", acct: "path" };
  if (get && /^\/api\/accounts\/\d+\/folders(\/[^/]+\/messages)?$/.test(path)) return { scope: "read", acct: "path" };
  if (get && /^\/api\/accounts\/\d+\/aliases$/.test(path)) return { scope: "read", acct: "path" };
  if ((method === "POST" && /^\/api\/accounts\/\d+\/aliases$/.test(path)) || (method === "PATCH" && /^\/api\/accounts\/\d+\/aliases\/[^/]+$/.test(path))) return { scope: "organize", acct: "path" };
  if (get && path === "/ws") return { scope: "read" };
  if (method === "POST" && /^\/api\/accounts\/\d+\/sync$/.test(path)) return { scope: "read", acct: "path" };
  if (method === "POST" && /^\/api\/messages\/\d+\/[^/]+\/seen$/.test(path)) return { scope: "seen", acct: "path" };
  if (method === "POST" && /^\/api\/messages\/\d+\/[^/]+\/(modify|tier|unsubscribe)$/.test(path)) return { scope: "organize", acct: "path" };
  if (method === "POST" && /^\/api\/messages\/\d+\/[^/]+\/invite\/respond$/.test(path)) return { scope: "send", acct: "path" };
  if (method === "POST" && /^\/api\/messages\/\d+\/[^/]+\/invite\/import$/.test(path)) return { scope: "organize", acct: "path" };
  // What costs AI money: people who may read mail, never API keys. Each only sees their own accounts.
  if (method === "POST" && (path === "/api/translate" || path === "/api/translate/document" || path === "/api/search/agent")) return { scope: "read", login: true };
  if (method === "POST" && path === "/api/send") return { scope: "send", acct: "body" };
  // Each sees only their own; which account a draft is sent from is checked when it is saved and when it goes.
  if (/^\/api\/drafts(\/|$)/.test(path)) return { scope: "send", login: true };
  if (method === "POST" && (path === "/api/connect/start" || path === "/api/proton/login" || path === "/api/imap/connect")) return { scope: "connect" };
  // A phone may always register and let go; what it is told is checked at every push and check.
  if ((method === "PUT" && (path === "/api/device/push" || path === "/api/device/settings")) || (get && (path === "/api/device/push/socket" || path === "/api/device/new"))) return { scope: null, login: true };
  return null;
}

export const allowedAccount = (p: Principal, id: number) => !!id && (p.accounts === null || p.accounts.includes(id));

/** SQL fragment restricting a query to the principal's accounts (ids are integers from our own DB). */
export const accountClause = (p: Principal, col: string) => (p.accounts === null ? "" : ` AND ${col} IN (${p.accounts.map(Number).filter(Number.isInteger).join(",") || "NULL"})`);

/** SQL expression (0/1) for "unread from this principal's point of view". Agents: arrived after their grant was made
 *  and not marked seen by them (person_seen); humans: the provider's real unread flag. */
export const unreadExpr = (p: Principal, m = "m") =>
  p.perspective === "agent" && p.personId
    ? `(CASE WHEN ${m}.internal_date>=${Number(p.since)} AND NOT EXISTS (SELECT 1 FROM mail_person_seen s WHERE s.person_id=${Number(p.personId)} AND s.account_id=${m}.account_id AND s.msg_id=${m}.id) THEN 1 ELSE 0 END)`
    : `${m}.unread`;
