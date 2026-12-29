import type { Env } from "./types";
import { gmail } from "./google";
import { announceFresh, labelsOf, type Row } from "./rows";
import type { NativeFolder, FolderPage } from "./types";
import type { CocoQuery, DateRange } from "@coco/items";
import { gmailQuery } from "./providerquery";

interface GMessage {
  id: string;
  threadId: string;
  labelIds?: string[];
  snippet?: string;
  internalDate?: string;
  payload?: { headers?: { name: string; value: string }[] };
}

const header = (m: GMessage, name: string) =>
  m.payload?.headers?.find((h) => h.name.toLowerCase() === name.toLowerCase())?.value ?? null;

export function upsert(env: Env, accountId: number, m: GMessage) {
  const labels = m.labelIds ?? [];
  return env.DB.prepare(
    `INSERT INTO mail_messages (account_id,id,thread_id,internal_date,subject,from_addr,to_addr,snippet,labels,unread)
     VALUES (?,?,?,?,?,?,?,?,?,?)
     ON CONFLICT(account_id,id) DO UPDATE SET labels=excluded.labels, unread=excluded.unread, snippet=excluded.snippet`,
  ).bind(
    accountId, m.id, m.threadId, Number(m.internalDate ?? 0),
    header(m, "Subject"), header(m, "From"), header(m, "To"), m.snippet ?? "",
    JSON.stringify(labels), labels.includes("UNREAD") ? 1 : 0,
  );
}

/** The stored ones of these messages, each with its labels. */
async function knownLabels(env: Env, accountId: number, ids: string[]): Promise<Map<string, string>> {
  const known = new Map<string, string>();
  for (let i = 0; i < ids.length; i += 80) {
    const part = ids.slice(i, i + 80);
    const q = await env.DB.prepare(`SELECT id, labels FROM mail_messages WHERE account_id=? AND id IN (${part.map(() => "?").join(",")})`).bind(accountId, ...part).all<{ id: string; labels: string }>();
    q.results.forEach((r) => known.set(r.id, r.labels));
  }
  return known;
}

function toRow(accountId: number, m: GMessage): Row {
  const labels = m.labelIds ?? [];
  return {
    account_id: accountId, id: m.id, thread_id: m.threadId, internal_date: Number(m.internalDate ?? 0), subject: header(m, "Subject"),
    from_addr: header(m, "From"), to_addr: header(m, "To"), snippet: m.snippet ?? "", labels: JSON.stringify(labels), unread: labels.includes("UNREAD") ? 1 : 0,
  };
}

export async function fetchMeta(env: Env, accountId: number, id: string): Promise<GMessage | null> {
  try {
    return await gmail<GMessage>(env, accountId, `messages/${id}?format=metadata&metadataHeaders=Subject&metadataHeaders=From&metadataHeaders=To`);
  } catch (e: any) {
    if (e.status === 404) return null; // deleted between history and fetch
    throw e;
  }
}

export async function inChunks<T, R>(items: T[], size: number, fn: (x: T) => Promise<R>): Promise<R[]> {
  const out: R[] = [];
  for (let i = 0; i < items.length; i += size) out.push(...(await Promise.all(items.slice(i, i + size).map(fn))));
  return out;
}

// Kept at 30: the Workers free plan allows only 50 subrequests per invocation
async function fullSync(env: Env, accountId: number, limit = 30) {
  const profile = await gmail<{ historyId: string }>(env, accountId, "profile");
  const list = await gmail<{ messages?: { id: string }[] }>(env, accountId, `messages?maxResults=${limit}`);
  const msgs = (await inChunks(list.messages ?? [], 10, (m) => fetchMeta(env, accountId, m.id))).filter(Boolean) as GMessage[];
  if (msgs.length) await env.DB.batch(msgs.map((m) => upsert(env, accountId, m)));
  await env.DB.prepare("UPDATE mail_accounts SET history_id=? WHERE id=?").bind(profile.historyId, accountId).run();
  return { changed: msgs.length, deleted: 0 };
}

const sameLabels = (a: string[], b: string[]) => a.length === b.length && a.every((l) => b.includes(l));

/** Pull everything that changed since the stored historyId. Returns counts so callers can decide whether to notify. */
export async function syncAccount(env: Env, accountId: number): Promise<{ changed: number; deleted: number }> {
  const acc = await env.DB.prepare("SELECT history_id FROM mail_accounts WHERE id=?").bind(accountId).first<{ history_id: string | null }>();
  if (!acc?.history_id) return fullSync(env, accountId);

  const changed = new Set<string>();
  const deleted = new Set<string>();
  let pageToken: string | undefined;
  let latest = acc.history_id;
  try {
    do {
      const q = new URLSearchParams({ startHistoryId: acc.history_id, maxResults: "500" });
      if (pageToken) q.set("pageToken", pageToken);
      const h = await gmail<any>(env, accountId, `history?${q}`);
      for (const rec of h.history ?? []) {
        for (const x of rec.messagesAdded ?? []) changed.add(x.message.id);
        for (const x of rec.labelsAdded ?? []) changed.add(x.message.id);
        for (const x of rec.labelsRemoved ?? []) changed.add(x.message.id);
        for (const x of rec.messagesDeleted ?? []) { deleted.add(x.message.id); changed.delete(x.message.id); }
      }
      if (h.historyId) latest = h.historyId;
      pageToken = h.nextPageToken;
    } while (pageToken);
  } catch (e: any) {
    if (e.status === 404) return fullSync(env, accountId); // startHistoryId too old: resync
    throw e;
  }

  const ids = [...changed].filter((id) => !deleted.has(id));
  const msgs = (await inChunks(ids, 10, (id) => fetchMeta(env, accountId, id))).filter(Boolean) as GMessage[];
  const known = await knownLabels(env, accountId, msgs.map((m) => m.id));
  // What was changed from here comes back in the history: it is stored already.
  const news = msgs.filter((m) => !known.has(m.id) || !sameLabels(labelsOf(known.get(m.id)!), m.labelIds ?? []));
  const stmts = news.map((m) => upsert(env, accountId, m));
  for (const id of deleted) stmts.push(env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(accountId, id));
  stmts.push(env.DB.prepare("UPDATE mail_accounts SET history_id=? WHERE id=?").bind(latest, accountId));
  await env.DB.batch(stmts);
  // genuinely new mail (not stored before): image prefetch + push, same as every other provider
  await announceFresh(env, accountId, msgs.filter((m) => !known.has(m.id)).map((m) => toRow(accountId, m))).catch((e) => console.error("announce failed", e));
  return { changed: news.length, deleted: deleted.size };
}

/** Pull up to `n` messages with this label that are older than `beforeMs` from Gmail into D1. Returns how many Gmail returned. */
export async function backfill(env: Env, accountId: number, label: string, beforeMs: number, n: number): Promise<number> {
  const q = new URLSearchParams({ labelIds: label, maxResults: String(n), includeSpamTrash: "true", q: `before:${Math.ceil(beforeMs / 1000)}` });
  const list = await gmail<{ messages?: { id: string }[] }>(env, accountId, `messages?${q}`);
  const ids = (list.messages ?? []).map((m) => m.id);
  const msgs = (await inChunks(ids, 10, (id) => fetchMeta(env, accountId, id))).filter(Boolean) as GMessage[];
  if (msgs.length) await env.DB.batch(msgs.map((m) => upsert(env, accountId, m)));
  return ids.length;
}

const G_SYSTEM: Record<string, [string, number, string?]> = {
  INBOX: ["Inbox", 0, "INBOX"], STARRED: ["Starred", 1, "STARRED"], SENT: ["Sent", 2, "SENT"], DRAFT: ["Drafts", 3, "DRAFT"], IMPORTANT: ["Important", 4],
  SPAM: ["Spam", 5, "SPAM"], TRASH: ["Trash", 6, "TRASH"], CHAT: ["Chat", 7],
};
const G_CATEGORY: Record<string, string> = { CATEGORY_PERSONAL: "Primary", CATEGORY_SOCIAL: "Social", CATEGORY_PROMOTIONS: "Promotions", CATEGORY_UPDATES: "Updates", CATEGORY_FORUMS: "Forums" };

/** Gmail's own labels: system labels, the inbox categories (Primary/Social/Promotions/Updates/Forums) and the user's labels. */
export async function gmailFolders(env: Env, accountId: number): Promise<NativeFolder[]> {
  const r = await gmail<{ labels: { id: string; name: string; type: string }[] }>(env, accountId, "labels");
  const user = r.labels.filter((l) => l.type === "user");
  const byName = new Map(user.map((l) => [l.name, l.id]));
  const sys = r.labels.filter((l) => G_SYSTEM[l.id]).sort((a, b) => G_SYSTEM[a.id][1] - G_SYSTEM[b.id][1])
    .map((l): NativeFolder => ({ id: l.id, name: G_SYSTEM[l.id][0], kind: "system", label: G_SYSTEM[l.id][2] }));
  const cats = Object.keys(G_CATEGORY).filter((id) => r.labels.some((l) => l.id === id)).map((id): NativeFolder => ({ id, name: G_CATEGORY[id], kind: "category" }));
  const mine = user.sort((a, b) => a.name.localeCompare(b.name)).map((l): NativeFolder => ({
    id: l.id, name: l.name, kind: "label", parentId: l.name.includes("/") ? byName.get(l.name.slice(0, l.name.lastIndexOf("/"))) ?? null : null,
  }));
  return [...sys, ...cats, ...mine];
}

export async function gmailFolderPage(env: Env, accountId: number, labelId: string, cursor: string | null, limit: number): Promise<FolderPage> {
  const q = new URLSearchParams({ labelIds: labelId, maxResults: String(limit) });
  if (labelId === "SPAM" || labelId === "TRASH") q.set("includeSpamTrash", "true");
  if (cursor) q.set("pageToken", cursor);
  const list = await gmail<{ messages?: { id: string }[]; nextPageToken?: string }>(env, accountId, `messages?${q}`);
  const ids = (list.messages ?? []).map((m) => m.id);
  const msgs = (await inChunks(ids, 10, (id) => fetchMeta(env, accountId, id))).filter(Boolean) as GMessage[];
  if (msgs.length) await env.DB.batch(msgs.map((m) => upsert(env, accountId, m)));
  return { ids: msgs.map((m) => m.id), next: list.nextPageToken ?? null };
}

/** The whole conversation, also what was never listed here. */
export async function gmailThread(env: Env, accountId: number, threadId: string) {
  const t = await gmail<{ messages?: GMessage[] }>(env, accountId, `threads/${encodeURIComponent(threadId)}?format=metadata&metadataHeaders=Subject&metadataHeaders=From&metadataHeaders=To`);
  if (t.messages?.length) await env.DB.batch(t.messages.map((m) => upsert(env, accountId, m)));
}

/** Gmail's own search (same syntax as the Gmail box: from:, to:, is:unread, words). Caches what it finds; returns the ids. */
export async function gmailSearch(env: Env, accountId: number, q: CocoQuery, n: number, range: DateRange): Promise<string[]> {
  const list = await gmail<{ messages?: { id: string }[] }>(env, accountId, `messages?${new URLSearchParams({ q: gmailQuery(q, range), maxResults: String(n) })}`);
  const ids = (list.messages ?? []).map((m) => m.id);
  const msgs = (await inChunks(ids, 10, (id) => fetchMeta(env, accountId, id))).filter(Boolean) as GMessage[];
  if (msgs.length) await env.DB.batch(msgs.map((m) => upsert(env, accountId, m)));
  return msgs.map((m) => m.id);
}
