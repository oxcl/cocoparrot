import { needsReconnect } from "../hub";
import type { Env, NativeFolder, FolderPage } from "../types";
import { renameMessage, upsertRows, type Row } from "../rows";
import { encryptString, decryptString, base64url, hex, sha256 } from "@coco/worker-kit";
import { buildMime, type CalendarOut, type OutAttachment } from "../mime";
import { Imap, type FetchItem } from "./proto";
import { parseHeaders, parseMessage, extractPart } from "./mime";
import { smtpSend } from "./smtp";
import { recipients } from "../addresses";
import type { Security } from "./conn";
import type { CocoQuery, DateRange } from "@coco/items";
import { imapCriteria, imapFoldersFor } from "../providerquery";

export interface ImapCfg {
  host: string; port: number; security: Security; user: string; pass: string;
  smtp: { host: string; port: number; security: Security; user: string; pass: string };
  appendSent: boolean; // false for providers that file sent mail themselves (Gmail, Outlook, Yahoo, iCloud...)
}
interface FolderState { name: string; label: string; uv: number; uidnext: number; messages: number; unseen: number }
interface State { folders: Record<string, FolderState>; lastList: number; lastOther: number; lastReconcile: number }

const SKIP = new Set(["\\noselect", "\\nonexistent", "\\all", "\\flagged", "\\important"]);
const NAME_LABEL: [RegExp, string][] = [[/^inbox$/i, "INBOX"], [/^(sent|sent items|sent mail|gesendet|envoy)/i, "SENT"], [/^(drafts?|entw)/i, "DRAFT"], [/^(trash|deleted|bin|papierkorb|corbeille)/i, "TRASH"], [/^(junk|spam)/i, "SPAM"], [/^archive/i, "ARCHIVE"]];
const ATTR_LABEL: Record<string, string> = { "\\sent": "SENT", "\\drafts": "DRAFT", "\\trash": "TRASH", "\\junk": "SPAM", "\\archive": "ARCHIVE" };

const key = (name: string) => base64url(new TextEncoder().encode(name));
const msgId = (k: string, uv: number, uid: number) => `${k}.${uv}.${uid}`;
const parseId = (id: string) => { const [k, uv, uid] = id.split("."); return { k, uv: Number(uv), uid: Number(uid) }; };

export async function loadCfg(env: Env, id: number): Promise<ImapCfg> {
  const r = await env.DB.prepare("SELECT imap_config FROM mail_accounts WHERE id=?").bind(id).first<{ imap_config: string | null }>();
  if (!r?.imap_config) throw new Error("not an IMAP account");
  return JSON.parse(await decryptString(env.TOKEN_ENC_KEY, r.imap_config));
}
export const sealCfg = (env: Env, cfg: ImapCfg) => encryptString(env.TOKEN_ENC_KEY, JSON.stringify(cfg));
async function loadState(env: Env, id: number): Promise<State> {
  const r = await env.DB.prepare("SELECT imap_state FROM mail_accounts WHERE id=?").bind(id).first<{ imap_state: string | null }>();
  return r?.imap_state ? JSON.parse(r.imap_state) : { folders: {}, lastList: 0, lastOther: 0, lastReconcile: 0 };
}
const saveState = (env: Env, id: number, s: State) => env.DB.prepare("UPDATE mail_accounts SET imap_state=? WHERE id=?").bind(JSON.stringify(s), id).run();

export async function open(cfg: ImapCfg) {
  const im = await Imap.open(cfg.host, cfg.port, cfg.security);
  try { await im.login(cfg.user, cfg.pass); } catch (e) { await im.logout(); throw e; }
  return im;
}

async function discover(im: Imap, st: State) {
  const found: Record<string, FolderState> = {};
  for (const f of await im.list()) {
    if (f.attrs.some((a) => SKIP.has(a))) continue;
    const label = f.attrs.map((a) => ATTR_LABEL[a]).find(Boolean) ?? NAME_LABEL.find(([re]) => re.test(f.name.split(/[/.]/).pop() ?? f.name))?.[1] ?? "OTHER";
    const k = key(f.name);
    found[k] = st.folders[k] ?? { name: f.name, label, uv: 0, uidnext: 1, messages: 0, unseen: 0 };
    found[k].label = label;
  }
  const entries = Object.entries(found).slice(0, 25);
  st.folders = Object.fromEntries(entries);
  st.lastList = Date.now();
}

const HDR = "(UID FLAGS INTERNALDATE BODY.PEEK[HEADER.FIELDS (FROM TO CC SUBJECT DATE MESSAGE-ID IN-REPLY-TO REFERENCES)])";

async function threadOf(h: Record<string, string>) {
  const ref = (h["references"]?.match(/<[^>]+>/)?.[0]) ?? (h["in-reply-to"]?.match(/<[^>]+>/)?.[0]) ?? h["message-id"] ?? "";
  if (!ref) return null;
  return hex((await sha256(ref.toLowerCase())).slice(0, 8));
}
const labelsFor = (label: string, flags: string[]) => {
  const l = [label];
  if (!flags.includes("\\seen") && label !== "DRAFT") l.push("UNREAD");
  if (flags.includes("\\flagged")) l.push("STARRED");
  return l;
};

async function toRow(accountId: number, k: string, f: FolderState, it: FetchItem): Promise<Row> {
  const h = it.body ? parseHeaders(it.body) : {};
  const unread = !it.flags.includes("\\seen") && f.label !== "DRAFT" ? 1 : 0;
  const date = Date.parse(h["date"] ?? "") || it.internalDate || Date.now();
  return {
    account_id: accountId, id: msgId(k, f.uv, it.uid), thread_id: (await threadOf(h)) ?? msgId(k, f.uv, it.uid),
    internal_date: Math.min(date, Date.now() + 86400_000), subject: h["subject"] ?? "", from_addr: h["from"] ?? null, to_addr: h["to"] ?? null,
    snippet: "", labels: JSON.stringify(labelsFor(f.label, it.flags)), unread,
  };
}

async function fetchHeaders(env: Env, im: Imap, accountId: number, k: string, f: FolderState, set: string) {
  const items = await im.fetch(set, HDR, true);
  if (!items.length) return 0;
  await upsertRows(env, await Promise.all(items.map((it) => toRow(accountId, k, f, it))));
  return items.length;
}

const lastPoll = new Map<number, number>();

export async function imapSync(env: Env, id: number, opts: { force?: boolean } = {}): Promise<{ changed: number; deleted: number }> {
  if (!opts.force && Date.now() - (lastPoll.get(id) ?? 0) < 20_000) return { changed: 0, deleted: 0 };
  lastPoll.set(id, Date.now());
  const cfg = await loadCfg(env, id);
  const st = await loadState(env, id);
  let im: Imap;
  try { im = await open(cfg); } catch (e) {
    if (/login failed|AUTHENTICATIONFAILED|authentication/i.test(String((e as Error).message))) await needsReconnect(env, id, String((e as Error).message).slice(0, 300));
    throw e;
  }
  let changed = 0, deleted = 0;
  try {
    const first = !Object.keys(st.folders).length;
    if (first || opts.force || Date.now() - st.lastList > 10 * 60_000) await discover(im, st);
    const doOthers = first || opts.force || Date.now() - st.lastOther > 10 * 60_000;
    const doReconcile = first || opts.force || Date.now() - st.lastReconcile > 10 * 60_000;
    for (const [k, f] of Object.entries(st.folders)) {
      if (f.label !== "INBOX" && !doOthers) continue;
      const s = await im.status(f.name);
      const uvChanged = f.uv && f.uv !== s.uidvalidity;
      if (uvChanged) { // UIDs were reset: the old rows can't be trusted
        const r = await env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id LIKE ?").bind(id, `${k}.%`).run();
        deleted += r.meta.changes ?? 0; f.uidnext = 1;
      }
      const prev = { messages: f.messages, unseen: f.unseen };
      f.uv = s.uidvalidity;
      if (s.uidnext > f.uidnext) {
        const lo = f.uidnext > 1 ? f.uidnext : Math.max(1, s.uidnext - 15); // first sight: newest ~15 UIDs only
        await im.select(f.name, true);
        changed += await fetchHeaders(env, im, id, k, f, `${lo}:*`);
      }
      f.uidnext = Math.max(f.uidnext, s.uidnext);
      const countsMoved = prev.messages !== s.messages || prev.unseen !== s.unseen;
      if (countsMoved || doReconcile) { const r = await reconcile(im, env, id, k, f); changed += r.changed; deleted += r.deleted; }
      f.messages = s.messages; f.unseen = s.unseen;
    }
    if (doOthers) st.lastOther = Date.now();
    if (doReconcile) st.lastReconcile = Date.now();
    await saveState(env, id, st);
  } finally { await im.logout(); }
  return { changed, deleted };
}

/** Compare the newest ~300 UIDs on the server with what we hold: refresh flags, drop what disappeared. */
async function reconcile(im: Imap, env: Env, id: number, k: string, f: FolderState) {
  let changed = 0, deleted = 0;
  const sel = await im.select(f.name, true);
  if (!sel.exists) {
    const r = await env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id LIKE ?").bind(id, `${k}.${f.uv}.%`).run();
    return { changed, deleted: r.meta.changes ?? 0 };
  }
  const lo = Math.max(1, f.uidnext - 300);
  const server = new Map((await im.fetch(`${lo}:*`, "(UID FLAGS)", true)).map((i) => [i.uid, i.flags]));
  const { results } = await env.DB.prepare("SELECT id, labels, unread FROM mail_messages WHERE account_id=? AND id LIKE ?").bind(id, `${k}.${f.uv}.%`).all<{ id: string; labels: string; unread: number }>();
  const stmts: D1PreparedStatement[] = [];
  for (const r of results) {
    const uid = parseId(r.id).uid;
    if (uid < lo) continue;
    const flags = server.get(uid);
    if (!flags) { stmts.push(env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(id, r.id)); deleted++; continue; }
    const labels = JSON.stringify(labelsFor(f.label, flags)), unread = labels.includes('"UNREAD"') ? 1 : 0;
    if (labels !== r.labels || unread !== r.unread) { stmts.push(env.DB.prepare("UPDATE mail_messages SET labels=?, unread=? WHERE account_id=? AND id=?").bind(labels, unread, id, r.id)); changed++; }
  }
  for (let i = 0; i < stmts.length; i += 50) await env.DB.batch(stmts.slice(i, i + 50));
  return { changed, deleted };
}

export async function imapBackfill(env: Env, id: number, label: string, _beforeMs: number, n: number): Promise<number> {
  const st = await loadState(env, id);
  const cfg = await loadCfg(env, id);
  const folders = Object.entries(st.folders).filter(([, f]) => f.label === label);
  if (!folders.length) return 0;
  const im = await open(cfg);
  let total = 0;
  try {
    for (const [k, f] of folders) {
      const min = await env.DB.prepare("SELECT MIN(CAST(substr(id, length(?)+1) AS INTEGER)) AS m FROM mail_messages WHERE account_id=? AND id LIKE ?").bind(`${k}.${f.uv}.`, id, `${k}.${f.uv}.%`).first<{ m: number | null }>();
      let hi = (min?.m ?? f.uidnext) - 1;
      while (hi >= 1 && total < n) {
        const lo = Math.max(1, hi - (n - total) * 2 + 1); // UIDs can be sparse; widen until we have enough or hit UID 1
          await im.select(f.name, true);
        total += await fetchHeaders(env, im, id, k, f, `${lo}:${hi}`);
        hi = lo - 1;
      }
    }
  } finally { await im.logout(); }
  return total;
}

async function fetchRaw(im: Imap, name: string, uid: number): Promise<{ raw: Uint8Array; flags: string[] }> {
  await im.select(name, true);
  const it = (await im.fetch(String(uid), "(UID FLAGS BODY.PEEK[])", true))[0];
  if (!it?.body) throw new Error("message not found on server");
  return { raw: it.body, flags: it.flags };
}
async function folderOf(env: Env, id: number, mid: string) {
  const { k, uid } = parseId(mid);
  const f = (await loadState(env, id)).folders[k];
  if (!f) throw new Error("unknown folder");
  return { k, f, uid };
}

export async function imapRead(env: Env, id: number, mid: string) {
  const { f, uid } = await folderOf(env, id, mid);
  const im = await open(await loadCfg(env, id));
  let raw: Uint8Array, flags: string[];
  try { ({ raw, flags } = await fetchRaw(im, f.name, uid)); } finally { await im.logout(); }
  const m = parseMessage(raw), h = m.headers;
  const row = await env.DB.prepare("SELECT thread_id FROM mail_messages WHERE account_id=? AND id=?").bind(id, mid).first<{ thread_id: string }>();
  return {
    id: mid, threadId: row?.thread_id ?? mid, labels: labelsFor(f.label, flags),
    subject: h["subject"] ?? "", from: h["from"] ?? "", to: h["to"] ?? "", cc: h["cc"] ?? "", date: h["date"] ?? "", messageId: h["message-id"] ?? "", replyTo: h["reply-to"] ?? "", references: h["references"] ?? "",
    text: m.text, html: m.html, attachments: m.attachments, inline: m.inline, calendar: m.calendar,
    listUnsubscribe: h["list-unsubscribe"] ?? "", listUnsubscribePost: h["list-unsubscribe-post"] ?? "",
  };
}

export async function imapAttachment(env: Env, id: number, mid: string, attId: string) {
  const { f, uid } = await folderOf(env, id, mid);
  const im = await open(await loadCfg(env, id));
  let raw: Uint8Array;
  try { ({ raw } = await fetchRaw(im, f.name, uid)); } finally { await im.logout(); }
  const p = extractPart(raw, attId);
  if (!p) throw new Error("attachment not found");
  return p;
}

const FOLDER_FOR: Record<string, string> = { INBOX: "INBOX", TRASH: "TRASH", SPAM: "SPAM", ARCHIVE: "ARCHIVE", SENT: "SENT", DRAFT: "DRAFT" };

/** Answers the message's id: another one when it went to another folder, null when the server doesn't say which. */
export async function imapModify(env: Env, id: number, mid: string, add: string[], remove: string[]): Promise<string | null> {
  const st = await loadState(env, id);
  const { k, f, uid } = await folderOf(env, id, mid);
  const im = await open(await loadCfg(env, id));
  try {
    await im.select(f.name);
    if (remove.includes("UNREAD")) await im.store(uid, "+FLAGS.SILENT", ["\\Seen"]);
    if (add.includes("UNREAD")) await im.store(uid, "-FLAGS.SILENT", ["\\Seen"]);
    if (add.includes("STARRED")) await im.store(uid, "+FLAGS.SILENT", ["\\Flagged"]);
    if (remove.includes("STARRED")) await im.store(uid, "-FLAGS.SILENT", ["\\Flagged"]);
    const destLabel = add.find((l) => FOLDER_FOR[l] && l !== "DRAFT") ?? (remove.includes("INBOX") ? "ARCHIVE" : undefined);
    if (destLabel && destLabel !== f.label) {
      const found = Object.entries(st.folders).find(([, x]) => x.label === destLabel);
      if (!found) throw new Error(`this mailbox has no ${destLabel.toLowerCase()} folder`);
      const [destKey, dest] = found;
      const at = await im.move(uid, dest.name);
      const now = at && msgId(destKey, at.uidvalidity, at.uid);
      if (now) await renameMessage(env, id, mid, now);
      else await env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(id, mid).run();
      lastPoll.delete(id);
      await imapSync(env, id, { force: true }); // pick up the moved message under its new UID
      return now;
    }
    const it = (await im.fetch(String(uid), "(UID FLAGS)", true))[0];
    if (it) {
      const labels = JSON.stringify(labelsFor(f.label, it.flags));
      await env.DB.prepare("UPDATE mail_messages SET labels=?, unread=? WHERE account_id=? AND id=?").bind(labels, labels.includes('"UNREAD"') ? 1 : 0, id, mid).run();
    }
    return mid;
  } finally { await im.logout(); }
}

export async function imapSend(env: Env, id: number, acc: { email: string }, b: { to: string; cc?: string; bcc?: string; subject: string; text: string; html?: string; inReplyTo?: string; references?: string; attachments?: OutAttachment[]; calendar?: CalendarOut }) {
  const cfg = await loadCfg(env, id);
  const domain = acc.email.split("@")[1] ?? "localhost";
  const messageId = `<${crypto.randomUUID()}@${domain}>`;
  const raw = buildMime({ from: acc.email, to: b.to, cc: b.cc, subject: b.subject, text: b.text, html: b.html, inReplyTo: b.inReplyTo, references: b.references, attachments: b.attachments, calendar: b.calendar, messageId, date: new Date().toUTCString().replace("GMT", "+0000") });
  const { to, cc, bcc } = recipients(b);
  const rcpt = [...new Set([...to, ...cc, ...bcc].map((a) => a.address))];
  await smtpSend(cfg.smtp, acc.email, rcpt, raw);
  if (cfg.appendSent) {
    try {
      const st = await loadState(env, id);
      const sent = Object.values(st.folders).find((x) => x.label === "SENT");
      if (sent) { const im = await open(cfg); try { await im.append(sent.name, ["\\Seen"], new TextEncoder().encode(raw.replace(/\r?\n/g, "\r\n"))); } finally { await im.logout(); } }
    } catch (e) { console.error("append to Sent failed", e); }
    await imapSync(env, id, { force: true }).catch((e) => console.error("sync after send failed", e));
  }
  return { id: messageId };
}

export async function imapKeepAlive(env: Env, id: number) { const im = await open(await loadCfg(env, id)); await im.logout(); }

/** Every mailbox on the server, as it is named there. */
export async function imapFolders(env: Env, id: number): Promise<NativeFolder[]> {
  let st = await loadState(env, id);
  if (!Object.keys(st.folders).length) { await imapSync(env, id, { force: true }); st = await loadState(env, id); }
  const names = new Map(Object.entries(st.folders).map(([k, f]) => [f.name, k]));
  const rank = ["INBOX", "DRAFT", "SENT", "TRASH", "SPAM", "ARCHIVE"];
  return Object.entries(st.folders).map(([k, f]): NativeFolder => {
    const cut = Math.max(f.name.lastIndexOf("/"), f.name.lastIndexOf("."));
    return { id: k, name: f.name, kind: f.label === "OTHER" ? "folder" : "system", label: f.label === "OTHER" ? undefined : f.label, parentId: cut > 0 ? names.get(f.name.slice(0, cut)) ?? null : null };
  }).sort((a, b) => (rank.indexOf(a.label ?? "") < 0 ? 99 : rank.indexOf(a.label ?? "")) - (rank.indexOf(b.label ?? "") < 0 ? 99 : rank.indexOf(b.label ?? "")) || a.name.localeCompare(b.name));
}

/** Newest first, paged by UID (cursor = the lowest UID already returned). */
export async function imapFolderPage(env: Env, id: number, key: string, cursor: string | null, limit: number): Promise<FolderPage> {
  const st = await loadState(env, id);
  const f = st.folders[key];
  if (!f) throw new Error("unknown folder");
  const im = await open(await loadCfg(env, id));
  try {
    const sel = await im.select(f.name, true);
    if (!f.uv) f.uv = sel.uidvalidity;
    const s = await im.status(f.name);
    let hi = cursor ? Number(cursor) - 1 : s.uidnext - 1;
    const ids: string[] = []; let lowest = Infinity;
    while (hi >= 1 && ids.length < limit) {
      const lo = Math.max(1, hi - (limit - ids.length) * 2 + 1); // UIDs can be sparse
      const items = (await im.fetch(`${lo}:${hi}`, HDR, true)).sort((a, b) => b.uid - a.uid).slice(0, limit - ids.length);
      if (items.length) {
        await upsertRows(env, await Promise.all(items.map((it) => toRow(id, key, f, it))));
        for (const it of items) { ids.push(msgId(key, f.uv, it.uid)); lowest = Math.min(lowest, it.uid); }
      }
      hi = ids.length >= limit && items.length ? lowest - 1 : lo - 1;
    }
    return { ids, next: ids.length && lowest > 1 && hi >= 1 ? String(lowest) : null };
  } finally { await im.logout(); }
}

/** IMAP SEARCH in the inbox, archive and sent folders; caches the newest hits and returns their ids. */
export async function imapSearch(env: Env, id: number, q: CocoQuery, n: number, range: DateRange): Promise<string[]> {
  const crit = imapCriteria(q, range);
  const st = await loadState(env, id), cfg = await loadCfg(env, id);
  const wanted = imapFoldersFor(q);
  const folders = Object.entries(st.folders).filter(([, f]) => wanted.includes(f.label));
  if (!folders.length) return [];
  const im = await open(cfg), out: string[] = [];
  try {
    for (const [k, f] of folders) {
      await im.select(f.name, true);
      const uids = (await im.search(crit)).sort((a, b) => b - a).slice(0, n);
      if (!uids.length) continue;
      await fetchHeaders(env, im, id, k, f, uids.join(","));
      out.push(...uids.map((u) => msgId(k, f.uv, u)));
    }
  } finally { await im.logout(); }
  return out;
}
