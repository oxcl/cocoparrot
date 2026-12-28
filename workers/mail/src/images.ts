// Apple-Mail-style image privacy: when a message arrives we fetch its remote images ourselves, store them in R2, and
// at read time rewrite the HTML to point at our copies. The sender never learns when/where/on what device you read it.
import type { Env } from "./types";
import { addBytes } from "./storage";
import { signToken, sha256Hex } from "@coco/worker-kit";
import { sanitizeHtml, type SanitizeCtx } from "./html";
import * as P from "./providers";

const MAX_IMG = 5_000_000, MAX_PER_MSG = 40, MAX_TOTAL = 20_000_000;
const sha = sha256Hex;

/** Only public http(s) hosts on the standard ports. (Workers cannot reach private networks anyway; this is belt and braces.) */
function allowedUrl(u: URL) {
  if (u.protocol !== "https:" && u.protocol !== "http:") return false;
  if (u.port && u.port !== "80" && u.port !== "443") return false;
  const h = u.hostname.toLowerCase();
  if (h === "localhost" || h.endsWith(".local") || h.endsWith(".internal") || !h.includes(".")) return false;
  if (/^[\d.]+$/.test(h) || h.includes(":")) return false; // raw IPs
  return true;
}

function sniff(b: Uint8Array): string | null {
  const s = (o: number, t: string) => t.split("").every((c, i) => b[o + i] === c.charCodeAt(0));
  if (b[0] === 0x89 && s(1, "PNG")) return "image/png";
  if (b[0] === 0xff && b[1] === 0xd8) return "image/jpeg";
  if (s(0, "GIF8")) return "image/gif";
  if (s(0, "RIFF") && s(8, "WEBP")) return "image/webp";
  if (s(4, "ftypavif") || s(4, "ftypavis")) return "image/avif";
  if (s(0, "BM")) return "image/bmp";
  if (b[0] === 0 && b[1] === 0 && b[2] === 1 && b[3] === 0) return "image/x-icon";
  const head = new TextDecoder().decode(b.subarray(0, 512)).trimStart();
  if (/^(<\?xml[^>]*>\s*)?(<!--[\s\S]*?-->\s*)?<svg[\s>]/i.test(head)) return "image/svg+xml";
  return null;
}

type Fetched = { bytes: Uint8Array; mime: string } | { err: string };
async function fetchImage(url: string): Promise<Fetched> {
  let cur = new URL(url);
  for (let hop = 0; hop < 4; hop++) {
    if (!allowedUrl(cur)) return { err: `blocked ${cur.hostname}` };
    let r: Response;
    try {
      r = await fetch(cur.toString(), { redirect: "manual", signal: AbortSignal.timeout(8000), headers: { Accept: "image/*,*/*;q=0.5", "User-Agent": "Mozilla/5.0 (compatible; MailImageProxy/1.0)" } });
    } catch (e) { return { err: `error ${cur.hostname} ${String(e).slice(0, 60)}` }; }
    if (r.status >= 300 && r.status < 400 && r.headers.get("location")) { cur = new URL(r.headers.get("location")!, cur); continue; }
    if (!r.ok || !r.body) return { err: `http ${r.status} ${cur.hostname}` };
    if (Number(r.headers.get("content-length") ?? 0) > MAX_IMG) return { err: "too big" };
    const reader = r.body.getReader();
    const chunks: Uint8Array[] = []; let n = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      n += value.length;
      if (n > MAX_IMG) { await reader.cancel(); return { err: "too big" }; }
      chunks.push(value);
    }
    const bytes = new Uint8Array(n); let o = 0; for (const c of chunks) { bytes.set(c, o); o += c.length; }
    const mime = sniff(bytes); // trust the bytes, never the server's Content-Type
    return mime ? { bytes, mime } : { err: `not an image (${r.headers.get("content-type")}, ${n}B) ${cur.hostname}` };
  }
  return { err: "too many redirects" };
}

/** Collect remote image URLs of a message (without altering anything). */
export async function collectUrls(html: string): Promise<string[]> {
  const seen = new Set<string>();
  await sanitizeHtml(html, { collect: seen, img: () => null, cid: () => null });
  return [...seen];
}

/** Fetch every not-yet-known remote image of this message into R2. Safe to run repeatedly. */
export async function prefetchHtml(env: Env, accountId: number, msgId: string, html: string, budgetMs = 20000) {
  const urls = (await collectUrls(html)).slice(0, MAX_PER_MSG);
  if (!urls.length) return;
  const known = new Set((await env.DB.prepare("SELECT url_hash FROM mail_msg_images WHERE account_id=? AND msg_id=?").bind(accountId, msgId).all<{ url_hash: string }>()).results.map((r) => r.url_hash));
  const todo: { url: string; hash: string }[] = [];
  for (const url of urls) { const hash = await sha(url); if (!known.has(hash)) todo.push({ url, hash }); }
  const deadline = Date.now() + budgetMs;
  let total = 0, i = 0;
  const worker = async () => {
    while (i < todo.length && Date.now() < deadline && total < MAX_TOTAL) {
      const { url, hash } = todo[i++];
      const img = await fetchImage(url);
      let key: string | null = null;
      if ("bytes" in img) {
        total += img.bytes.length;
        key = "img/" + (await sha(img.bytes));
        await env.IMAGES.put(key, img.bytes, { httpMetadata: { contentType: img.mime } });
        await addBytes(env, "images", img.bytes.length).catch(() => {});
      }
      await env.DB.prepare("INSERT OR REPLACE INTO mail_msg_images (account_id,msg_id,url_hash,r2_key,mime) VALUES (?,?,?,?,?)").bind(accountId, msgId, hash, key, "bytes" in img ? img.mime : "fail: " + img.err).run();
    }
  };
  await Promise.all([worker(), worker(), worker(), worker()]);
}

/** Sanitize for display: remote images become signed links to OUR copies; anything not prefetched is dropped. */
export async function renderHtml(env: Env, accountId: number, msgId: string, html: string, cids: Map<string, string>): Promise<string> {
  const rows = (await env.DB.prepare("SELECT url_hash, r2_key, mime FROM mail_msg_images WHERE account_id=? AND msg_id=? AND r2_key IS NOT NULL").bind(accountId, msgId).all<{ url_hash: string; r2_key: string; mime: string }>()).results;
  const byHash = new Map(rows.map((r) => [r.url_hash, r]));
  const hashes = new Map<string, string>();
  for (const u of await collectUrls(html)) hashes.set(u, await sha(u));
  const links = new Map<string, string>();
  for (const [url, h] of hashes) {
    const r = byHash.get(h);
    if (r) links.set(url, `${env.BASE_URL}/img/${await signToken(env.SESSION_SECRET, { k: r.r2_key, m: r.mime }, 30 * 86400)}`);
  }
  const ctx: SanitizeCtx = { img: (u) => links.get(u) ?? null, cid: (c) => cids.get(c.toLowerCase()) ?? null };
  return sanitizeHtml(html, ctx);
}

export async function queueMessages(env: Env, accountId: number, ids: string[]) {
  if (!ids.length) return;
  const st = env.DB.prepare("INSERT OR IGNORE INTO mail_prefetch_queue (account_id,msg_id) VALUES (?,?)");
  await env.DB.batch(ids.map((id) => st.bind(accountId, id)));
}

/** Work through the queue (called right after new mail is detected, and by the 2-minute cron as a safety net). */
export async function processQueue(env: Env, limit = 6) {
  const { results } = await env.DB.prepare("SELECT account_id, msg_id, tries FROM mail_prefetch_queue ORDER BY rowid LIMIT ?").bind(limit).all<{ account_id: number; msg_id: string; tries: number }>();
  for (const q of results) {
    try {
      const m = await P.readMessage(env, q.account_id, q.msg_id);
      if (m.html) await prefetchHtml(env, q.account_id, q.msg_id, m.html);
      await env.DB.prepare("DELETE FROM mail_prefetch_queue WHERE account_id=? AND msg_id=?").bind(q.account_id, q.msg_id).run();
    } catch (e) {
      console.error("prefetch failed", q.account_id, q.msg_id, e);
      if (q.tries >= 2) await env.DB.prepare("DELETE FROM mail_prefetch_queue WHERE account_id=? AND msg_id=?").bind(q.account_id, q.msg_id).run();
      else await env.DB.prepare("UPDATE mail_prefetch_queue SET tries=tries+1 WHERE account_id=? AND msg_id=?").bind(q.account_id, q.msg_id).run();
    }
  }
}
