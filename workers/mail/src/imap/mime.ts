// Bytes-aware MIME reader for IMAP messages: RFC 2047 headers, QP/base64, charsets, multipart, attachments addressed by part path ("1.2").
import { isCalendarFile, type CalendarPart } from "../mime";

const td = new TextDecoder();
const bin = (u: Uint8Array) => { let s = ""; for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000)); return s; };
const unbin = (s: string) => { const u = new Uint8Array(s.length); for (let i = 0; i < s.length; i++) u[i] = s.charCodeAt(i) & 255; return u; };

function decodeCharset(bytes: Uint8Array, cs?: string) {
  try { return new TextDecoder((cs ?? "utf-8").replace(/^"|"$/g, "").toLowerCase()).decode(bytes); } catch { return td.decode(bytes); }
}
function qpBytes(s: string, header = false): Uint8Array {
  if (header) s = s.replace(/_/g, " ");
  else s = s.replace(/=\r?\n/g, "");
  const out: number[] = [];
  for (let i = 0; i < s.length; i++) {
    if (s[i] === "=" && /^[0-9A-Fa-f]{2}$/.test(s.slice(i + 1, i + 3))) { out.push(parseInt(s.slice(i + 1, i + 3), 16)); i += 2; } else out.push(s.charCodeAt(i) & 255);
  }
  return new Uint8Array(out);
}
function b64Bytes(s: string): Uint8Array { try { return Uint8Array.from(atob(s.replace(/[^A-Za-z0-9+/]/g, "").replace(/^(.*?)(=*)$/, "$1").padEnd(Math.ceil(s.replace(/[^A-Za-z0-9+/]/g, "").length / 4) * 4, "=")), (c) => c.charCodeAt(0)); } catch { return new Uint8Array(0); } }

/** RFC 2047 encoded-words in a header value -> text. */
export function decodeWords(v: string): string {
  const s = v.replace(/(\?=)\s+(=\?)/g, "$1$2");
  return s.replace(/=\?([^?]+)\?([bBqQ])\?([^?]*)\?=/g, (_m, cs: string, e: string, t: string) => decodeCharset(e.toLowerCase() === "b" ? b64Bytes(t) : qpBytes(t, true), cs.replace(/\*.*$/, "")));
}
/** Header values arrive as binary strings; if they hold raw UTF-8 bytes, fix them up. */
const fixRaw = (v: string) => (/[\x80-\xff]/.test(v) ? (() => { try { return new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(unbin(v)); } catch { return v; } })() : v);

export interface Hdr { [k: string]: string }
export function splitHead(raw: string): { h: Hdr; head: string; body: string } {
  const m = /\r?\n\r?\n/.exec(raw);
  const head = m ? raw.slice(0, m.index) : raw;
  const body = m ? raw.slice(m.index + m[0].length) : "";
  const h: Hdr = {};
  for (const line of head.replace(/\r?\n[ \t]+/g, " ").split(/\r?\n/)) {
    const k = line.indexOf(":");
    if (k > 0) { const n = line.slice(0, k).trim().toLowerCase(); if (!(n in h)) h[n] = line.slice(k + 1).trim(); }
  }
  return { h, head, body };
}
export function param(v: string | undefined, name: string): string | undefined {
  if (!v) return;
  // RFC 2231: name*=utf-8''%41 and name*0*= continuations (single-segment form handled; continuations concatenated)
  const parts: string[] = []; let ext = false, cs = "utf-8";
  const re = new RegExp(`(?:^|;)\\s*${name}(?:\\*(\\d+))?(\\*)?\\s*=\\s*("(?:[^"\\\\]|\\\\.)*"|[^;]*)`, "gi");
  let m: RegExpExecArray | null, plain: string | undefined;
  while ((m = re.exec(v))) {
    let val = m[3].trim().replace(/^"|"$/g, "").replace(/\\(.)/g, "$1");
    if (m[1] || m[2]) {
      ext = true;
      if (m[2]) { const q = /^([^']*)'[^']*'(.*)$/.exec(val); if (q) { if (q[1]) cs = q[1]; val = q[2]; } val = "%" + "" + val; parts.push(`E${val.slice(1)}`); } else parts.push(val);
    } else plain = val;
  }
  if (ext && parts.length) {
    const joined = parts.map((p) => (p.startsWith("E") ? p.slice(1) : p)).join("");
    return decodeCharset(Uint8Array.from(joined.replace(/%([0-9a-fA-F]{2})/g, (_x, h: string) => String.fromCharCode(parseInt(h, 16))), (c) => c.charCodeAt(0)), cs);
  }
  return plain === undefined ? undefined : decodeWords(fixRaw(plain));
}
function decodeBody(body: string, cte: string): Uint8Array {
  const e = cte.toLowerCase();
  if (e === "base64") return b64Bytes(body);
  if (e === "quoted-printable") return qpBytes(body);
  return unbin(body);
}

export interface ParsedAttachment { filename: string; mimeType: string; size: number; attachmentId: string }
export interface ParsedMessage {
  headers: Hdr; text: string; html: string;
  attachments: ParsedAttachment[]; inline: { cid: string; attachmentId: string; mimeType: string; size: number }[];
  /** part path -> content (kept lazily by re-parsing; see extractPart) */
  calendar?: CalendarPart;
}

interface Walked { path: string; ct: string; h: Hdr; bytes: Uint8Array }
function walk(raw: string, visit: (p: Walked) => void, path = "") {
  const { h, body } = splitHead(raw);
  const ct = h["content-type"] ?? "text/plain";
  const mt = ct.split(";")[0].trim().toLowerCase();
  if (mt.startsWith("multipart/")) {
    const b = param(ct, "boundary");
    if (!b) return;
    const segs = body.split(new RegExp(`\\r?\\n?--${b.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}(?:--)?[ \\t]*(?:\\r?\\n|$)`)).slice(1);
    let i = 0;
    for (const seg of segs) { if (seg === "" && i === segs.length - 1) break; i++; walk(seg, visit, path ? `${path}.${i}` : String(i)); }
  } else if (mt === "message/rfc822" && /attachment/i.test(h["content-disposition"] ?? "")) {
    visit({ path: path || "1", ct, h, bytes: decodeBody(body, h["content-transfer-encoding"] ?? "7bit") });
  } else visit({ path: path || "1", ct, h, bytes: decodeBody(body, h["content-transfer-encoding"] ?? "7bit") });
}

export function parseMessage(rawBytes: Uint8Array): ParsedMessage {
  const raw = bin(rawBytes);
  const top = splitHead(raw);
  const out: ParsedMessage = { headers: Object.fromEntries(Object.entries(top.h).map(([k, v]) => [k, decodeWords(fixRaw(v))])), text: "", html: "", attachments: [], inline: [] };
  walk(raw, (p) => {
    const mt = p.ct.split(";")[0].trim().toLowerCase();
    const disp = p.h["content-disposition"] ?? "";
    const filename = param(disp, "filename") ?? param(p.ct, "name");
    const cid = p.h["content-id"]?.replace(/^<|>$/g, "").trim();
    const isAtt = /^attachment/i.test(disp) || !!filename || !/^text\/(plain|html)$/.test(mt);
    if (!isAtt) {
      const s = decodeCharset(p.bytes, param(p.ct, "charset"));
      if (mt === "text/html" && !out.html) out.html = s; else if (mt === "text/plain" && !out.text) out.text = s;
      return;
    }
    if (mt.startsWith("multipart/")) return;
    if (isCalendarFile(mt, filename)) {
      out.calendar ??= { text: decodeCharset(p.bytes, param(p.ct, "charset")) };
      if (!filename && !/^attachment/i.test(disp)) return; // a part of the message, not a file sent with it
    }
    if (cid && mt.startsWith("image/")) out.inline.push({ cid, attachmentId: p.path, mimeType: mt, size: p.bytes.length });
    if (filename || !cid) out.attachments.push({ filename: filename ?? (mt === "message/rfc822" ? "message.eml" : "attachment"), mimeType: mt, size: p.bytes.length, attachmentId: p.path });
  });
  return out;
}

export function extractPart(rawBytes: Uint8Array, path: string): { bytes: Uint8Array; filename: string; mimeType: string } | null {
  let found: { bytes: Uint8Array; filename: string; mimeType: string } | null = null;
  walk(bin(rawBytes), (p) => {
    if (p.path !== path) return;
    const filename = param(p.h["content-disposition"], "filename") ?? param(p.ct, "name") ?? "attachment";
    found = { bytes: p.bytes, filename, mimeType: p.ct.split(";")[0].trim().toLowerCase() };
  });
  return found;
}

/** Parse just the header block (for list rows). */
export function parseHeaders(rawBytes: Uint8Array): Hdr {
  const { h } = splitHead(bin(rawBytes) + "\r\n\r\n");
  return Object.fromEntries(Object.entries(h).map(([k, v]) => [k, decodeWords(fixRaw(v))]));
}
