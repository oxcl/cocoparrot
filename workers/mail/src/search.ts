import { announce } from "./hub";
import type { AgentSearchAdapter, Person } from "@coco/ai-sdk";
import { dateRange, decodeCursor, encodeCursor, normalize, parse, type CocoItem, type CocoQuery, type DateRange } from "@coco/items";
import { HttpError } from "@coco/worker-kit";
import type { Env } from "./types";
import { accountClause, allowedAccount, unreadExpr, type AppVars, type Principal } from "./keys";
import * as P from "./providers";
import { labelsOf, unrest } from "./rows";

/**
 * Mail search, the shared contract (docs/SHARED.md §3): `index` = the FTS index over everything synced (plus a
 * decrypt-scan of Proton's encrypted rows), `upstream` = every account's provider search, fanned out in parallel.
 * Query keys of mail's own: `tier:` and `account:` (like `in:`, a substring of the account's email).
 */
export const SEARCH_KEYS = ["tier", "account"] as const;

/** How long one provider may take on the upstream tier before its account is left out of the answer. */
export const UPSTREAM_TIMEOUT_MS = 10_000;
/** How many of the newest sender addresses the agentic search knows people from. */
const PEOPLE = 2000;
/** How many of the newest encrypted Proton rows the index tier decrypts and scans per page. */
const PROTON_SCAN = 600;

const words = (s: string) => s.match(/[\p{L}\p{N}]+/gu) ?? [];
/**
 * FTS5 MATCH expression: every word a prefix match, columns for from:/to:, either of the two for with:. The index holds text folded by the same
 * rules as the query (migration 0021: `sqlFold` + unicode61 remove_diacritics), so folded words find every variant.
 */
function ftsExpr(q: CocoQuery): string | null {
  const column = (name: string, value: string) => words(value).map((w) => `${name}:"${w}"*`).join(" AND ");
  const parts = [
    ...q.terms.flatMap(words).map((w) => `"${w}"*`),
    ...q.from.map((v) => column("from_addr", v)),
    ...q.to.map((v) => column("to_addr", v)),
    ...q.with.map((v) => (words(v).length ? `((${column("from_addr", v)}) OR (${column("to_addr", v)}))` : "")),
  ].filter(Boolean);
  return parts.length ? parts.join(" AND ") : null;
}

const EFF = "COALESCE(m.tier, a.tier)";
const COLS = (U: string) =>
  `m.account_id,a.email AS account_email,m.id,m.thread_id,m.internal_date,m.subject,m.from_addr,m.to_addr,m.snippet,m.delivery,${U} AS unread,${EFF} AS tier,m.labels`;
const NOT_JUNK = `m.labels NOT LIKE '%"SPAM"%' AND m.labels NOT LIKE '%"TRASH"%'`;
const ORDER = "m.internal_date DESC, m.account_id DESC, m.id DESC";

export interface MailRow {
  account_id: number; account_email: string; id: string; thread_id: string; internal_date: number;
  subject: string | null; from_addr: string | null; to_addr: string | null; snippet: string; delivery: string | null;
  unread: number; tier: string; labels: string;
}

/** A (decrypted) message row as a shared item; `data` keeps every field of the row, so a client can map back. */
export function mailItem(r: MailRow): CocoItem {
  const labels = labelsOf(r.labels);
  return {
    app: "mail",
    id: `${r.account_id}:${r.id}`,
    container: String(r.account_id),
    containerName: r.account_email,
    thread: `${r.account_id}:${r.thread_id}`,
    date: r.internal_date,
    title: r.subject ?? "",
    who: r.from_addr ?? "",
    snippet: r.snippet ?? "",
    unread: r.unread === 1,
    fromMe: labels.includes("SENT") || labels.includes("DRAFT"),
    data: { ...r, labels },
  };
}

/** Filters every tier shares: the container, `in:`/`account:` (account email), `tier:`. SQL on `accounts a`. */
function accountFilters(q: CocoQuery, container: string | null): { where: string[]; binds: unknown[] } {
  const where: string[] = [], binds: unknown[] = [];
  if (container !== null) {
    if (!/^\d+$/.test(container)) throw new HttpError(400, "container must be an account id");
    where.push("a.id=?"); binds.push(Number(container));
  }
  for (const v of [...q.in, ...(q.extra.account ?? [])]) { where.push("instr(lower(a.email), ?)>0"); binds.push(v); }
  return { where, binds };
}
const tierFilter = (q: CocoQuery): { where: string[]; binds: unknown[] } =>
  q.extra.tier?.length ? { where: [`${EFF} IN (${q.extra.tier.map(() => "?").join(",")})`], binds: q.extra.tier } : { where: [], binds: [] };

/** `after:` / `before:`, `is:sent` / `is:received`: columns of the message row, for every tier. */
function messageFilters(q: CocoQuery, range: DateRange): { where: string[]; binds: unknown[] } {
  const where: string[] = [], binds: unknown[] = [];
  if (range.from !== null) { where.push("m.internal_date>=?"); binds.push(range.from); }
  if (range.to !== null) { where.push("m.internal_date<?"); binds.push(range.to); }
  if (q.sent) where.push(`m.labels LIKE '%"SENT"%'`);
  if (q.received) where.push(`m.labels NOT LIKE '%"SENT"%' AND m.labels NOT LIKE '%"DRAFT"%'`);
  return { where, binds };
}

const isEnc = (v: unknown) => typeof v === "string" && v.startsWith("enc:");
const key = (r: MailRow) => [r.internal_date, r.account_id, r.id] as const;
const newer = (a: MailRow, b: MailRow) => b.internal_date - a.internal_date || b.account_id - a.account_id || (a.id < b.id ? 1 : a.id > b.id ? -1 : 0);

interface PageOptions { cursor: string | null; limit: number; container: string | null; tz: string }

/**
 * The index tier: newest first, each page continuing strictly after the previous page's last message; one page per
 * query, all in one batch.
 */
async function searchPages(env: Env, p: Principal, queries: CocoQuery[], { cursor, limit, container, tz }: PageOptions) {
  const U = unreadExpr(p);
  // Proton keeps subject/from/to encrypted at rest (so they are not in the index): its newest rows are scanned in
  // memory. Queries with the same filters share one scan.
  const scans = new Map<string, D1PreparedStatement>();
  const plans = queries.map((q) => {
    const expr = ftsExpr(q);
    const acc = accountFilters(q, container), tiers = tierFilter(q), msg = messageFilters(q, dateRange(q, tz));
    const where = [NOT_JUNK, ...acc.where, ...tiers.where, ...msg.where], binds: unknown[] = [...acc.binds, ...tiers.binds, ...msg.binds];
    if (q.unread) where.push(`${U}=1`);
    if (cursor) {
      const [date, account, id] = decodeCursor(cursor, ["number", "number", "string"]);
      where.push("(m.internal_date<? OR (m.internal_date=? AND (m.account_id<? OR (m.account_id=? AND m.id<?))))");
      binds.push(date, date, account, account, id);
    }
    const cond = `${where.join(" AND ")}${accountClause(p, "m.account_id")}`;
    const indexed = env.DB.prepare(
      `SELECT ${COLS(U)} FROM ${expr ? "mail_msg_fts f JOIN mail_messages m ON m.rowid=f.rowid" : "mail_messages m"} JOIN mail_accounts a ON a.id=m.account_id
       WHERE ${expr ? "mail_msg_fts MATCH ? AND " : ""}${cond} ORDER BY ${ORDER} LIMIT ?`,
    ).bind(...(expr ? [expr] : []), ...binds, limit + 1);
    const scan = expr ? JSON.stringify([cond, binds]) : null;
    if (scan && !scans.has(scan)) scans.set(scan, env.DB.prepare(
      `SELECT ${COLS(U)} FROM mail_messages m JOIN mail_accounts a ON a.id=m.account_id
       WHERE a.provider='proton' AND m.subject LIKE 'enc:%' AND ${cond} ORDER BY ${ORDER} LIMIT ${PROTON_SCAN}`,
    ).bind(...binds));
    return { q, indexed, scan };
  });
  const answers = await env.DB.batch<MailRow>([...plans.map((x) => x.indexed), ...scans.values()]);
  const scanned = new Map(await Promise.all([...scans.keys()].map(async (k, i) => {
    const rows = await unrest(env, answers[plans.length + i].results);
    return [k, rows.map((row) => {
      const from = normalize(row.from_addr ?? ""), to = normalize(row.to_addr ?? "");
      return { row, from, to, hay: normalize(`${row.subject ?? ""} ${row.from_addr ?? ""} ${row.to_addr ?? ""} ${row.snippet ?? ""}`) };
    })] as const;
  })));
  return Promise.all(plans.map(async ({ q, scan }, i) => {
    let rows = answers[i].results;
    if (scan) {
      const hits = scanned.get(scan)!.filter(({ from, to, hay }) =>
        q.terms.every((t) => hay.includes(t)) && q.from.every((v) => from.includes(v)) && q.to.every((v) => to.includes(v)) && q.with.every((v) => from.includes(v) || to.includes(v)));
      rows = [...rows.filter((r) => !isEnc(r.subject)), ...hits.slice(0, limit + 1).map((h) => h.row)].sort(newer);
    }
    const page = rows.slice(0, limit), last = page.at(-1);
    return { items: (await unrest(env, page)).map(mailItem), next: rows.length > limit && last ? encodeCursor(key(last)) : null };
  }));
}

/**
 * The provider pass for one account: ask the provider, store what it returns in D1 (so it is in the index from then on),
 * return those rows. The filters are checked again here: a provider's own dates are whole days, and it may ignore one.
 */
async function remoteSearch(env: Env, p: Principal, account: number, q: CocoQuery, n: number, range: DateRange): Promise<MailRow[]> {
  const ids = await P.search(env, account, q, n, range);
  if (!ids.length) return [];
  const U = unreadExpr(p), msg = messageFilters(q, range);
  const where = [NOT_JUNK, ...msg.where, ...(q.unread ? [`${U}=1`] : [])];
  const { results } = await env.DB.prepare(
    `SELECT ${COLS(U)} FROM mail_messages m JOIN mail_accounts a ON a.id=m.account_id WHERE m.account_id=? AND m.id IN (${ids.map(() => "?").join(",")}) AND ${where.join(" AND ")} ORDER BY ${ORDER}`,
  ).bind(account, ...ids, ...msg.binds).all<MailRow>();
  return results;
}

const timeout = <T>(work: Promise<T>, ms: number, what: string) =>
  Promise.race([work, new Promise<never>((_, reject) => setTimeout(() => reject(new Error(`${what} took longer than ${ms} ms`)), ms))]);

/** The upstream tier: every account the caller may read whose provider has a search, in parallel; up to `limit` hits each. */
async function upstreamSearch(env: Env, p: Principal, q: CocoQuery, raw: string, limit: number, container: string | null, tz: string, ms: number) {
  // Providers get the words as typed (their own matching rules); the filters use the folded query.
  const typed = parse(raw, SEARCH_KEYS, { fold: false });
  const acc = accountFilters(q, container);
  const { results: accounts } = await env.DB.prepare(
    `SELECT a.id FROM mail_accounts a WHERE a.status='ok' AND a.provider NOT IN ('domain','proton')${acc.where.map((w) => ` AND ${w}`).join("")}${accountClause(p, "a.id")}`,
  ).bind(...acc.binds).all<{ id: number }>();
  const range = dateRange(q, tz);
  const found = await Promise.all(accounts.map((a) =>
    timeout(remoteSearch(env, p, a.id, typed, limit, range), ms, `search in account ${a.id}`)
      .catch((e) => { console.error("upstream search failed", a.id, String(e)); return [] as MailRow[]; })));
  const tiers = q.extra.tier;
  const rows = found.flat().filter((r) => !tiers?.length || tiers.includes(r.tier));
  return (await unrest(env, rows)).map(mailItem);
}

type MailEnv = { Bindings: Env; Variables: AppVars };

/** `Name <a@b>` → name and address. */
function mailbox(text: string): Person {
  const m = text.match(/^\s*"?(.*?)"?\s*<([^<>]+)>\s*$/);
  return m ? { name: m[1] || m[2], addresses: [m[2]] } : { name: text.trim(), addresses: [text.trim()] };
}

/** The senders of the newest mail the caller may read: what `find_person` knows besides the client's contacts. */
async function knownPeople(env: Env, p: Principal): Promise<Person[]> {
  const { results } = await env.DB.prepare(
    `SELECT m.from_addr FROM mail_messages m WHERE m.from_addr NOT LIKE 'enc:%' AND m.from_addr<>'' AND ${NOT_JUNK}${accountClause(p, "m.account_id")}
     GROUP BY m.from_addr ORDER BY MAX(m.internal_date) DESC LIMIT ${PEOPLE}`,
  ).all<{ from_addr: string }>();
  return results.map((r) => mailbox(r.from_addr));
}

/** The text of one found mail (from R2 or the provider), for the agentic search's `read` tool. */
async function readText(env: Env, p: Principal, item: CocoItem): Promise<string | null> {
  const account = Number(item.container);
  if (!allowedAccount(p, account)) return null;
  const m = (await P.readMessage(env, account, String(item.data.id))) as { text?: string; html?: string };
  return m.text?.trim() || (m.html ?? "").replace(/<(style|script)[\s\S]*?<\/\1>|<[^>]+>/gi, " ").replace(/&nbsp;/gi, " ").replace(/\s+/g, " ").trim() || null;
}

export const searchAdapter: AgentSearchAdapter<MailEnv> = {
  noun: "e-mail",
  extraKeys: SEARCH_KEYS,
  index: async (q, { c, ...options }) => (await searchPages(c.env, c.get("p"), [q], options))[0],
  indexAll: (queries, { c, ...options }) => searchPages(c.env, c.get("p"), queries, { ...options, cursor: null }),
  upstream: (q, { c, raw, limit, container, tz, timeoutMs }) => upstreamSearch(c.env, c.get("p"), q, raw, limit, container, tz, timeoutMs ?? UPSTREAM_TIMEOUT_MS),
  people: ({ c }) => knownPeople(c.env, c.get("p")),
  read: async (item, { c }) => {
    const text = await readText(c.env, c.get("p"), item);
    return text ? { text } : null;
  },
};

/** Initial load: newest ~1000 inbox messages per account, in small resumable steps driven by the cron. */
export async function initialLoad(env: Env, accounts = 3, rounds = 6, target = 1000) {
  const { results } = await env.DB.prepare("SELECT id FROM mail_accounts WHERE bf_done=0 AND status='ok' AND provider!='domain' ORDER BY id LIMIT ?").bind(accounts).all<{ id: number }>();
  for (const a of results) {
    try {
      for (let i = 0; i < rounds; i++) {
        const s = await env.DB.prepare(`SELECT COUNT(*) AS n, MIN(internal_date) AS old FROM mail_messages WHERE account_id=? AND labels LIKE '%"INBOX"%'`).bind(a.id).first<{ n: number; old: number | null }>();
        if ((s?.n ?? 0) >= target) { await env.DB.prepare("UPDATE mail_accounts SET bf_done=1 WHERE id=?").bind(a.id).run(); break; }
        const got = await P.backfill(env, a.id, "INBOX", s?.old ?? Date.now(), 25);
        const after = await env.DB.prepare(`SELECT COUNT(*) AS n FROM mail_messages WHERE account_id=? AND labels LIKE '%"INBOX"%'`).bind(a.id).first<{ n: number }>();
        if ((after?.n ?? 0) > (s?.n ?? 0)) await announce(env, { type: "mailbox", accountId: a.id });
        if (got === 0) { await env.DB.prepare("UPDATE mail_accounts SET bf_done=1 WHERE id=?").bind(a.id).run(); break; } // mailbox exhausted
        if ((after?.n ?? 0) <= (s?.n ?? 0)) { // no progress
          const f = await env.DB.prepare("UPDATE mail_accounts SET bf_fail=bf_fail+1 WHERE id=? RETURNING bf_fail").bind(a.id).first<{ bf_fail: number }>();
          if ((f?.bf_fail ?? 0) >= 5) await env.DB.prepare("UPDATE mail_accounts SET bf_done=2 WHERE id=?").bind(a.id).run();
          break;
        }
      }
    } catch (e) {
      console.error("initial load failed for account", a.id, e);
      const f = await env.DB.prepare("UPDATE mail_accounts SET bf_fail=bf_fail+1 WHERE id=? RETURNING bf_fail").bind(a.id).first<{ bf_fail: number }>();
      if ((f?.bf_fail ?? 0) >= 5) await env.DB.prepare("UPDATE mail_accounts SET bf_done=2 WHERE id=?").bind(a.id).run();
    }
  }
}
