// New mail and notices to the phones, over the transport each one chose (@coco/push, docs/mail/API.md §6b): the
// registration kept per Coco Auth session, and the checks before anything leaves. docs/SHARED.md §5
import { deliver, endPush, hubFor, keepContainers, type PushRegistration, type PushTarget, type PushTransport } from "@coco/push";
import { itemPush, type CocoItem } from "@coco/items";
import type { Env } from "./types";
import { JUST_ARRIVED_MS, unrest, type Row } from "./rows";
import { APP, OWNER, PERSON_COLS, accountClause, allowedAccount, personPrincipal, unreadExpr, type PersonRow, type Principal } from "./keys";

/**
 * Phones whose session hasn't called us for this long get no pushes: a Coco Auth session unused for 30 days is dead
 * (refresh tokens expire), so a phone signed out or revoked elsewhere stops receiving mail previews after this at the
 * latest. Every push also asks Coco Auth that the session is still live, and disabled users and users without the mail
 * app are cut off at once (reachable, below).
 */
export const PUSH_MAX_IDLE_MS = 30 * 86_400_000;
/** A device is told about a message once within this time. */
const PUSH_ONCE_MS = 6 * 3_600_000;
/** New messages pushed to a device for one batch of arrivals. */
const PUSH_BATCH = 5;
/** Messages one GET /api/device/new returns. */
const NEW_MAX = 20;

type Device = { session_id: string; auth_user_id: number; transport: PushTransport; token: string | null; preview: number };
const COLS = "session_id,auth_user_id,transport,token,preview";

const targetOf = (d: Device): PushTarget => ({ id: d.session_id, sessionId: d.session_id, transport: d.transport, token: d.token });

async function devices(env: Env, where: string, ...binds: (string | number)[]): Promise<Device[]> {
  return (await env.DB.prepare(`SELECT ${COLS} FROM mail_devices WHERE ${where}`).bind(...binds).all<Device>()).results;
}

/** Diagnostics: every register / send / drop is recorded (last 300 rows) so "why no push?" can be answered from data. */
const deviceTag = (session: string) => session.slice(0, 10) + "…" + session.slice(-4);
export async function pushLog(env: Env, session: string | null, event: string, detail = "") {
  await env.DB.batch([
    env.DB.prepare("INSERT INTO mail_push_log (ts,device,event,detail) VALUES (?,?,?,?)").bind(Date.now(), session ? deviceTag(session) : null, event, detail.slice(0, 300)),
    env.DB.prepare("DELETE FROM mail_push_log WHERE id < (SELECT MAX(id) FROM mail_push_log) - 300"),
  ]).catch(() => {});
}

// ---------- registration ----------

/** The phone of this session chose how it gets its pushes. What it used before ends. */
export async function setPush(env: Env, who: { sessionId: string; userId: number }, push: PushRegistration, preview: boolean) {
  const [before] = await devices(env, "session_id=?", who.sessionId);
  const now = Date.now();
  await env.DB.batch([
    // One address is one phone: an earlier sign-in on it lets go.
    env.DB.prepare("DELETE FROM mail_devices WHERE token=? AND session_id<>?").bind(push.token, who.sessionId),
    // Phones that let go before signing out leave a row behind.
    env.DB.prepare("DELETE FROM mail_devices WHERE transport='none' AND last_seen<=?").bind(now - PUSH_MAX_IDLE_MS),
    env.DB.prepare(
      `INSERT INTO mail_devices (session_id,auth_user_id,transport,token,preview,created_at,last_seen) VALUES (?,?,?,?,?,?,?)
       ON CONFLICT(session_id) DO UPDATE SET auth_user_id=excluded.auth_user_id, transport=excluded.transport,
         token=excluded.token, preview=excluded.preview, last_seen=excluded.last_seen`,
    ).bind(who.sessionId, who.userId, push.transport, push.token, preview ? 1 : 0, now, now),
  ]);
  if (before && before.transport !== push.transport) await endPush(env, targetOf(before));
  await pushLog(env, who.sessionId, "register", `user:${who.userId} ${push.transport}`);
}

/** These phones get nothing more until they register again. One that registered anew in the meantime is left alone. */
async function dropPush(env: Env, phones: Device[]) {
  if (!phones.length) return;
  const dropped = await env.DB.batch(
    phones.map((d) => env.DB.prepare("DELETE FROM mail_devices WHERE session_id=? AND transport=? AND token IS ?").bind(d.session_id, d.transport, d.token)),
  );
  await Promise.all(phones.filter((_, i) => dropped[i].meta.changes > 0).map((d) => endPush(env, targetOf(d))));
}

/** Every phone of a user whose sessions just ended. */
export async function dropUserPush(env: Env, authUserId: number) {
  await dropPush(env, await devices(env, "auth_user_id=?", authUserId));
}

/** The current principal of each Coco Auth user: null = gone or disabled, "skip" = may not use mail now. */
export async function principals(env: Env, ids: number[]): Promise<Map<number, Principal | null | "skip">> {
  const out = new Map<number, Principal | null | "skip">();
  if (!ids.length) return out;
  const users = new Map((await env.AUTH.getUsers(ids)).map((u) => [u.id, u]));
  const { results: people } = await env.DB.prepare(`SELECT ${PERSON_COLS} FROM mail_people WHERE auth_user_id IN (SELECT value FROM json_each(?))`)
    .bind(JSON.stringify(ids)).all<PersonRow>();
  const byAuth = new Map(people.map((r) => [r.auth_user_id, r]));
  for (const id of ids) {
    const u = users.get(id);
    if (!u || u.disabled) out.set(id, null);
    else if (!u.apps.includes(APP)) out.set(id, "skip");
    else if (u.kind === "owner") out.set(id, OWNER(u.username));
    else { const r = byAuth.get(id); out.set(id, r ? personPrincipal(r, "member", u.username) : "skip"); }
  }
  return out;
}

/**
 * What users may read may have shrunk (a grant changed, a mail account went): items still waiting for their phones from
 * accounts they can't read any more are forgotten. Throws when that failed, so that the change gets repeated.
 */
export async function trimPush(env: Env, authUserId?: number) {
  const phones = authUserId === undefined ? await devices(env, "transport<>'none'") : await devices(env, "transport<>'none' AND auth_user_id=?", authUserId);
  if (!phones.length) return;
  const who = await principals(env, [...new Set(phones.map((d) => d.auth_user_id))]);
  const accounts = (await env.DB.prepare("SELECT id FROM mail_accounts").all<{ id: number }>()).results.map((r) => r.id);
  await Promise.all(phones.map((d) => {
    const p = who.get(d.auth_user_id);
    const readable = p && p !== "skip" && p.scopes.has("read") ? accounts.filter((id) => allowedAccount(p, id)) : [];
    return keepContainers(env, targetOf(d), readable.map(String));
  }));
}

/**
 * The phones that may get something now, each with its user's principal. A phone whose session ended, or whose user is
 * disabled or gone, is dropped; one whose user may not use mail keeps its registration and nothing that waited.
 */
async function reachable(env: Env): Promise<{ d: Device; p: Principal }[]> {
  const rows = await devices(env, "transport<>'none' AND last_seen>?", Date.now() - PUSH_MAX_IDLE_MS);
  if (!rows.length) return [];
  const alive = new Set((await env.AUTH.liveCredentials({ sessionIds: rows.map((d) => d.session_id) })).sessionIds);
  const who = await principals(env, [...new Set(rows.map((d) => d.auth_user_id))]);
  const out: { d: Device; p: Principal }[] = [], dead: Device[] = [];
  for (const d of rows) {
    const k = `user:${d.auth_user_id}`, p = who.get(d.auth_user_id);
    if (!p || !alive.has(d.session_id)) {
      dead.push(d);
      await pushLog(env, d.session_id, "drop", !p ? `${k} disabled or gone` : `${k}: the session of this device has ended`);
    } else if (p === "skip") {
      await pushLog(env, d.session_id, "skip", `${k} may not use mail`);
      await keepContainers(env, targetOf(d), []).catch((e) => console.error("forgetting waiting items failed", String(e)));
    } else out.push({ d, p });
  }
  await dropPush(env, dead);
  return out;
}

/** One push to one phone, logged. `gone`: its registration is dead and has been dropped. */
async function send(env: Env, d: Device, data: Record<string, string>, detail: string): Promise<{ ok: boolean; gone: boolean }> {
  let ok = false;
  const gone = await deliver(env, [targetOf(d)], data, async (_, r) => {
    ok = r.ok;
    await pushLog(env, d.session_id, r.ok ? "sent" : `${d.transport}-error`, r.ok ? detail : r.error);
  });
  if (gone.length) await dropPush(env, [d]);
  return { ok, gone: gone.length > 0 };
}

// ---------- new mail ----------

type MailRow = Row & { account_email: string; account_tier: string; stored_at: number };

/** Inbox mail matching `where` that this principal may read and that is unread from its point of view, as things are now. */
async function unreadInbox(env: Env, p: Principal, where: string, binds: (string | number)[], tail = "ORDER BY m.internal_date") {
  return env.DB.prepare(
    `SELECT m.*, a.email AS account_email, a.tier AS account_tier FROM mail_messages m JOIN mail_accounts a ON a.id=m.account_id
     WHERE ${where} AND m.labels LIKE '%"INBOX"%' AND ${unreadExpr(p)}=1${accountClause(p, "m.account_id")} ${tail}`,
  ).bind(...binds);
}

/** New inbox mail as a push item (docs/SHARED.md §5): `data` carries ids and flags only, the content rides in title/who/snippet. */
function newMailItem(m: MailRow): CocoItem {
  return {
    app: "mail",
    id: `${m.account_id}:${m.id}`,
    container: String(m.account_id),
    containerName: m.account_email,
    thread: `${m.account_id}:${m.thread_id}`,
    date: m.internal_date,
    title: String(m.subject ?? ""),
    who: String(m.from_addr ?? ""),
    snippet: m.snippet ?? "",
    unread: true,
    fromMe: false,
    data: { account_id: m.account_id, account_email: m.account_email, id: m.id, thread_id: m.thread_id, internal_date: m.internal_date, tier: m.account_tier },
  };
}

const payloads = async (env: Env, rows: MailRow[], preview: boolean) => (await unrest(env, rows)).map((m) => itemPush(newMailItem(m), { preview }));

/**
 * Called for mail that has just arrived in an inbox. Sends one push per message to every phone that may see it and for
 * whom it is still unread, once, at most {@link PUSH_BATCH} per phone.
 */
export async function notifyNewMail(env: Env, accountId: number, fresh: Row[]) {
  if (!fresh.length) return;
  const phones = await reachable(env);
  if (!phones.length) { await pushLog(env, null, "skip", `new mail in account ${accountId} but no phone to push to`); return; }
  await env.DB.prepare("DELETE FROM mail_pushed WHERE at<=?").bind(Date.now() - PUSH_ONCE_MS).run();
  const ids = JSON.stringify(fresh.map((r) => r.id));
  await Promise.all(phones.map(async ({ d, p }) => {
    const k = `user:${d.auth_user_id}`;
    if (!allowedAccount(p, accountId) || !p.scopes.has("read")) { await pushLog(env, d.session_id, "skip", `account ${accountId} not allowed for ${k}`); return; }
    const query = await unreadInbox(env, p, "m.account_id=? AND m.id IN (SELECT value FROM json_each(?))", [accountId, ids]);
    const mine = (await query.all<MailRow>()).results;
    if (!mine.length) { await pushLog(env, d.session_id, "skip", `nothing unread for ${k} (agent baseline or already read)`); return; }
    const data = await payloads(env, mine, !!d.preview);
    let tried = 0;
    for (let i = 0; i < mine.length && tried < PUSH_BATCH; i++) {
      // Claimed before sending, so that a concurrent announcement of the same mail leaves it to us; nothing is claimed
      // for a phone that has let go or chosen another way meanwhile.
      const key = [d.session_id, accountId, mine[i].id] as const;
      const claimed = await env.DB.prepare(
        `INSERT INTO mail_pushed (session_id,account_id,msg_id,at) SELECT session_id,?,?,? FROM mail_devices WHERE session_id=? AND transport=? AND token IS ?
         ON CONFLICT(session_id,account_id,msg_id) DO NOTHING RETURNING at`,
      ).bind(accountId, mine[i].id, Date.now(), d.session_id, d.transport, d.token).first();
      if (!claimed) continue;
      tried++;
      const r = await send(env, d, data[i], `account ${accountId} msg ${mine[i].id}`);
      if (r.gone) return;
      if (!r.ok) await env.DB.prepare("DELETE FROM mail_pushed WHERE session_id=? AND account_id=? AND msg_id=?").bind(...key).run();
    }
  }));
}

/** A data message to every phone of the owner (system notices such as the storage warning). */
export const notifyOwner = (env: Env, data: Record<string, string>) => notify(env, data, (_, p) => p.kind === "owner");
/** The same to every phone of one user. */
export const notifyUser = (env: Env, userId: number, data: Record<string, string>) => notify(env, data, (d) => d.auth_user_id === userId);

async function notify(env: Env, data: Record<string, string>, to: (d: Device, p: Principal) => boolean) {
  for (const { d, p } of await reachable(env)) if (to(d, p)) await send(env, d, data, `notice ${data.notice ?? ""}`);
}

/**
 * Before a socket phone gets what waited for it: mail read, moved or deleted since, or no longer readable by its user,
 * must not surprise anyone, so it is forgotten.
 */
export async function discardStale(env: Env, sessionId: string, p: Principal) {
  const hub = hubFor(env, sessionId);
  const waiting = await hub.waiting(sessionId);
  if (!waiting.length) return;
  let current: string[] = [];
  if (p.scopes.has("read")) {
    const query = await unreadInbox(
      env, p,
      "(m.account_id, m.id) IN (SELECT CAST(substr(value, 1, instr(value, ':') - 1) AS INTEGER), substr(value, instr(value, ':') + 1) FROM json_each(?))",
      [JSON.stringify(waiting)],
    );
    current = (await query.all<MailRow>()).results.map((m) => `${m.account_id}:${m.id}`);
  }
  const keep = new Set(current);
  const stale = waiting.filter((id) => !keep.has(id));
  if (stale.length) await hub.discard(sessionId, stale);
}

/**
 * For a phone that checks by itself (GET /api/device/new): the unread inbox mail stored after `since`, as the pushes it
 * would have been, oldest first. `now` is what to pass as `since` next time; without `since` there is only `now`. When
 * there is more than {@link NEW_MAX}, `now` stops at the last one returned, so the next call goes on from there.
 */
export async function newSince(env: Env, p: Principal, preview: boolean, since: number | null): Promise<{ now: number; items: Record<string, string>[] }> {
  // Whatever is stored after this has a later stored_at: the database's clock less one millisecond (mail may still be
  // stored within this very one), and never behind the last stored message.
  const clock = env.DB.prepare(
    `SELECT MAX(CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER) - 1, COALESCE((SELECT MAX(stored_at) FROM mail_messages), 0)) AS now`,
  );
  if (since === null || !p.scopes.has("read")) return { now: (await clock.first<{ now: number }>())!.now, items: [] };
  // Only genuinely new mail, as for pushes: the first sync of an old mailbox stores thousands of old messages.
  const query = await unreadInbox(env, p, `m.stored_at>? AND m.internal_date>m.stored_at-${JUST_ARRIVED_MS}`, [since], `ORDER BY m.stored_at LIMIT ${NEW_MAX}`);
  const [time, found] = await env.DB.batch<{ now: number } | MailRow>([clock, query]);
  const rows = found.results as MailRow[];
  const now = rows.length === NEW_MAX ? rows[NEW_MAX - 1].stored_at : (time.results[0] as { now: number }).now;
  return { now, items: await payloads(env, rows, preview) };
}

/** Whether this session's notifications show content (the default until it says otherwise). */
export const previewOf = async (env: Env, sessionId: string) => (await devices(env, "session_id=?", sessionId))[0]?.preview !== 0;

/** The transport this session's phone registered, if any. */
export const transportOf = async (env: Env, sessionId: string) => (await devices(env, "session_id=?", sessionId))[0]?.transport;
