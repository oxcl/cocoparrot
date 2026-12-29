// What people write: saved as they write, on every device they use, and sent from here a few seconds after they say so,
// which is what makes "Undo" possible and lets a mail go out when the page or the app is gone. docs/mail/API.md §5
import { base64, decryptString, encryptString } from "@coco/worker-kit";
import { noticePush } from "@coco/items";
import { Hono, type Context } from "hono";
import { recipients } from "./addresses";
import { announce } from "./hub";
import { allowedAccount, type AppVars } from "./keys";
import * as P from "./providers";
import { cidOf, marksOf, outgoing, quoteOf, type Mark, type Quote } from "./rich";
import { notifyUser, principals } from "./push";
import type { Env } from "./types";

/** How long a mail can be taken back. */
export const UNDO_MS = 10_000;
/** A send that takes longer than this has died halfway. */
const STUCK_MS = 10 * 60_000;
/** What was sent or discarded is remembered this long, so that a phone coming back online doesn't bring it back. */
const REMEMBER_MS = 60 * 86_400_000;
const MAX_FILES = 25 * 1024 * 1024;
const MAX_CONTENT = 1_300_000; // encrypted, a row of D1 holds 2 MB

/** A file of a draft. With a `source` it is that attachment of a mail (a forwarded one), which the server fetches itself. */
interface DraftFile { id: string; name: string; type: string; size: number; source?: { account: number; message: string; attachment: string } }
interface Content {
  account: number | null; from: string | null; to: string; cc: string; bcc: string; subject: string; text: string;
  marks?: Mark[]; // none when nothing is formatted
  quote?: Quote; // what is answered or forwarded
  inReplyTo: string | null; references: string | null; threadId: string | null; files: DraftFile[];
}
interface DraftRow { id: string; user_id: number; rev: number; state: "draft" | "queued" | "sending" | "sent" | "discarded"; content: string | null; send_at: number | null; error: string | null; updated_at: number }

const folder = (id: string) => `draft/${id}/`;
const fileKey = (id: string, file: string) => folder(id) + file;
const ID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const FILE_ID = /^[\w-]{1,64}$/;

const open = async (env: Env, row: DraftRow): Promise<Content> => JSON.parse(await decryptString(env.TOKEN_ENC_KEY, row.content!));
const shown = async (env: Env, row: DraftRow) =>
  ({ id: row.id, rev: row.rev, state: row.state, sendAt: row.state === "queued" ? row.send_at : null, error: row.error, updatedAt: row.updated_at, ...(row.content ? await open(env, row) : {}) });

/** What a client saves, with nothing in it that doesn't belong. Null when it isn't a draft at all. */
function contentOf(b: any): Content | null {
  if (!b || typeof b !== "object") return null;
  const text = (v: unknown) => (typeof v === "string" ? v : ""), maybe = (v: unknown) => (typeof v === "string" && v ? v : null);
  const files = Array.isArray(b.files) ? b.files : [];
  if (files.length > 100 || files.some((f: any) => !FILE_ID.test(f?.id ?? ""))) return null;
  const words = text(b.text), listed: DraftFile[] = files.map((f: any) => ({
    id: f.id, name: text(f.name).slice(0, 255) || "attachment", type: text(f.type).slice(0, 200) || "application/octet-stream", size: Number(f.size) || 0,
    ...(f.source ? { source: { account: Number(f.source.account), message: text(f.source.message), attachment: text(f.source.attachment) } } : {}),
  }));
  const marks = marksOf(b.marks, words, listed), quote = quoteOf(b.quote);
  return {
    account: Number.isInteger(b.account) ? b.account : null, from: maybe(b.from), to: text(b.to), cc: text(b.cc), bcc: text(b.bcc), subject: text(b.subject), text: words, ...(marks.length ? { marks } : {}), ...(quote ? { quote } : {}),
    inReplyTo: maybe(b.inReplyTo), references: maybe(b.references), threadId: maybe(b.threadId),
    files: listed,
  };
}

const changed = (env: Env) => announce(env, { type: "drafts" });

async function removeFiles(env: Env, id: string) {
  const { objects } = await env.IMAGES.list({ prefix: folder(id) });
  if (objects.length) await env.IMAGES.delete(objects.map((o) => o.key));
}

async function copyFiles(env: Env, from: string, to: string) {
  for (const { key } of (await env.IMAGES.list({ prefix: folder(from) })).objects) {
    const o = await env.IMAGES.get(key);
    if (o) await env.IMAGES.put(folder(to) + key.slice(folder(from).length), await o.arrayBuffer());
  }
}

/** Copies the attachments that come from a mail into the draft: that mail may be moved or deleted before this one goes. */
async function fetchSources(env: Env, id: string, files: DraftFile[]) {
  for (const f of files) {
    if (!f.source || (await env.IMAGES.head(fileKey(id, f.id)))) continue;
    const a = await P.getAttachment(env, f.source.account, f.source.message, f.source.attachment)
      .catch((e) => { throw new Error(`"${f.name}" couldn't be attached: ${(e as Error).message}`); });
    await env.IMAGES.put(fileKey(id, f.id), a.bytes);
  }
}

type C = Context<{ Bindings: Env; Variables: AppVars }>;
const userOf = (c: C) => c.get("identity").userId;
const find = (env: Env, id: string, user: number) => env.DB.prepare("SELECT * FROM mail_drafts WHERE id=? AND user_id=?").bind(id, user).first<DraftRow>();
const refused = (error: string) => ({ error, code: "refused" });

export const draftsApi = new Hono<{ Bindings: Env; Variables: AppVars }>();

draftsApi.use("/:id/*", async (c, next) => (ID.test(c.req.param("id")) ? next() : c.json({ error: "bad draft id" }, 400)));

/** Everything the caller has written and not sent yet, newest first. */
draftsApi.get("/", async (c) => {
  const { results } = await c.env.DB.prepare("SELECT * FROM mail_drafts WHERE user_id=? AND state IN ('draft','queued','sending') ORDER BY updated_at DESC LIMIT 200").bind(userOf(c)).all<DraftRow>();
  return c.json({ items: await Promise.all(results.map((r) => shown(c.env, r))) });
});

/**
 * Saves a draft. `rev` is the revision it was made from (0: a new one). When it has been changed, sent or discarded elsewhere
 * since, nothing is saved (409) and the client keeps its own version under a new id, so nothing anyone wrote is lost;
 * `copyOf` names the draft whose files that one takes along.
 */
draftsApi.put("/:id", async (c) => {
  const id = c.req.param("id"), user = userOf(c), p = c.get("p");
  const body = await c.req.json<any>(), content = contentOf(body), rev = Number(body?.rev) || 0;
  if (!content) return c.json({ error: "bad draft" }, 400);
  if (content.account !== null && !allowedAccount(p, content.account)) return c.json({ error: "no access to that account" }, 403);
  if (content.files.some((f) => f.source && !(p.scopes.has("read") && allowedAccount(p, f.source.account)))) return c.json({ error: "no access to a forwarded file" }, 403);
  const plain = JSON.stringify(content);
  if (new TextEncoder().encode(plain).length > MAX_CONTENT) return c.json(refused("This mail is too long to save."), 413);
  if (rev === 0 && ID.test(body.copyOf ?? "") && !(await c.env.DB.prepare("SELECT 1 FROM mail_drafts WHERE id=?").bind(id).first()) && (await find(c.env, body.copyOf, user))) await copyFiles(c.env, body.copyOf, id);
  const secret = await encryptString(c.env.TOKEN_ENC_KEY, plain), now = Date.now();
  const saved = rev === 0
    ? await c.env.DB.prepare("INSERT INTO mail_drafts (id,user_id,content,updated_at) VALUES (?,?,?,?) ON CONFLICT(id) DO NOTHING RETURNING rev").bind(id, user, secret, now).first<{ rev: number }>()
    : await c.env.DB.prepare("UPDATE mail_drafts SET content=?, rev=rev+1, error=NULL, updated_at=? WHERE id=? AND user_id=? AND rev=? AND state='draft' RETURNING rev").bind(secret, now, id, user, rev).first<{ rev: number }>();
  if (!saved) {
    const row = await find(c.env, id, user);
    // The answer to the same request was lost on its way.
    if (row?.state === "draft" && JSON.stringify(await open(c.env, row)) === plain) return c.json({ rev: row.rev });
    return c.json({ error: "This draft was changed or sent on another device.", code: "conflict" }, 409);
  }
  c.executionCtx.waitUntil(Promise.all([changed(c.env), fetchSources(c.env, id, content.files).catch((e) => console.error("forwarded file", String(e)))])); // tried again at sending
  return c.json({ rev: saved.rev });
});

/** The bytes of a file the draft lists next. */
draftsApi.put("/:id/files/:file", async (c) => {
  const id = c.req.param("id"), file = c.req.param("file");
  if (!FILE_ID.test(file)) return c.json({ error: "bad file id" }, 400);
  if ((await find(c.env, id, userOf(c)))?.state !== "draft") return c.json({ error: "This draft was sent or discarded on another device.", code: "conflict" }, 409);
  if (Number(c.req.header("Content-Length")) > MAX_FILES) return c.json(refused("Attachments can be 25 MB in total."), 413);
  const bytes = await c.req.arrayBuffer();
  if (bytes.byteLength > MAX_FILES) return c.json(refused("Attachments can be 25 MB in total."), 413);
  await c.env.IMAGES.put(fileKey(id, file), bytes);
  return c.json({ ok: true });
});

/** A file of a draft back, for the images in its text. Only images are named as what they are: nothing here may run as a page. */
draftsApi.get("/:id/files/:file", async (c) => {
  const id = c.req.param("id"), file = c.req.param("file");
  const row = await find(c.env, id, userOf(c));
  const f = row?.content ? (await open(c.env, row)).files.find((x) => x.id === file) : undefined;
  const o = f && (await c.env.IMAGES.get(fileKey(id, file)));
  if (!f || !o) return c.json({ error: "not found" }, 404);
  const shows = /^image\/(png|jpe?g|gif|webp|avif|bmp)$/i.test(f.type);
  return new Response(o.body, { headers: {
    "Content-Type": shows ? f.type : "application/octet-stream", "Content-Disposition": shows ? "inline" : "attachment", "Content-Security-Policy": "default-src 'none'; sandbox",
    "X-Content-Type-Options": "nosniff", "Cache-Control": "private, max-age=86400",
  } });
});

draftsApi.delete("/:id", async (c) => {
  const id = c.req.param("id");
  const gone = await c.env.DB.prepare("UPDATE mail_drafts SET state='discarded', content=NULL, updated_at=? WHERE id=? AND user_id=? AND state='draft'").bind(Date.now(), id, userOf(c)).run();
  if (gone.meta.changes) c.executionCtx.waitUntil(Promise.all([changed(c.env), removeFiles(c.env, id)]));
  return c.json({ ok: true });
});

/** Sends it in {@link UNDO_MS}. Whatever can be wrong with it is said now. Asked again, it answers the same. */
draftsApi.post("/:id/send", async (c) => {
  const id = c.req.param("id"), user = userOf(c), p = c.get("p");
  const row = await find(c.env, id, user);
  if (!row || row.state === "discarded") return c.json({ error: "This draft was discarded on another device.", code: "conflict" }, 409);
  if (row.state !== "draft") return c.json({ state: row.state, sendAt: row.send_at });
  const d = await open(c.env, row);
  if (d.account === null || !allowedAccount(p, d.account)) return c.json(refused("Choose which address it is sent from."), 400);
  try { recipients(d); } catch (e) { return c.json(refused(`${(e as Error).message}.`.replace(/^no recipient/, "Add someone to send it to")), 400); }
  try { await fetchSources(c.env, id, d.files); } catch (e) { return c.json(refused((e as Error).message), 400); }
  let size = 0;
  for (const f of d.files) {
    const o = await c.env.IMAGES.head(fileKey(id, f.id));
    if (!o) return c.json(refused(`"${f.name}" wasn't uploaded. Remove it and attach it again.`), 400);
    size += o.size;
  }
  if (size > MAX_FILES) return c.json(refused("The attachments are over 25 MB in total."), 413);
  const sendAt = Date.now() + UNDO_MS;
  const queued = await c.env.DB.prepare("UPDATE mail_drafts SET state='queued', send_at=?, error=NULL, updated_at=? WHERE id=? AND rev=? AND state='draft'").bind(sendAt, Date.now(), id, row.rev).run();
  if (!queued.meta.changes) return c.json({ error: "This draft was changed on another device.", code: "conflict" }, 409);
  await wakeAt(c.env, sendAt);
  c.executionCtx.waitUntil(changed(c.env));
  return c.json({ state: "queued", sendAt });
});

/** Undo: a draft again, unless it has gone. */
draftsApi.post("/:id/cancel", async (c) => {
  const id = c.req.param("id"), user = userOf(c);
  const back = await c.env.DB.prepare("UPDATE mail_drafts SET state='draft', send_at=NULL, updated_at=? WHERE id=? AND user_id=? AND state='queued'").bind(Date.now(), id, user).run();
  const row = await find(c.env, id, user);
  if (row?.state !== "draft") return c.json({ error: "Too late: it has been sent.", code: "conflict" }, 409);
  if (back.meta.changes) c.executionCtx.waitUntil(changed(c.env));
  return c.json(await shown(c.env, row));
});

// ---------- sending ----------

/** Has the queue looked at when this mail is due. Should that fail, the cron finds it within two minutes. */
const wakeAt = (env: Env, at: number) =>
  env.OUTBOX.get(env.OUTBOX.idFromName("main")).fetch("https://outbox/", { method: "POST", body: String(at) }).catch((e) => console.error("outbox alarm", String(e)));

/** One object whose alarm goes off when the next mail is due. What is due is in the database. */
export class Outbox implements DurableObject {
  constructor(private state: DurableObjectState, private env: Env) {}
  private async wake(at: number) {
    const set = await this.state.storage.getAlarm();
    if (set === null || at < set) await this.state.storage.setAlarm(at);
  }
  async fetch(req: Request) {
    await this.wake(Number(await req.text()));
    return new Response("ok");
  }
  async alarm() {
    await sendDue(this.env);
    const next = await this.env.DB.prepare("SELECT MIN(send_at) AS at FROM mail_drafts WHERE state='queued'").first<{ at: number | null }>();
    if (next?.at) await this.wake(next.at);
  }
}

/** Sends every mail whose time has come. A mail is claimed first, so it is never sent twice, whoever else is at it. */
export async function sendDue(env: Env) {
  const { results: stuck } = await env.DB.prepare("SELECT * FROM mail_drafts WHERE state='sending' AND send_at<?").bind(Date.now() - STUCK_MS).all<DraftRow>();
  for (const row of stuck) await failed(env, row, "Sending was interrupted, so it may have gone out. Look in Sent before you send it again.");
  for (;;) {
    const now = Date.now();
    const row = await env.DB.prepare(
      "UPDATE mail_drafts SET state='sending', send_at=? WHERE id=(SELECT id FROM mail_drafts WHERE state='queued' AND send_at<=? ORDER BY send_at LIMIT 1) AND state='queued' RETURNING *").bind(now, now).first<DraftRow>();
    if (!row) return;
    let account: number;
    try { account = await sendOne(env, row); } catch (e) {
      console.error("sending failed", String(e));
      await failed(env, row, String((e as Error).message ?? e).slice(0, 500));
      continue;
    }
    // It has gone: nothing that fails from here on may bring it back.
    await env.DB.prepare("UPDATE mail_drafts SET state='sent', content=NULL, send_at=NULL, updated_at=? WHERE id=?").bind(Date.now(), row.id).run();
    await changed(env);
    await removeFiles(env, row.id).catch((e) => console.error("draft files", String(e)));
    await P.sync(env, account).catch((e) => console.error("sync after sending", String(e))); // so that Sent and the conversation show it
    await announce(env, { type: "mailbox", accountId: account });
  }
}

async function sendOne(env: Env, row: DraftRow): Promise<number> {
  const d = await open(env, row);
  // Whoever wrote it may have lost the right to send meanwhile.
  const p = (await principals(env, [row.user_id])).get(row.user_id);
  if (!p || p === "skip" || !p.scopes.has("send") || d.account === null || !allowedAccount(p, d.account)) throw new Error("This login may no longer send from that account.");
  const acc = await env.DB.prepare("SELECT email FROM mail_accounts WHERE id=?").bind(d.account).first<{ email: string }>();
  if (!acc) throw new Error("That account is no longer connected.");
  const { text, html, inline } = outgoing(d.text, d.marks ?? [], d.files, d.quote);
  const attachments = [];
  for (const f of d.files) {
    const o = await env.IMAGES.get(fileKey(row.id, f.id));
    if (!o) throw new Error(`"${f.name}" is missing. Remove it and attach it again.`);
    attachments.push({ filename: f.name, mimeType: f.type, data: base64(new Uint8Array(await o.arrayBuffer())), ...(inline.has(f.id) ? { cid: cidOf(f.id) } : {}) });
  }
  await P.send(env, { id: d.account, email: acc.email }, {
    from: d.from ?? undefined, to: d.to, cc: d.cc || undefined, bcc: d.bcc || undefined, subject: d.subject, text, html,
    inReplyTo: d.inReplyTo ?? undefined, references: d.references ?? undefined, threadId: d.threadId ?? undefined, attachments: attachments.length ? attachments : undefined,
  });
  return d.account;
}

/** Back to the drafts with the reason, and the phones say so: whoever wrote it believes it has gone. */
async function failed(env: Env, row: DraftRow, error: string) {
  const back = await env.DB.prepare("UPDATE mail_drafts SET state='draft', send_at=NULL, error=?, updated_at=? WHERE id=? AND state='sending'").bind(error, Date.now(), row.id).run();
  if (!back.meta.changes) return;
  await changed(env);
  await notifyUser(env, row.user_id, noticePush("mail", `unsent-${row.id}`, "A mail couldn't be sent. It is in your drafts, with the reason.")).catch((e) => console.error("unsent notice", String(e)));
}

export const forgetOldDrafts = (env: Env) => env.DB.prepare("DELETE FROM mail_drafts WHERE state IN ('sent','discarded') AND updated_at<?").bind(Date.now() - REMEMBER_MS).run();

/** How many the caller has, for the sidebar. */
export const countDrafts = async (env: Env, user: number) =>
  (await env.DB.prepare("SELECT COUNT(*) AS n FROM mail_drafts WHERE user_id=? AND state IN ('draft','queued','sending')").bind(user).first<{ n: number }>())!.n;
