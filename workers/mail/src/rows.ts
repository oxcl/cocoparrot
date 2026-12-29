import type { Env } from "./types";
import { decryptString } from "@coco/worker-kit";
import { queueMessages } from "./images";
import { notifyNewMail } from "./push";

/** Only mail that reaches us this soon after its date is announced to phones (a first sync of an old mailbox must not buzz). */
export const JUST_ARRIVED_MS = 15 * 60_000;

export interface Row {
  account_id: number; id: string; thread_id: string; internal_date: number;
  subject: string | null; from_addr: string | null; to_addr: string | null; snippet: string; labels: string; unread: number;
}

/** Shared by every provider: insert or refresh message rows. New recent INBOX mail is queued for image prefetch ("at delivery"). */
export async function upsertRows(env: Env, rows: Row[]) {
  if (!rows.length) return;
  const accountId = rows[0].account_id;
  const known = new Set<string>();
  for (let i = 0; i < rows.length; i += 80) {
    const part = rows.slice(i, i + 80);
    const q = await env.DB.prepare(`SELECT id FROM mail_messages WHERE account_id=? AND id IN (${part.map(() => "?").join(",")})`).bind(accountId, ...part.map((r) => r.id)).all<{ id: string }>();
    q.results.forEach((r) => known.add(r.id));
  }
  const stmt = env.DB.prepare(
    `INSERT INTO mail_messages (account_id,id,thread_id,internal_date,subject,from_addr,to_addr,snippet,labels,unread)
     VALUES (?,?,?,?,?,?,?,?,?,?)
     ON CONFLICT(account_id,id) DO UPDATE SET labels=excluded.labels, unread=excluded.unread, snippet=excluded.snippet, subject=excluded.subject`,
  );
  await env.DB.batch(rows.map((r) => stmt.bind(r.account_id, r.id, r.thread_id, r.internal_date, r.subject, r.from_addr, r.to_addr, r.snippet, r.labels, r.unread)));
  await announceFresh(env, accountId, rows.filter((r) => !known.has(r.id)));
}

/** For rows that were not stored before: queue image prefetch (recent inbox mail) and push-notify (inbox mail that has {@link JUST_ARRIVED_MS just arrived}).
 *  Every provider's write path must end here, or its new mail never buzzes the phone. */
export async function announceFresh(env: Env, accountId: number, added: Row[]) {
  const recent = Date.now() - 3 * 86400_000;
  const fresh = added.filter((r) => r.internal_date > recent && r.labels.includes('"INBOX"'));
  await queueMessages(env, accountId, fresh.map((r) => r.id));
  const justNow = fresh.filter((r) => r.internal_date > Date.now() - JUST_ARRIVED_MS);
  if (justNow.length) await notifyNewMail(env, accountId, justNow).catch((e) => console.error("push failed", e));
}

/** The provider gave a message that was moved another id: its row stays the same one, with what is only kept here. */
export const renameMessage = (env: Env, accountId: number, from: string, to: string) => env.DB.batch([
  env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(accountId, to), // announced before we got here
  env.DB.prepare("UPDATE mail_messages SET id=? WHERE account_id=? AND id=?").bind(to, accountId, from),
]);

/** Proton rows keep subject/from/to encrypted at rest ("enc:" prefix); decrypt them for the API. */
export async function unrest<T extends Record<string, any>>(env: Env, rows: T[]): Promise<T[]> {
  const f = async (v: unknown) => (typeof v === "string" && v.startsWith("enc:") ? decryptString(env.TOKEN_ENC_KEY, v.slice(4)) : v);
  return Promise.all(rows.map(async (r) => ({ ...r, subject: await f(r.subject), from_addr: await f(r.from_addr), to_addr: await f(r.to_addr) })));
}

/** The labels column (a JSON array) as a list. */
export const labelsOf = (labels: string): string[] => { try { const l = JSON.parse(labels); return Array.isArray(l) ? l : []; } catch { return []; } };

/** Message rows as a list sends them: decrypted, with their labels (the phone needs to know sent mail and drafts). */
export const listRows = async <T extends Record<string, any>>(env: Env, rows: T[]) => (await unrest(env, rows)).map((r) => ({ ...r, labels: labelsOf(r.labels) }));
