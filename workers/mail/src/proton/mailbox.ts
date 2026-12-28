import type { Env, NativeFolder, FolderPage } from "../types";
import { upsertRows, type Row } from "../rows";
import { encryptString, fromBase64 } from "@coco/worker-kit";
import { pm, pmBinary, loadState, PmError } from "./api";
import { decryptBody, decryptAttachment } from "./keys";
import { parseMime } from "./mime";

// Proton system label ids -> our (Gmail-style) label names
const ID_TO_LABEL: Record<string, string> = { "0": "INBOX", "3": "TRASH", "4": "SPAM", "6": "ARCHIVE", "7": "SENT", "8": "DRAFT", "10": "STARRED" };
const LABEL_TO_ID: Record<string, string> = Object.fromEntries(Object.entries(ID_TO_LABEL).map(([k, v]) => [v, k]));
const LIST_FOLDERS = ["0", "7", "8", "3", "4", "6"];

interface PMsg {
  ID: string; ConversationID: string; Subject: string; Unread: number; Time: number; LabelIDs: string[];
  Sender?: { Name?: string; Address?: string }; ReplyTos?: { Name?: string; Address?: string }[]; ToList?: { Name?: string; Address?: string }[]; CCList?: { Name?: string; Address?: string }[];
}
const addr = (a?: { Name?: string; Address?: string }) => (a?.Address ? (a.Name && a.Name !== a.Address ? `${a.Name} <${a.Address}>` : a.Address) : "");

/** Subject/sender/recipients are readable by Proton's API but we still keep them encrypted at rest in D1 (prefix "enc:"). */
const rest = async (env: Env, s: string | null) => (s ? "enc:" + (await encryptString(env.TOKEN_ENC_KEY, s)) : null);

async function toRow(env: Env, accountId: number, m: PMsg): Promise<Row> {
  const labels = [...new Set(m.LabelIDs.map((l) => ID_TO_LABEL[l]).filter(Boolean))];
  if (!labels.some((l) => ["INBOX", "TRASH", "SPAM", "ARCHIVE", "SENT", "DRAFT"].includes(l))) labels.push("OTHER");
  if (m.Unread) labels.push("UNREAD");
  return {
    account_id: accountId, id: m.ID, thread_id: m.ConversationID || m.ID, internal_date: (m.Time ?? 0) * 1000,
    subject: await rest(env, m.Subject ?? ""), from_addr: await rest(env, addr(m.Sender) || null),
    to_addr: await rest(env, (m.ToList ?? []).map(addr).filter(Boolean).join(", ") || null),
    snippet: "", labels: JSON.stringify(labels), unread: m.Unread ? 1 : 0,
  };
}

async function list(env: Env, id: number, label: string, n: number, endSec?: number): Promise<PMsg[]> {
  const q = new URLSearchParams({ Page: "0", PageSize: String(n), LabelID: label, Sort: "Time", Desc: "1" });
  if (endSec) q.set("End", String(endSec));
  return (await pm<{ Messages: PMsg[] }>(env, id, `/mail/v4/messages?${q}`)).Messages ?? [];
}

export async function fetchOne(env: Env, id: number, msgId: string): Promise<boolean> {
  try {
    const m = (await pm<{ Message: PMsg }>(env, id, `/mail/v4/messages/${encodeURIComponent(msgId)}`)).Message;
    await upsertRows(env, [await toRow(env, id, m)]);
    return true;
  } catch (e) {
    if (e instanceof PmError && (e.status === 404 || e.status === 422)) { await env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(id, msgId).run(); return false; }
    throw e;
  }
}

const lastPoll = new Map<number, number>();

/** Proton has no push for third parties, so this is polled: cron every 2 min + on request (debounced). Costs one tiny API call when nothing changed and writes nothing. */
export async function protonSync(env: Env, id: number, opts: { force?: boolean } = {}): Promise<{ changed: number; deleted: number }> {
  if (!opts.force && Date.now() - (lastPoll.get(id) ?? 0) < 20_000) return { changed: 0, deleted: 0 };
  lastPoll.set(id, Date.now());
  const acc = await env.DB.prepare("SELECT event_id FROM mail_accounts WHERE id=?").bind(id).first<{ event_id: string | null }>();
  if (!acc?.event_id) return fullSync(env, id);

  let eventId = acc.event_id, changed = 0, deleted = 0;
  for (let i = 0; i < 5; i++) {
    const ev = await pm<any>(env, id, `/core/v4/events/${encodeURIComponent(eventId)}`);
    if (ev.Refresh & 1) { const r = await fullSync(env, id); return { changed: changed + r.changed, deleted: deleted + r.deleted }; }
    const rows: Row[] = [], refetch: string[] = [];
    for (const e of ev.Messages ?? []) {
      if (e.Action === 0) { await env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(id, e.ID).run(); deleted++; }
      else if (e.Message?.Subject !== undefined && e.Message?.LabelIDs && e.Message?.Time) rows.push(await toRow(env, id, e.Message));
      else refetch.push(e.ID);
    }
    if (rows.length) { await upsertRows(env, rows); changed += rows.length; }
    for (const m of refetch) { await fetchOne(env, id, m); changed++; }
    if (ev.EventID && ev.EventID !== eventId) {
      eventId = ev.EventID;
      await env.DB.prepare("UPDATE mail_accounts SET event_id=? WHERE id=?").bind(eventId, id).run();
    }
    if (!ev.More) break;
  }
  return { changed, deleted };
}

async function fullSync(env: Env, id: number, perFolder = 15) {
  const latest = await pm<{ EventID: string }>(env, id, "/core/v4/events/latest"); // take the cursor BEFORE listing so nothing is missed
  let changed = 0;
  for (const f of LIST_FOLDERS) {
    const msgs = await list(env, id, f, perFolder);
    if (msgs.length) { await upsertRows(env, await Promise.all(msgs.map((m) => toRow(env, id, m)))); changed += msgs.length; }
  }
  await env.DB.prepare("UPDATE mail_accounts SET event_id=? WHERE id=?").bind(latest.EventID, id).run();
  return { changed, deleted: 0 };
}

export async function protonBackfill(env: Env, id: number, label: string, beforeMs: number, n: number): Promise<number> {
  const lid = LABEL_TO_ID[label];
  if (!lid) return 0;
  const msgs = await list(env, id, lid, n, Math.floor((beforeMs - 1) / 1000));
  if (msgs.length) await upsertRows(env, await Promise.all(msgs.map((m) => toRow(env, id, m))));
  return msgs.length;
}

export async function protonRead(env: Env, id: number, msgId: string) {
  const m = (await pm<{ Message: PMsg & { Body: string; MIMEType: string; Header?: string; Attachments?: any[]; ExternalID?: string } }>(env, id, `/mail/v4/messages/${encodeURIComponent(msgId)}`)).Message;
  const plain = await decryptBody((await loadState(env, id)).keys, m.Body);
  let text = "", html = "", calendar: string | undefined;
  if (/^multipart\//i.test(m.MIMEType)) ({ text, html, calendar } = parseMime(plain));
  else if (/html/i.test(m.MIMEType)) html = plain;
  else text = plain;
  const row = await toRow(env, id, m);
  return {
    id: m.ID, threadId: row.thread_id, labels: JSON.parse(row.labels) as string[],
    subject: m.Subject ?? "", from: addr(m.Sender), to: (m.ToList ?? []).map(addr).join(", "), cc: (m.CCList ?? []).map(addr).join(", "),
    date: new Date((m.Time ?? 0) * 1000).toUTCString(), messageId: m.ExternalID ?? "", replyTo: (m.ReplyTos ?? []).map(addr).filter(Boolean).join(", "), references: "", text, html, calendar: calendar === undefined ? undefined : { text: calendar },
    attachments: (m.Attachments ?? []).map((a: any) => ({ filename: a.Name, mimeType: a.MIMEType, size: a.Size, attachmentId: a.ID })),
    inline: (m.Attachments ?? []).flatMap((a: any) => {
      const raw = a.Headers?.["content-id"] ?? a.Headers?.["Content-Id"] ?? a.Headers?.["Content-ID"];
      const cid = String(Array.isArray(raw) ? raw[0] : raw ?? "").replace(/^<|>$/g, "");
      return cid && /^image\//i.test(a.MIMEType) ? [{ cid, attachmentId: a.ID, mimeType: a.MIMEType, size: a.Size }] : [];
    }),
  };
}

export async function protonModify(env: Env, id: number, msgId: string, add: string[], remove: string[]) {
  const IDs = [msgId];
  if (remove.includes("UNREAD")) await pm(env, id, "/mail/v4/messages/read", { method: "PUT", json: { IDs } });
  if (add.includes("UNREAD")) await pm(env, id, "/mail/v4/messages/unread", { method: "PUT", json: { IDs } });
  if (add.includes("STARRED")) await pm(env, id, "/mail/v4/messages/label", { method: "PUT", json: { LabelID: "10", IDs } });
  if (remove.includes("STARRED")) await pm(env, id, "/mail/v4/messages/unlabel", { method: "PUT", json: { LabelID: "10", IDs } });
  const dest = add.find((l) => LABEL_TO_ID[l] && !["DRAFT", "STARRED"].includes(l)) ?? (remove.includes("INBOX") ? "ARCHIVE" : undefined);
  if (dest) await pm(env, id, "/mail/v4/messages/label", { method: "PUT", json: { LabelID: LABEL_TO_ID[dest], IDs } });
  await fetchOne(env, id, msgId);
}

/** The whole conversation, also what was never listed here. */
export async function protonThread(env: Env, id: number, threadId: string) {
  const { Messages = [] } = await pm<{ Messages?: PMsg[] }>(env, id, `/mail/v4/conversations/${encodeURIComponent(threadId)}`);
  if (Messages.length) await upsertRows(env, await Promise.all(Messages.map((m) => toRow(env, id, m))));
}

export async function protonStop(env: Env, id: number) {
  try { await pm(env, id, "/auth/v4", { method: "DELETE" }); } catch { /* session may already be gone */ }
}

export async function protonKeepAlive(env: Env, id: number) { await pm(env, id, "/core/v4/users"); } // any call refreshes an expired session

export async function protonAttachment(env: Env, id: number, msgId: string, attId: string) {
  const m = (await pm<{ Message: { Attachments?: { ID: string; Name: string; MIMEType: string; KeyPackets: string }[] } }>(env, id, `/mail/v4/messages/${encodeURIComponent(msgId)}`)).Message;
  const a = m.Attachments?.find((x) => x.ID === attId);
  if (!a) throw new PmError(404, 0, "attachment not found");
  const enc = await pmBinary(env, id, `/mail/v4/attachments/${encodeURIComponent(attId)}`);
  const kp = fromBase64(a.KeyPackets);
  return { bytes: await decryptAttachment((await loadState(env, id)).keys, kp, enc), filename: a.Name, mimeType: a.MIMEType };
}

const P_SYSTEM: [string, string, string?][] = [["0", "Inbox", "INBOX"], ["8", "Drafts", "DRAFT"], ["7", "Sent", "SENT"], ["10", "Starred", "STARRED"], ["6", "Archive", "ARCHIVE"], ["4", "Spam", "SPAM"], ["3", "Trash", "TRASH"], ["5", "All mail"]];

/** Proton's system folders plus the user's own folders and labels. */
export async function protonFolders(env: Env, id: number): Promise<NativeFolder[]> {
  type L = { ID: string; Name: string; ParentID?: string; Path?: string };
  const [folders, labels] = await Promise.all([
    pm<{ Labels: L[] }>(env, id, "/core/v4/labels?Type=3"), pm<{ Labels: L[] }>(env, id, "/core/v4/labels?Type=1"),
  ]);
  const path = (l: L) => l.Path ?? l.Name;
  return [
    ...P_SYSTEM.map(([fid, name, label]): NativeFolder => ({ id: fid, name, kind: "system", label })),
    ...folders.Labels.map((l): NativeFolder => ({ id: l.ID, name: path(l), kind: "folder", parentId: l.ParentID || null })).sort((a, b) => a.name.localeCompare(b.name)),
    ...labels.Labels.map((l): NativeFolder => ({ id: l.ID, name: l.Name, kind: "label" })).sort((a, b) => a.name.localeCompare(b.name)),
  ];
}

export async function protonFolderPage(env: Env, id: number, labelId: string, cursor: string | null, limit: number): Promise<FolderPage> {
  const page = Math.max(0, Number(cursor ?? 0) || 0);
  const q = new URLSearchParams({ Page: String(page), PageSize: String(limit), LabelID: labelId, Sort: "Time", Desc: "1" });
  const msgs = (await pm<{ Messages: PMsg[] }>(env, id, `/mail/v4/messages?${q}`)).Messages ?? [];
  if (msgs.length) await upsertRows(env, await Promise.all(msgs.map((m) => toRow(env, id, m))));
  return { ids: msgs.map((m) => m.ID), next: msgs.length === limit ? String(page + 1) : null };
}
