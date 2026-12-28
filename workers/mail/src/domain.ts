// Own domains: Cloudflare Email Routing -> this Worker's email() handler. One account per domain; every address is an "alias" inside it.
import { announce } from "./hub";
import { EmailMessage } from "cloudflare:email";
import { randomHex } from "@coco/worker-kit";
import type { Env, NativeFolder, FolderPage } from "./types";
import { parseMessage, extractPart, type ParsedMessage } from "./imap/mime";
import { upsertRows } from "./rows";
import { addBytes } from "./storage";
import { recipients, showAddresses } from "./addresses";
import { buildMime, referencesOf, type CalendarOut, type OutAttachment } from "./mime";

const MAX_BYTES = 25 * 1024 * 1024;
const key = (acct: number, id: string) => `mail/${acct}/${id}.eml`;
const hex = () => randomHex(12);
/** A conversation goes by the Message-ID of its first mail: answers name it first in their References. */
const threadOf = (messageId: string) => `t-${messageId.replace(/[<>\s]/g, "")}`.slice(0, 120);

/** Cloudflare (the receiving MX) prepends an Authentication-Results header and an X-CF-SpamH-Score. Read them from the raw
 *  header block: only the FIRST Authentication-Results field counts, and only if it was added by mx.cloudflare.net. */
export function cfVerdict(raw: Uint8Array): { dmarc: string; spf: string; dkim: string; score: number | null; spam: boolean } {
  const head = new TextDecoder("latin1").decode(raw.subarray(0, Math.min(raw.length, 64 * 1024))).split(/\r?\n\r?\n/)[0].replace(/\r?\n[ \t]+/g, " ");
  const first = head.split(/\r?\n/).find((l) => /^authentication-results:/i.test(l)) ?? "";
  const trusted = /^authentication-results:\s*mx\.cloudflare\.net\b/i.test(first);
  const pick = (k: string) => (trusted ? first.match(new RegExp(`\\b${k}=(\\w+)`, "i"))?.[1]?.toLowerCase() : undefined) ?? "none";
  const sc = head.split(/\r?\n/).find((l) => /^x-cf-spamh-score:/i.test(l))?.split(":")[1]?.trim();
  const score = sc !== undefined && sc !== "" && !Number.isNaN(Number(sc)) ? Number(sc) : null;
  const dmarc = pick("dmarc"), spf = pick("spf"), dkim = pick("dkim");
  // Cloudflare already rejects mail failing the sender's own DMARC policy / with no SPF+DKIM at all; this catches the rest.
  const spam = dmarc === "fail" || (score !== null && score >= SPAM_SCORE);
  return { dmarc, spf, dkim, score, spam };
}
export const SPAM_SCORE = 5; // Cloudflare's scale is undocumented (0 = neutral, negative = trusted); tune from real mail

/** What of a mail's HTML is no readable text: tags, comments, and the insides of scripts, styles and the title. */
export const NOT_TEXT = /<(style|script|title)\b[\s\S]*?<\/\1\s*>|<!--[\s\S]*?-->|<[^>]+>/gi;

/** Whether `local` (the part before the @) is `prefix` and then words of small letters and digits joined by hyphens, 40 characters at most. */
export const opensWith = (prefix: string | null, local: string) =>
  !!prefix && local.length <= 40 && local.startsWith(prefix) && /^[a-z0-9]+(-[a-z0-9]+)*$/.test(local.slice(prefix.length));

export async function receive(msg: ForwardableEmailMessage, env: Env) {
  const to = msg.to.toLowerCase(), [local, domain = ""] = to.split("@");
  const acc = await env.DB.prepare("SELECT id,catch_all,open_prefix FROM mail_accounts WHERE provider='domain' AND email=? AND status='ok'").bind(domain)
    .first<{ id: number; catch_all: number; open_prefix: string | null }>();
  if (!acc) return msg.setReject("550 unknown domain");
  if (msg.rawSize > MAX_BYTES) return msg.setReject("552 message too large");
  let al = await env.DB.prepare("SELECT enabled,tier FROM mail_aliases WHERE account_id=? AND address=?").bind(acc.id, to).first<{ enabled: number; tier: string | null }>();
  if (!al) {
    if (!acc.catch_all && !opensWith(acc.open_prefix, local)) return msg.setReject("550 no such address");
    await env.DB.prepare("INSERT OR IGNORE INTO mail_aliases (account_id,address) VALUES (?,?)").bind(acc.id, to).run();
    al = { enabled: 1, tier: null };
  }
  if (!al.enabled) return msg.setReject("550 address disabled");

  const raw = new Uint8Array(await new Response(msg.raw).arrayBuffer());
  const id = hex();
  await env.IMAGES.put(key(acc.id, id), raw);
  await addBytes(env, "mail", raw.length).catch(() => {});
  const p = parseMessage(raw), h = p.headers;
  const verdict = cfVerdict(raw), spam = verdict.spam;
  const date = Date.parse(h["date"] ?? "") || Date.now();
  const text = (p.text || p.html.replace(NOT_TEXT, " ")).replace(/\s+/g, " ").trim();
  const first = h["references"]?.trim().split(/\s+/)[0] || h["in-reply-to"] || h["message-id"];
  await upsertRows(env, [{
    account_id: acc.id, id, thread_id: first ? threadOf(first) : id, internal_date: Math.min(date, Date.now()),
    subject: h["subject"] ?? "", from_addr: h["from"] ?? msg.from, to_addr: to, snippet: text.slice(0, 160),
    labels: JSON.stringify([spam ? "SPAM" : "INBOX", "UNREAD"]), unread: 1,
  }]);
  await env.DB.batch([
    env.DB.prepare("UPDATE mail_messages SET tier=? WHERE account_id=? AND id=?").bind(al.tier, acc.id, id),
    env.DB.prepare("UPDATE mail_aliases SET last_at=?, count=count+1 WHERE account_id=? AND address=?").bind(Date.now(), acc.id, to),
  ]);
  await announce(env, { type: "mailbox", accountId: acc.id, changed: 1, deleted: 0 });
}

async function load(env: Env, acct: number, id: string): Promise<Uint8Array> {
  const o = await env.IMAGES.get(key(acct, id));
  if (!o) throw new Error("message body not found");
  return new Uint8Array(await o.arrayBuffer());
}

export async function domainRead(env: Env, acct: number, id: string) {
  const row = await env.DB.prepare("SELECT thread_id,labels FROM mail_messages WHERE account_id=? AND id=?").bind(acct, id).first<{ thread_id: string; labels: string }>();
  if (!row) throw new Error("message not found");
  const m: ParsedMessage = parseMessage(await load(env, acct, id)), h = m.headers;
  return {
    id, threadId: row.thread_id, labels: JSON.parse(row.labels) as string[],
    subject: h["subject"] ?? "", from: h["from"] ?? "", to: h["to"] ?? "", cc: h["cc"] ?? "", date: h["date"] ?? "", messageId: h["message-id"] ?? "", replyTo: h["reply-to"] ?? "", references: h["references"] ?? "",
    text: m.text, html: m.html, attachments: m.attachments, inline: m.inline, calendar: m.calendar,
    listUnsubscribe: h["list-unsubscribe"] ?? "", listUnsubscribePost: h["list-unsubscribe-post"] ?? "",
  };
}

export async function domainAttachment(env: Env, acct: number, id: string, attId: string) {
  const p = extractPart(await load(env, acct, id), attId);
  if (!p) throw new Error("attachment not found");
  return p;
}

/** Labels live only in our DB for domain accounts. */
export async function domainModify(env: Env, acct: number, id: string, add: string[], remove: string[]) {
  const row = await env.DB.prepare("SELECT labels FROM mail_messages WHERE account_id=? AND id=?").bind(acct, id).first<{ labels: string }>();
  if (!row) throw new Error("message not found");
  const set = new Set<string>(JSON.parse(row.labels));
  const place = ["INBOX", "SPAM", "TRASH"];
  for (const l of add) { if (place.includes(l)) place.forEach((x) => set.delete(x)); set.add(l); }
  for (const l of remove) set.delete(l);
  if (!place.some((x) => set.has(x)) && !add.includes("ARCHIVE") && remove.includes("INBOX")) set.add("ARCHIVE"); else if (place.some((x) => set.has(x))) set.delete("ARCHIVE");
  await env.DB.prepare("UPDATE mail_messages SET labels=?, unread=? WHERE account_id=? AND id=?").bind(JSON.stringify([...set]), set.has("UNREAD") ? 1 : 0, acct, id).run();
}

export const DOMAIN_FOLDERS: NativeFolder[] = [
  { id: "INBOX", name: "Inbox", kind: "system", label: "INBOX" }, { id: "STARRED", name: "Starred", kind: "system", label: "STARRED" },
  { id: "ARCHIVE", name: "Archive", kind: "system", label: "ARCHIVE" }, { id: "SPAM", name: "Spam", kind: "system", label: "SPAM" }, { id: "TRASH", name: "Trash", kind: "system", label: "TRASH" },
];

export async function domainFolderPage(env: Env, acct: number, label: string, cursor: string | null, limit: number): Promise<FolderPage> {
  const before = cursor ? Number(cursor) : Number.MAX_SAFE_INTEGER;
  const { results } = await env.DB.prepare("SELECT id,internal_date FROM mail_messages WHERE account_id=? AND labels LIKE ? AND internal_date<? ORDER BY internal_date DESC LIMIT ?")
    .bind(acct, `%"${label.replace(/[^A-Z_]/g, "")}"%`, before, limit).all<{ id: string; internal_date: number }>();
  return { ids: results.map((r) => r.id), next: results.length === limit ? String(results[results.length - 1].internal_date) : null };
}

/** Send from an address on this domain (a reply from the alias the mail came to, or any address you choose). Stored locally as Sent. */
export async function domainSend(env: Env, acc: { id: number; email: string }, b: {
  from?: string; to: string; cc?: string; bcc?: string; subject: string; text: string; html?: string; threadId?: string; inReplyTo?: string; references?: string; attachments?: OutAttachment[]; calendar?: CalendarOut;
}) {
  if (!env.EMAIL) throw new Error("sending is not configured on this server (no EMAIL binding)");
  const from = String(b.from ?? "").trim().toLowerCase();
  if (!from.endsWith("@" + acc.email) || !/^[a-z0-9][a-z0-9._+-]{0,63}@/.test(from)) throw new Error(`"from" must be an address @${acc.email}`);
  await env.DB.prepare("INSERT OR IGNORE INTO mail_aliases (account_id,address) VALUES (?,?)").bind(acc.id, from).run();
  const all = recipients(b), [to, cc, bcc] = [all.to, all.cc, all.bcc].map((l) => l.map((a) => a.address));
  const headers: Record<string, string> = {};
  if (b.inReplyTo) { headers["In-Reply-To"] = b.inReplyTo; headers["References"] = referencesOf(b); }
  const id = hex(), now = Date.now();
  const mimeOf = (messageId?: string) => buildMime({ from, to: showAddresses(all.to), cc: showAddresses(all.cc) || undefined, subject: b.subject, text: b.text, html: b.html, inReplyTo: b.inReplyTo, references: b.references, attachments: b.attachments, calendar: b.calendar, messageId, date: new Date(now).toUTCString() });
  let r: { messageId?: string };
  try {
    // Only a finished MIME message can have a calendar part, and it goes to one recipient.
    r = b.calendar ? await env.EMAIL.send(new EmailMessage(from, to[0], mimeOf(`<${id}@${acc.email}>`))) : await env.EMAIL.send({
      from, to, ...(cc.length ? { cc } : {}), ...(bcc.length ? { bcc } : {}), subject: b.subject, text: b.text, ...(b.html ? { html: b.html } : {}), headers,
      ...(b.attachments?.length ? { attachments: b.attachments.map((a) => ({ content: a.data, filename: a.filename, type: a.mimeType, ...(a.cid ? { disposition: "inline" as const, contentId: a.cid } : { disposition: "attachment" as const }) })) } : {}),
    });
  } catch (e: any) { throw new Error(`${e?.code ? e.code + ": " : ""}${e?.message ?? e}`); }
  // keep our own copy so it appears in Sent (Bcc is not in the stored headers)
  const bytes = new TextEncoder().encode(mimeOf(r.messageId));
  await env.IMAGES.put(key(acc.id, id), bytes);
  await addBytes(env, "mail", bytes.length).catch(() => {});
  await env.DB.prepare("INSERT INTO mail_messages (account_id,id,thread_id,internal_date,subject,from_addr,to_addr,snippet,labels,unread) VALUES (?,?,?,?,?,?,?,?,?,0)")
    .bind(acc.id, id, b.threadId ?? (r.messageId ? threadOf(r.messageId) : id), now, b.subject, from, showAddresses(all.to), b.text.replace(/\s+/g, " ").slice(0, 160), JSON.stringify(["SENT"])).run();
  await env.DB.prepare("UPDATE mail_aliases SET last_at=? WHERE account_id=? AND address=?").bind(now, acc.id, from).run();
  await env.DB.batch([
    env.DB.prepare("UPDATE mail_messages SET delivery='sent' WHERE account_id=? AND id=?").bind(acc.id, id),
    env.DB.prepare("INSERT OR REPLACE INTO mail_outbound (account_id,id,msgid) VALUES (?,?,?)").bind(acc.id, id, normId(r.messageId ?? "")),
    ...[...to, ...cc, ...bcc].map((rcpt) => env.DB.prepare("INSERT OR REPLACE INTO mail_delivery (account_id,id,recipient,status,detail,ts) VALUES (?,?,?,?,?,?)").bind(acc.id, id, rcpt.toLowerCase(), "sent", "accepted by Cloudflare Email Service", now)),
  ]);
  return { id, messageId: r.messageId };
}

/** RFC 2369 / 8058 List-Unsubscribe: https and mailto targets, and whether the https one accepts the one-click POST. */
export function parseUnsubscribe(list?: string, post?: string): { https?: string; mailto?: string; oneClick: boolean } | null {
  const targets = [...(list ?? "").matchAll(/<([^>]+)>/g)].map((m) => m[1].trim());
  const https = targets.find((t) => /^https:\/\//i.test(t)), mailto = targets.find((t) => /^mailto:/i.test(t));
  if (!https && !mailto) return null;
  return { https, mailto, oneClick: !!https && /list-unsubscribe\s*=\s*one-click/i.test(post ?? "") };
}

const normId = (x: string) => x.replace(/[<>\s]/g, "").toLowerCase();
const RANK: Record<string, number> = { sent: 0, delivered: 1, deferred: 2, rejected: 3, failed: 3, complained: 3, bounced: 4 };

/** Queue consumer: Cloudflare Email Sending lifecycle events -> per-recipient delivery rows + a summary on the message. */
export async function handleDeliveryEvents(batch: MessageBatch<any>, env: Env) {
  for (const msg of batch.messages) {
    const e = msg.body ?? {}, pl = e.payload ?? {}, status = String(pl.delivery?.status ?? String(e.type ?? "").split(".").pop() ?? "");
    const recipient = String(pl.recipient ?? "").toLowerCase();
    if (!status || !recipient) { msg.ack(); continue; }
    // match: Email Service message id first (format may differ between send() and events), else sender + recipient + subject
    const mid = normId(String(pl.messageId ?? ""));
    let row = mid ? await env.DB.prepare("SELECT account_id,id FROM mail_outbound WHERE msgid=? OR msgid LIKE ?").bind(mid, `${mid}@%`).first<{ account_id: number; id: string }>() : null;
    if (!row) row = await env.DB.prepare(
      `SELECT m.account_id,m.id FROM mail_messages m WHERE m.labels LIKE '%"SENT"%' AND m.delivery IS NOT NULL AND m.from_addr=? AND m.to_addr LIKE ? AND m.subject=? AND m.internal_date>? ORDER BY m.internal_date DESC LIMIT 1`)
      .bind(String(pl.sender ?? "").toLowerCase(), `%${recipient}%`, String(pl.subject ?? ""), Date.now() - 3 * 86400_000).first<{ account_id: number; id: string }>();
    const d = pl.delivery ?? {}, detail = [d.smtpResponse ?? d.smtpStatusCode, pl.bounce?.reason, pl.rejection?.detail, pl.complaint?.type && `complaint: ${pl.complaint.type}`, d.provider && `via ${d.provider}`].filter(Boolean).join(" · ");
    await env.DB.prepare("INSERT INTO mail_push_log (ts,device,event,detail) VALUES (?,?,?,?)").bind(Date.now(), null, "delivery", `${status} ${recipient} ${row ? "matched " + row.id : "NO MATCH " + mid}`.slice(0, 300)).run().catch(() => {});
    if (!row) { msg.ack(); continue; }
    const ts = Date.parse(e.metadata?.eventTimestamp ?? "") || Date.now();
    await env.DB.prepare("INSERT OR REPLACE INTO mail_delivery (account_id,id,recipient,status,detail,ts) VALUES (?,?,?,?,?,?)").bind(row.account_id, row.id, recipient, status, detail.slice(0, 300), ts).run();
    const all = (await env.DB.prepare("SELECT status FROM mail_delivery WHERE account_id=? AND id=?").bind(row.account_id, row.id).all<{ status: string }>()).results.map((r) => r.status);
    const worst = all.reduce((a, b) => ((RANK[b] ?? 0) > (RANK[a] ?? 0) ? b : a), "sent");
    const summary = all.every((s) => s === "delivered") ? "delivered" : RANK[worst] >= 2 ? worst : all.some((s) => s === "delivered") ? "sent" : "sent";
    await env.DB.prepare("UPDATE mail_messages SET delivery=? WHERE account_id=? AND id=?").bind(summary, row.account_id, row.id).run();
    await announce(env, { type: "mailbox", accountId: row.account_id });
    msg.ack();
  }
}

export async function deliveryInfo(env: Env, acct: number, id: string) {
  const m = await env.DB.prepare("SELECT delivery FROM mail_messages WHERE account_id=? AND id=?").bind(acct, id).first<{ delivery: string | null }>();
  if (!m?.delivery) return null;
  const { results } = await env.DB.prepare("SELECT recipient AS \"to\",status,detail,ts FROM mail_delivery WHERE account_id=? AND id=? ORDER BY recipient").bind(acct, id).all();
  return { status: m.delivery, recipients: results };
}
