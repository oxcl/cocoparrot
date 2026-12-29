import type { Env } from "./types";
import { gmail, startWatch as gStartWatch, accessToken as gAccessToken } from "./google";
import { syncAccount as gSync, backfill as gBackfill, gmailSearch, gmailThread } from "./sync";
import { labelsOf } from "./rows";
import type { CocoQuery, DateRange } from "@coco/items";
import { extractBodies, buildRaw, calendarAttachment, isCalendarFile, type CalendarOut, type CalendarPart, type OutAttachment, type Part } from "./mime";
import { fromBase64url } from "@coco/worker-kit";
import { MAX_ICS_BYTES } from "@coco/calendar/ics";
import { protonSend } from "./proton/send";
import { protonAttachment, protonThread, protonSync, protonBackfill, protonRead, protonModify, protonStop, protonKeepAlive } from "./proton/mailbox";
import { imapFolders, imapFolderPage } from "./imap/mailbox";
import { gmailFolders, gmailFolderPage } from "./sync";
import { protonFolders, protonFolderPage } from "./proton/mailbox";
import { msFolders, msFolderPage } from "./microsoft";
import type { NativeFolder, FolderPage } from "./types";
import { imapSearch, imapSync, imapBackfill, imapRead, imapModify, imapSend, imapAttachment, imapKeepAlive } from "./imap/mailbox";
import { msSearch, msThread, msAttachment, msSync, msBackfill, msRead, msModify, msSend, msSendCalendar, msCalendar, msWatch, msStop, msAccessToken, msConfigured } from "./microsoft";

import { domainSend, domainRead, domainAttachment, domainModify, DOMAIN_FOLDERS, domainFolderPage } from "./domain";
type Provider = "google" | "microsoft" | "proton" | "imap" | "domain";

export async function providerOf(env: Env, accountId: number): Promise<Provider> {
  const r = await env.DB.prepare("SELECT provider FROM mail_accounts WHERE id=?").bind(accountId).first<{ provider: Provider }>();
  return r?.provider ?? "google";
}

const watchConfigured = (env: Env) => !!env.PUBSUB_TOPIC;

export async function sync(env: Env, id: number) {
  const p = await providerOf(env, id);
  if (p === "domain") return { changed: 0, deleted: 0 }; // mail arrives by itself (email handler)
  if (p === "imap") return imapSync(env, id);
  return p === "proton" ? protonSync(env, id) : p === "microsoft" ? msSync(env, id) : gSync(env, id);
}

export async function backfill(env: Env, id: number, label: string, beforeMs: number, n: number) {
  const p = await providerOf(env, id);
  if (p === "domain") return 0; // everything is already local
  if (p === "imap") return imapBackfill(env, id, label, beforeMs, n);
  return p === "proton" ? protonBackfill(env, id, label, beforeMs, n) : p === "microsoft" ? msBackfill(env, id, label, beforeMs, n) : gBackfill(env, id, label, beforeMs, n);
}

export async function keepAlive(env: Env, id: number) {
  const p = await providerOf(env, id);
  if (p === "domain") return;
  if (p === "imap") return imapKeepAlive(env, id);
  return p === "proton" ? protonKeepAlive(env, id) : p === "microsoft" ? msAccessToken(env, id) : gAccessToken(env, id);
}

export async function watch(env: Env, id: number) {
  if (["proton", "imap", "domain"].includes(await providerOf(env, id))) return { polled: true }; // no push for third parties: cron + on-request polling
  return (await providerOf(env, id)) === "microsoft" ? msWatch(env, id) : gStartWatch(env, id);
}

/** Can this provider push right now? (Used to skip watch setup in unconfigured environments.) */
export async function canWatch(env: Env, id: number) {
  if (["proton", "imap", "domain"].includes(await providerOf(env, id))) return false;
  return (await providerOf(env, id)) === "microsoft" ? msConfigured(env) : watchConfigured(env);
}

export async function stop(env: Env, id: number) {
  if ((await providerOf(env, id)) === "domain") return;
  if ((await providerOf(env, id)) === "imap") return;
  if ((await providerOf(env, id)) === "proton") return protonStop(env, id);
  if ((await providerOf(env, id)) === "microsoft") return msStop(env, id);
  await gmail(env, id, "stop", { method: "POST" });
}

export async function readMessage(env: Env, id: number, msgId: string) {
  if ((await providerOf(env, id)) === "domain") return domainRead(env, id, msgId);
  if ((await providerOf(env, id)) === "imap") return imapRead(env, id, msgId);
  if ((await providerOf(env, id)) === "proton") return protonRead(env, id, msgId);
  if ((await providerOf(env, id)) === "microsoft") return msRead(env, id, msgId);
  const m = await gmail<any>(env, id, `messages/${msgId}?format=full`);
  const h = (n: string) => m.payload?.headers?.find((x: any) => x.name.toLowerCase() === n)?.value ?? "";
  return {
    id: m.id, threadId: m.threadId, labels: (m.labelIds ?? []) as string[],
    subject: h("subject"), from: h("from"), to: h("to"), cc: h("cc"), date: h("date"), messageId: h("message-id"), replyTo: h("reply-to"), references: h("references"),
    listUnsubscribe: h("list-unsubscribe"), listUnsubscribePost: h("list-unsubscribe-post"),
    ...extractBodies(m.payload ?? {}),
  };
}

/** Where a message can be; everywhere but at Gmail in one place at a time. */
const PLACES = ["INBOX", "SPAM", "TRASH", "ARCHIVE", "SENT"];
/** A change that puts a message back where and how it was; its id may not be the one it had. */
export interface Undo { id: string; add: string[]; remove: string[] }

/** Changes a message's labels, which is also how it is moved. Answers how to take that back, or null when it can't be. */
export async function modify(env: Env, id: number, msgId: string, add: string[], remove: string[]): Promise<Undo | null> {
  const provider = await providerOf(env, id);
  const row = await env.DB.prepare("SELECT labels FROM mail_messages WHERE account_id=? AND id=?").bind(id, msgId).first<{ labels: string }>();
  let at: string | null = msgId;
  if (provider === "domain") await domainModify(env, id, msgId, add, remove);
  else if (provider === "imap") at = await imapModify(env, id, msgId, add, remove);
  else if (provider === "proton") await protonModify(env, id, msgId, add, remove);
  else if (provider === "microsoft") at = await msModify(env, id, msgId, add, remove);
  else {
    const { labelIds = [] } = await gmail<{ labelIds?: string[] }>(env, id, `messages/${msgId}/modify`, { method: "POST", json: { addLabelIds: add, removeLabelIds: remove } });
    await env.DB.prepare("UPDATE mail_messages SET labels=?, unread=? WHERE account_id=? AND id=?").bind(JSON.stringify(labelIds), labelIds.includes("UNREAD") ? 1 : 0, id, msgId).run();
  }
  if (!row || at === null) return null;
  const before = labelsOf(row.labels);
  const undo = { id: at, add: remove.filter((l) => before.includes(l)), remove: add.filter((l) => !before.includes(l)) };
  if (provider === "google") return undo;
  const from = PLACES.find((l) => before.includes(l)), dest = add.find((l) => PLACES.includes(l)) ?? (remove.includes("INBOX") ? "ARCHIVE" : from);
  if (dest === from) return undo;
  return from ? { ...undo, add: [...new Set([from, ...undo.add])] } : null; // it was in a folder of the person's own
}

/** Brings the whole conversation into the database, where it isn't there already. */
export async function loadThread(env: Env, id: number, threadId: string): Promise<unknown> {
  const p = await providerOf(env, id);
  if (p === "domain" || p === "imap") return; // all there is
  return p === "proton" ? protonThread(env, id, threadId) : p === "microsoft" ? msThread(env, id, threadId) : gmailThread(env, id, threadId);
}

export async function send(env: Env, acc: { id: number; email: string }, b: { from?: string; references?: string; to: string; cc?: string; bcc?: string; subject: string; text: string; html?: string; threadId?: string; inReplyTo?: string; attachments?: OutAttachment[] }) {
  if ((await providerOf(env, acc.id)) === "domain") return domainSend(env, acc, b as any);
  if ((await providerOf(env, acc.id)) === "imap") return imapSend(env, acc.id, acc, b);
  if ((await providerOf(env, acc.id)) === "proton") return protonSend(env, acc.id, b);
  if ((await providerOf(env, acc.id)) === "microsoft") return msSend(env, acc.id, b);
  const raw = buildRaw({ from: acc.email, to: b.to, cc: b.cc, bcc: b.bcc, subject: b.subject, text: b.text, html: b.html, inReplyTo: b.inReplyTo, references: b.references, attachments: b.attachments });
  return gmail<{ id: string }>(env, acc.id, "messages/send", { method: "POST", json: { raw, threadId: b.threadId } });
}

/** Sends an answer to an invitation, with its calendar part, to one recipient. `from` is the account's address or its alias. */
export async function sendCalendar(env: Env, acc: { id: number; email: string }, b: { from: string; to: string; subject: string; text: string; calendar: CalendarOut }): Promise<void> {
  const p = await providerOf(env, acc.id);
  if (p === "domain") await domainSend(env, acc, b);
  else if (p === "imap") await imapSend(env, acc.id, acc, b);
  else if (p === "microsoft") await msSendCalendar(env, acc.id, b);
  // Proton encrypts text and files one by one: the calendar part goes as a file, as Proton Calendar itself sends it.
  else if (p === "proton") await protonSend(env, acc.id, { to: b.to, subject: b.subject, text: b.text, attachments: [calendarAttachment(b.calendar)] });
  else await gmail(env, acc.id, "messages/send", { method: "POST", json: { raw: buildRaw(b) } });
}

/** The calendar file of a message (as readMessage gave it): its text (null: far too big to fetch), and the attachment it is if it is one. Null without one. */
export async function calendarFile(env: Env, id: number, msgId: string, m: { calendar?: CalendarPart; attachments: { filename: string; mimeType: string; size: number; attachmentId: string; forwarded?: true }[] }): Promise<{ ics: string | null; attachmentId: string | null } | null> {
  const file = m.attachments.find((a) => !a.forwarded && isCalendarFile(a.mimeType, a.filename));
  const attachmentId = file?.attachmentId ?? null;
  if (m.calendar && "text" in m.calendar) return { ics: m.calendar.text, attachmentId };
  if (m.calendar && "mime" in m.calendar) {
    const ics = await msCalendar(env, id, msgId);
    if (ics !== null) return { ics, attachmentId };
  }
  const part = m.calendar && "attachmentId" in m.calendar ? m.calendar.attachmentId : attachmentId;
  if (!part) return null;
  if (part === attachmentId && file!.size > 2 * MAX_ICS_BYTES) return { ics: null, attachmentId }; // the size may be that of the base64
  return { ics: new TextDecoder().decode((await getAttachment(env, id, msgId, part)).bytes), attachmentId };
}

/** One download shape for every provider: raw bytes + the name/type the provider reports. */
export async function getAttachment(env: Env, id: number, msgId: string, attId: string): Promise<{ bytes: Uint8Array; filename: string; mimeType: string }> {
  const p = await providerOf(env, id);
  if (p === "domain") return domainAttachment(env, id, msgId, attId);
  if (p === "imap") return imapAttachment(env, id, msgId, attId);
  if (p === "proton") return protonAttachment(env, id, msgId, attId);
  if (p === "microsoft") return msAttachment(env, id, msgId, attId);
  const msg = await gmail<any>(env, id, `messages/${msgId}?format=full`);
  let part: Part | undefined, meta: { filename: string; mimeType: string } | undefined;
  (function walk(p: Part) { if (p.partId === attId && p.body?.attachmentId) { part = p; meta = { filename: p.filename ?? "attachment", mimeType: p.mimeType ?? "application/octet-stream" }; } p.parts?.forEach(walk); })(msg.payload ?? {});
  if (!part) throw new Error("attachment not found");
  const data = await gmail<{ data: string }>(env, id, `messages/${msgId}/attachments/${encodeURIComponent(part.body!.attachmentId!)}`);
  return { bytes: fromBase64url(data.data), filename: meta?.filename ?? "attachment", mimeType: meta?.mimeType ?? "application/octet-stream" };
}

/** The folders/labels/categories native to this account's provider. */
export async function folders(env: Env, id: number): Promise<NativeFolder[]> {
  const p = await providerOf(env, id);
  if (p === "domain") return DOMAIN_FOLDERS;
  return p === "imap" ? imapFolders(env, id) : p === "proton" ? protonFolders(env, id) : p === "microsoft" ? msFolders(env, id) : gmailFolders(env, id);
}
/** One page of a native folder, fetched live from the provider (rows are also stored locally). */
export async function folderPage(env: Env, id: number, folderId: string, cursor: string | null, limit: number): Promise<FolderPage> {
  const p = await providerOf(env, id);
  if (p === "domain") return domainFolderPage(env, id, folderId, cursor, limit);
  return p === "imap" ? imapFolderPage(env, id, folderId, cursor, limit) : p === "proton" ? protonFolderPage(env, id, folderId, cursor, limit)
    : p === "microsoft" ? msFolderPage(env, id, folderId, cursor, limit) : gmailFolderPage(env, id, folderId, cursor, limit);
}

/** The provider's own search for one account. Proton (encrypted) and own-domain accounts (fully local) have none: the local pass covers them. */
export async function search(env: Env, id: number, q: CocoQuery, n: number, range: DateRange): Promise<string[]> {
  const p = await providerOf(env, id);
  if (p === "domain" || p === "proton") return [];
  if (p === "imap") return imapSearch(env, id, q, n, range);
  return p === "microsoft" ? msSearch(env, id, q, n, range) : gmailSearch(env, id, q, n, range);
}
