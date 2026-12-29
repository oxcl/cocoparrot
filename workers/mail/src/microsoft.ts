import { needsReconnect } from "./hub";
import type { NativeFolder, FolderPage } from "./types";
import { cachedToken, storeToken } from "./tokencache";
import type { Env } from "./types";
import type { CocoQuery, DateRange } from "@coco/items";
import { graphSearch } from "./providerquery";
import { base64, decryptString, encryptString, fromBase64 } from "@coco/worker-kit";
import { renameMessage, upsertRows, type Row } from "./rows";
import { recipients, type Address } from "./addresses";
import { buildMime, type CalendarOut, type CalendarPart, type OutAttachment } from "./mime";
import { parseMessage } from "./imap/mime";

const AUTH = "https://login.microsoftonline.com/common/oauth2/v2.0";
const GRAPH = "https://graph.microsoft.com/v1.0";

// Broad on purpose (same reasoning as Google): one consent now, features later without re-login.
export const MS_SCOPES = [
  "openid", "email", "profile", "offline_access",
  "User.Read", "People.Read",
  // Mail (own + shared mailboxes)
  "Mail.ReadWrite", "Mail.ReadWrite.Shared", "Mail.Send", "Mail.Send.Shared", "MailboxSettings.ReadWrite",
  "Contacts.ReadWrite", "Contacts.ReadWrite.Shared",
  "Calendars.ReadWrite", "Calendars.ReadWrite.Shared",
  "Files.ReadWrite.All",   // OneDrive, including files shared with the user
  "Notes.ReadWrite.All",   // OneNote
  "Tasks.ReadWrite", "Tasks.ReadWrite.Shared",
  // Deliberately NOT requested: Sites.*, Chat.*, Team.*, Directory.* - work/school-only or need admin approval,
  // and a single unsupported scope makes Microsoft reject the whole sign-in (including personal accounts).
];

export const WELL_KNOWN: Record<string, string> = {
  inbox: "INBOX", sentitems: "SENT", drafts: "DRAFT", junkemail: "SPAM", deleteditems: "TRASH", archive: "ARCHIVE",
};
const LABEL_TO_FOLDER: Record<string, string> = Object.fromEntries(Object.entries(WELL_KNOWN).map(([k, v]) => [v, k]));

export const msConfigured = (env: Env) => !!(env.MS_CLIENT_ID && env.MS_CLIENT_SECRET);

/** For school/work tenants whose admins block broad consent: mail only. */
export const MS_SCOPES_LITE = ["openid", "email", "profile", "offline_access", "User.Read", "Mail.ReadWrite", "Mail.Send"];

export function msAuthUrl(env: Env, state: string, loginHint?: string, lite = false) {
  const p = new URLSearchParams({
    client_id: env.MS_CLIENT_ID!, response_type: "code", redirect_uri: `${env.BASE_URL}/auth/microsoft/callback`,
    response_mode: "query", scope: (lite ? MS_SCOPES_LITE : MS_SCOPES).join(" "), state, prompt: "select_account",
  });
  if (loginHint) p.set("login_hint", loginHint);
  return `${AUTH}/authorize?${p}`;
}

async function tokenRequest(env: Env, params: Record<string, string>) {
  const r = await fetch(`${AUTH}/token`, {
    method: "POST",
    body: new URLSearchParams({ client_id: env.MS_CLIENT_ID!, client_secret: env.MS_CLIENT_SECRET!, ...params }),
  });
  const text = await r.text();
  if (!r.ok) { const e: any = new Error(`microsoft token: ${r.status} ${text}`); e.body = text; throw e; }
  return JSON.parse(text) as { access_token: string; refresh_token?: string; expires_in: number; scope: string };
}

export const msExchangeCode = (env: Env, code: string) =>
  tokenRequest(env, { grant_type: "authorization_code", code, redirect_uri: `${env.BASE_URL}/auth/microsoft/callback` });

export async function msProfile(accessToken: string): Promise<{ email: string }> {
  const r = await fetch(`${GRAPH}/me?$select=mail,userPrincipalName`, { headers: { Authorization: `Bearer ${accessToken}` } });
  if (!r.ok) throw new Error(`graph /me: ${r.status} ${await r.text()}`);
  const j = (await r.json()) as { mail?: string; userPrincipalName: string };
  return { email: (j.mail || j.userPrincipalName).toLowerCase() };
}

const cache = new Map<number, { token: string; exp: number }>();

/** Microsoft ROTATES refresh tokens: every refresh returns a new one that must replace the stored one. */
export async function msAccessToken(env: Env, id: number): Promise<string> {
  const hit = cache.get(id);
  if (hit && hit.exp > Date.now() + 60_000) return hit.token;
  const shared = await cachedToken(env, id);
  if (shared) { cache.set(id, shared); return shared.token; }
  const row = await env.DB.prepare("SELECT refresh_token_enc FROM mail_accounts WHERE id=?").bind(id).first<{ refresh_token_enc: string }>();
  if (!row) throw new Error("unknown account");
  let j;
  try {
    j = await tokenRequest(env, { grant_type: "refresh_token", refresh_token: await decryptString(env.TOKEN_ENC_KEY, row.refresh_token_enc) });
  } catch (e: any) {
    if (String(e.body ?? "").includes("invalid_grant"))
      await needsReconnect(env, id, String(e.body).slice(0, 300));
    throw e;
  }
  if (j.refresh_token) // persist the rotated token BEFORE using the access token
    await env.DB.prepare("UPDATE mail_accounts SET refresh_token_enc=?, status='ok', last_error=NULL WHERE id=?").bind(await encryptString(env.TOKEN_ENC_KEY, j.refresh_token), id).run();
  const exp = Date.now() + j.expires_in * 1000;
  cache.set(id, { token: j.access_token, exp });
  await storeToken(env, id, j.access_token, exp).catch(() => {});
  return j.access_token;
}

async function graphCall(env: Env, id: number, path: string, init: RequestInit & { json?: unknown } = {}): Promise<Response> {
  const headers = new Headers(init.headers);
  headers.set("Authorization", `Bearer ${await msAccessToken(env, id)}`);
  headers.set("Prefer", 'IdType="ImmutableId"'); // ids stay the same when a message moves folders
  let body = init.body;
  if (init.json !== undefined) { headers.set("Content-Type", "application/json"); body = JSON.stringify(init.json); }
  const r = await fetch(path.startsWith("http") ? path : `${GRAPH}${path}`, { ...init, headers, body });
  if (!r.ok) { const e: any = new Error(`graph ${path}: ${r.status} ${await r.text()}`); e.status = r.status; throw e; }
  return r;
}

export async function graph<T = any>(env: Env, id: number, path: string, init: RequestInit & { json?: unknown } = {}): Promise<T> {
  const r = await graphCall(env, id, path, init);
  return r.status === 204 || r.status === 202 ? (undefined as T) : ((await r.json()) as T);
}

// ---------- mapping Graph messages onto our label model ----------
export interface GMsg {
  id: string; conversationId?: string; subject?: string; bodyPreview?: string; isRead?: boolean; isDraft?: boolean;
  receivedDateTime?: string; createdDateTime?: string; parentFolderId?: string; internetMessageId?: string;
  flag?: { flagStatus?: string };
  from?: { emailAddress?: { name?: string; address?: string } };
  toRecipients?: { emailAddress?: { name?: string; address?: string } }[];
}
const addr = (a?: { name?: string; address?: string }) => (a?.address ? (a.name && a.name !== a.address ? `${a.name} <${a.address}>` : a.address) : null);

export function toRow(accountId: number, m: GMsg, folderMap: Record<string, string>): Row {
  const labels = [folderMap[m.parentFolderId ?? ""] ?? "OTHER"];
  if (m.flag?.flagStatus === "flagged") labels.push("STARRED");
  if (m.isRead === false) labels.push("UNREAD");
  return {
    account_id: accountId, id: m.id, thread_id: m.conversationId ?? m.id,
    internal_date: Date.parse(m.receivedDateTime ?? m.createdDateTime ?? "") || 0,
    subject: m.subject ?? null, from_addr: addr(m.from?.emailAddress),
    to_addr: (m.toRecipients ?? []).map((r) => addr(r.emailAddress)).filter(Boolean).join(", ") || null,
    snippet: m.bodyPreview ?? "", labels: JSON.stringify(labels), unread: m.isRead === false ? 1 : 0,
  };
}

const SELECT = "id,conversationId,subject,bodyPreview,isRead,isDraft,receivedDateTime,createdDateTime,parentFolderId,flag,from,toRecipients,internetMessageId";

async function folderMap(env: Env, id: number): Promise<Record<string, string>> {
  const row = await env.DB.prepare("SELECT folder_map FROM mail_accounts WHERE id=?").bind(id).first<{ folder_map: string | null }>();
  if (row?.folder_map) return JSON.parse(row.folder_map);
  const map: Record<string, string> = {};
  await Promise.all(Object.entries(WELL_KNOWN).map(async ([wk, label]) => {
    try { map[(await graph<{ id: string }>(env, id, `/me/mailFolders/${wk}?$select=id`)).id] = label; } catch (e: any) { if (e.status !== 404) throw e; }
  }));
  await env.DB.prepare("UPDATE mail_accounts SET folder_map=? WHERE id=?").bind(JSON.stringify(map), id).run();
  return map;
}

/** Fetch one message and store it (used for notifications and after local changes). */
export async function msFetchOne(env: Env, id: number, msgId: string): Promise<boolean> {
  try {
    const m = await graph<GMsg>(env, id, `/me/messages/${encodeURIComponent(msgId)}?$select=${SELECT}`);
    await upsertRows(env, [toRow(id, m, await folderMap(env, id))]);
    return true;
  } catch (e: any) {
    if (e.status === 404) { await env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(id, msgId).run(); return false; }
    throw e;
  }
}

/**
 * Reconcile the newest page of each folder. Notifications give instant updates; this is the safety net that also
 * catches anything missed (and removes local rows that moved/deleted inside the window we looked at).
 */
export async function msSync(env: Env, id: number, perFolder = 15): Promise<{ changed: number; deleted: number }> {
  const map = await folderMap(env, id);
  let changed = 0, deleted = 0;
  for (const [folderId, label] of Object.entries(map)) {
    const q = new URLSearchParams({ $top: String(perFolder), $orderby: "receivedDateTime desc", $select: SELECT });
    const page = await graph<{ value: GMsg[] }>(env, id, `/me/mailFolders/${folderId}/messages?${q}`);
    const rows = page.value.map((m) => toRow(id, m, map));
    if (rows.length) await upsertRows(env, rows);
    changed += rows.length;
    if (page.value.length === perFolder) {
      const oldest = Math.min(...rows.map((r) => r.internal_date));
      const keep = new Set(rows.map((r) => r.id));
      const { results } = await env.DB.prepare("SELECT id FROM mail_messages WHERE account_id=? AND labels LIKE ? AND internal_date>=?")
        .bind(id, `%"${label}"%`, oldest).all<{ id: string }>();
      for (const r of results) if (!keep.has(r.id)) { await msFetchOne(env, id, r.id); deleted++; }
    }
  }
  return { changed, deleted };
}

export async function msBackfill(env: Env, id: number, label: string, beforeMs: number, n: number): Promise<number> {
  const wk = LABEL_TO_FOLDER[label];
  if (!wk) return 0;
  const q = new URLSearchParams({ $top: String(n), $orderby: "receivedDateTime desc", $select: SELECT, $filter: `receivedDateTime lt ${new Date(beforeMs).toISOString()}` });
  const page = await graph<{ value: GMsg[] }>(env, id, `/me/mailFolders/${wk}/messages?${q}`);
  const map = await folderMap(env, id);
  if (page.value.length) await upsertRows(env, page.value.map((m) => toRow(id, m, map)));
  return page.value.length;
}

/** The whole conversation, also what was never listed here. */
export async function msThread(env: Env, id: number, threadId: string) {
  const q = new URLSearchParams({ $top: "50", $select: SELECT, $filter: `conversationId eq '${threadId.replace(/'/g, "''")}'` });
  const [page, map] = await Promise.all([graph<{ value: GMsg[] }>(env, id, `/me/messages?${q}`), folderMap(env, id)]);
  await upsertRows(env, page.value.map((m) => toRow(id, m, map)));
}

export async function msRead(env: Env, id: number, msgId: string) {
  const m = await graph<GMsg & { body?: { contentType: string; content: string }; ccRecipients?: GMsg["toRecipients"]; replyTo?: GMsg["toRecipients"]; hasAttachments?: boolean; "@odata.type"?: string }>(
    env, id, `/me/messages/${encodeURIComponent(msgId)}?$select=${SELECT},body,ccRecipients,replyTo,hasAttachments`);
  const row = toRow(id, m, await folderMap(env, id));
  const isHtml = m.body?.contentType?.toLowerCase() === "html";
  let attachments: { filename: string; mimeType: string; size: number; attachmentId: string }[] = [];
  let inline: { cid: string; attachmentId: string; mimeType: string; size: number }[] = [];
  if (m.hasAttachments) {
    const a = await graph<{ value: { id: string; name: string; contentType: string; size: number; isInline: boolean; contentId?: string }[] }>(
      env, id, `/me/messages/${encodeURIComponent(msgId)}/attachments?$select=id,name,contentType,size,isInline,contentId`);
    inline = a.value.filter((x) => x.contentId && /^image\//i.test(x.contentType)).map((x) => ({ cid: x.contentId!.replace(/^<|>$/g, ""), attachmentId: x.id, mimeType: x.contentType, size: x.size }));
    attachments = a.value.filter((x) => !x.isInline).map((x) => ({ filename: x.name, mimeType: x.contentType, size: x.size, attachmentId: x.id }));
  }
  return {
    id: m.id, threadId: row.thread_id, labels: JSON.parse(row.labels) as string[],
    subject: m.subject ?? "", from: row.from_addr ?? "", to: row.to_addr ?? "",
    cc: (m.ccRecipients ?? []).map((r) => addr(r.emailAddress)).filter(Boolean).join(", "),
    date: m.receivedDateTime ?? "", messageId: m.internetMessageId ?? "", replyTo: (m.replyTo ?? []).map((r) => addr(r.emailAddress)).filter(Boolean).join(", "), references: "",
    text: isHtml ? "" : m.body?.content ?? "", html: isHtml ? m.body?.content ?? "" : "", attachments, inline,
    // Outlook turns an invitation into an "event message" and keeps its calendar part to itself.
    calendar: /\.eventMessage/i.test(m["@odata.type"] ?? "") ? { mime: true } satisfies CalendarPart : undefined,
  };
}

/** The calendar part of an event message, from the message as it was sent; null when Outlook has none for it. */
export async function msCalendar(env: Env, id: number, msgId: string): Promise<string | null> {
  const r = await graphCall(env, id, `/me/messages/${encodeURIComponent(msgId)}/$value`);
  const part = parseMessage(new Uint8Array(await r.arrayBuffer())).calendar;
  return part && "text" in part ? part.text : null;
}

/** Our Gmail-style add/remove label model -> Graph property patches and folder moves. Answers the message's id: another one when it was moved. */
export async function msModify(env: Env, id: number, msgId: string, add: string[], remove: string[]) {
  const patch: Record<string, unknown> = {};
  if (remove.includes("UNREAD")) patch.isRead = true;
  if (add.includes("UNREAD")) patch.isRead = false;
  if (add.includes("STARRED")) patch.flag = { flagStatus: "flagged" };
  if (remove.includes("STARRED")) patch.flag = { flagStatus: "notFlagged" };
  if (Object.keys(patch).length) await graph(env, id, `/me/messages/${encodeURIComponent(msgId)}`, { method: "PATCH", json: patch });

  const dest = add.find((l) => LABEL_TO_FOLDER[l] && l !== "DRAFT") // explicit destination: TRASH, SPAM, INBOX, ARCHIVE
    ?? (remove.includes("INBOX") ? "ARCHIVE" : undefined);                          // "remove INBOX" == archive
  let at = msgId;
  if (dest) {
    at = (await graph<{ id: string }>(env, id, `/me/messages/${encodeURIComponent(msgId)}/move`, { method: "POST", json: { destinationId: LABEL_TO_FOLDER[dest] } })).id;
    if (at !== msgId) await renameMessage(env, id, msgId, at);
  }
  await msFetchOne(env, id, at);
  return at;
}

const MS_INLINE_MAX = 3_000_000;   // fileAttachment POST limit is ~3 MB; bigger files need an upload session
const MS_CHUNK = 3_276_800;        // 10 x 320 KiB, as Graph requires for upload-session chunks

export async function msSend(env: Env, id: number, b: { to: string; cc?: string; bcc?: string; subject: string; text: string; html?: string; inReplyTo?: string; attachments?: OutAttachment[] }) {
  const all = recipients(b), graphed = (l: Address[]) => l.map((a) => ({ emailAddress: { address: a.address, ...(a.name ? { name: a.name } : {}) } }));
  const message = { subject: b.subject, body: b.html ? { contentType: "HTML", content: b.html } : { contentType: "Text", content: b.text }, toRecipients: graphed(all.to), ccRecipients: graphed(all.cc), bccRecipients: graphed(all.bcc) };
  let origId: string | undefined;
  if (b.inReplyTo) {
    const orig = await graph<{ value: { id: string }[] }>(env, id, `/me/messages?$filter=${encodeURIComponent(`internetMessageId eq '${b.inReplyTo.replace(/'/g, "''")}'`)}&$select=id&$top=1`);
    origId = orig.value[0]?.id;
  }
  // Only a draft made by Outlook belongs to the conversation; what it put into it gives way to what was written.
  const draft = origId
    ? await graph<{ id: string }>(env, id, `/me/messages/${encodeURIComponent(origId)}/createReply`, { method: "POST", json: {} })
    : await graph<{ id: string }>(env, id, "/me/messages", { method: "POST", json: message });
  const mid = encodeURIComponent(draft.id);
  try {
    if (origId) await graph(env, id, `/me/messages/${mid}`, { method: "PATCH", json: message });
    for (const a of b.attachments ?? []) await attach(env, id, mid, a);
    await graph(env, id, `/me/messages/${mid}/send`, { method: "POST" });
  } catch (e) {
    await graph(env, id, `/me/messages/${mid}`, { method: "DELETE" }).catch(() => {}); // not left among Outlook's drafts
    throw e;
  }
  return { id: draft.id };
}

async function attach(env: Env, id: number, mid: string, a: OutAttachment) {
  const inline = a.cid ? { isInline: true, contentId: a.cid } : {};
  const size = Math.floor((a.data.length * 3) / 4) - (a.data.endsWith("==") ? 2 : a.data.endsWith("=") ? 1 : 0);
  if (size <= MS_INLINE_MAX) {
    await graph(env, id, `/me/messages/${mid}/attachments`, { method: "POST", json: { "@odata.type": "#microsoft.graph.fileAttachment", name: a.filename, contentType: a.mimeType || "application/octet-stream", contentBytes: a.data, ...inline } });
    return;
  }
  const s = await graph<{ uploadUrl: string }>(env, id, `/me/messages/${mid}/attachments/createUploadSession`, { method: "POST", json: { AttachmentItem: { attachmentType: "file", name: a.filename, size, contentType: a.mimeType || "application/octet-stream", ...inline } } });
  const bytes = fromBase64(a.data);
  for (let off = 0; off < size; off += MS_CHUNK) {
    const chunk = bytes.subarray(off, Math.min(off + MS_CHUNK, size));
    const r = await fetch(s.uploadUrl, { method: "PUT", headers: { "Content-Length": String(chunk.length), "Content-Range": `bytes ${off}-${off + chunk.length - 1}/${size}`, "Content-Type": "application/octet-stream" }, body: chunk });
    if (!r.ok) throw new Error(`graph upload: ${r.status} ${await r.text()}`);
  }
}

/** Sends an answer to an invitation. As a finished MIME message: Graph's JSON messages can't have a calendar part. */
export async function msSendCalendar(env: Env, id: number, b: { from: string; to: string; subject: string; text: string; calendar: CalendarOut }) {
  await graph(env, id, "/me/sendMail", { method: "POST", headers: { "Content-Type": "text/plain" }, body: base64(buildMime(b)) });
}

export async function msAttachment(env: Env, id: number, msgId: string, attId: string) {
  const a = await graph<{ name: string; contentType: string; contentBytes?: string }>(env, id, `/me/messages/${encodeURIComponent(msgId)}/attachments/${encodeURIComponent(attId)}`);
  if (!a.contentBytes) throw new Error("this attachment type cannot be downloaded (not a file)");
  return { bytes: fromBase64(a.contentBytes), filename: a.name, mimeType: a.contentType };
}

// ---------- push: Graph change notifications (the Microsoft equivalent of Gmail watch + Pub/Sub) ----------
const MAX_MINUTES = 4200; // Outlook message subscriptions live at most 4230 minutes (~3 days)

export async function msWatch(env: Env, id: number) {
  const row = await env.DB.prepare("SELECT subscription_id, client_state FROM mail_accounts WHERE id=?").bind(id).first<{ subscription_id: string | null; client_state: string | null }>();
  const expiration = new Date(Date.now() + MAX_MINUTES * 60_000);
  if (row?.subscription_id) {
    try {
      const s = await graph<{ expirationDateTime: string }>(env, id, `/subscriptions/${row.subscription_id}`, { method: "PATCH", json: { expirationDateTime: expiration.toISOString() } });
      await env.DB.prepare("UPDATE mail_accounts SET watch_expiration=? WHERE id=?").bind(Date.parse(s.expirationDateTime), id).run();
      return { renewed: row.subscription_id };
    } catch (e: any) { if (e.status !== 404) throw e; } // expired and gone: create a fresh one below
  }
  const clientState = crypto.randomUUID() + crypto.randomUUID();
  const s = await graph<{ id: string; expirationDateTime: string }>(env, id, "/subscriptions", {
    method: "POST",
    json: { changeType: "created,updated,deleted", notificationUrl: `${env.BASE_URL}/ms/notify`, resource: "me/messages", expirationDateTime: expiration.toISOString(), clientState },
  });
  await env.DB.prepare("UPDATE mail_accounts SET subscription_id=?, client_state=?, watch_expiration=? WHERE id=?").bind(s.id, clientState, Date.parse(s.expirationDateTime), id).run();
  return { subscribed: s.id };
}

export async function msStop(env: Env, id: number) {
  const row = await env.DB.prepare("SELECT subscription_id FROM mail_accounts WHERE id=?").bind(id).first<{ subscription_id: string | null }>();
  if (row?.subscription_id) await graph(env, id, `/subscriptions/${row.subscription_id}`, { method: "DELETE" });
}

/** Outlook's own folder tree (including custom folders and subfolders). */
export async function msFolders(env: Env, id: number): Promise<NativeFolder[]> {
  const map = await folderMap(env, id);
  const SEL = "id,displayName,parentFolderId,childFolderCount,unreadItemCount,totalItemCount";
  type F = { id: string; displayName: string; parentFolderId?: string; childFolderCount?: number; unreadItemCount?: number; totalItemCount?: number };
  const out: NativeFolder[] = [];
  const add = (f: F, parent: string | null, path: string) => {
    const role = map[f.id];
    out.push({ id: f.id, name: path, kind: role ? "system" : "folder", parentId: parent, label: role && ["INBOX", "SENT", "DRAFT", "SPAM", "TRASH", "ARCHIVE"].includes(role) ? role : undefined, unread: f.unreadItemCount, total: f.totalItemCount });
  };
  const root = await graph<{ value: F[] }>(env, id, `/me/mailFolders?$top=100&$select=${SEL}`);
  let level = root.value.map((f) => ({ f, parent: null as string | null, path: f.displayName }));
  for (let depth = 0; depth < 4 && level.length; depth++) {
    level.forEach((x) => add(x.f, x.parent, x.path));
    const withKids = level.filter((x) => (x.f.childFolderCount ?? 0) > 0).slice(0, 40);
    const kids = await Promise.all(withKids.map(async (x) => ({ x, r: await graph<{ value: F[] }>(env, id, `/me/mailFolders/${encodeURIComponent(x.f.id)}/childFolders?$top=100&$select=${SEL}`) })));
    level = kids.flatMap(({ x, r }) => r.value.map((f) => ({ f, parent: x.f.id, path: `${x.path}/${f.displayName}` })));
  }
  const rank = (f: NativeFolder) => ["INBOX", "DRAFT", "SENT", "TRASH", "SPAM", "ARCHIVE"].indexOf(f.label ?? "");
  return out.sort((a, b) => (a.kind === "system" ? 0 : 1) - (b.kind === "system" ? 0 : 1) || (rank(a) < 0 ? 99 : rank(a)) - (rank(b) < 0 ? 99 : rank(b)) || a.name.localeCompare(b.name));
}

export async function msFolderPage(env: Env, id: number, folderId: string, cursor: string | null, limit: number): Promise<FolderPage> {
  const skip = Math.max(0, Number(cursor ?? 0) || 0);
  const q = new URLSearchParams({ $top: String(limit), $skip: String(skip), $orderby: "receivedDateTime desc", $select: SELECT });
  const page = await graph<{ value: GMsg[] }>(env, id, `/me/mailFolders/${encodeURIComponent(folderId)}/messages?${q}`);
  const map = await folderMap(env, id);
  if (page.value.length) await upsertRows(env, page.value.map((m) => toRow(id, m, map)));
  return { ids: page.value.map((m) => m.id), next: page.value.length === limit ? String(skip + limit) : null };
}

/** Outlook's own search ($search with KQL, or $filter when there are only filters). Caches what it finds; returns the ids. */
export async function msSearch(env: Env, id: number, q: CocoQuery, n: number, range: DateRange): Promise<string[]> {
  const search = graphSearch(q, range);
  const qs = new URLSearchParams({ ...search.params, $top: String(n), $select: SELECT });
  const page = await graph<{ value: GMsg[] }>(env, id, `${search.path}?${qs}`);
  const rows = (await (async () => { const map = await folderMap(env, id); return page.value.map((m) => toRow(id, m, map)); })()).filter((r) => !q.unread || r.unread);
  if (rows.length) await upsertRows(env, rows);
  return rows.map((r) => r.id);
}
