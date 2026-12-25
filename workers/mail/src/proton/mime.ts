// Minimal MIME reader for Proton's decrypted "multipart/*" bodies (mail that arrived as PGP/MIME or from other providers).
import { fromBase64 } from "@coco/worker-kit";
import { isCalendarFile } from "../mime";

function headersOf(raw: string) {
  const m = /\r?\n\r?\n/.exec(raw);
  const head = m ? raw.slice(0, m.index) : raw;
  const body = m ? raw.slice(m.index + m[0].length) : "";
  const h: Record<string, string> = {};
  for (const line of head.replace(/\r?\n[ \t]+/g, " ").split(/\r?\n/)) {
    const k = line.indexOf(":");
    if (k > 0) h[line.slice(0, k).trim().toLowerCase()] = line.slice(k + 1).trim();
  }
  return { h, body };
}
const param = (v: string, name: string) => new RegExp(`${name}\\*?="?([^";]+)"?`, "i").exec(v)?.[1];

function decodeBody(body: string, enc: string, charset = "utf-8"): string {
  let bytes: Uint8Array;
  const e = enc.toLowerCase();
  if (e === "base64") bytes = fromBase64(body.replace(/\s+/g, ""));
  else if (e === "quoted-printable") {
    const s = body.replace(/=\r?\n/g, "");
    const out: number[] = [];
    for (let i = 0; i < s.length; i++) {
      if (s[i] === "=" && /^[0-9A-Fa-f]{2}$/.test(s.slice(i + 1, i + 3))) { out.push(parseInt(s.slice(i + 1, i + 3), 16)); i += 2; }
      else out.push(s.charCodeAt(i) & 0xff);
    }
    bytes = new Uint8Array(out);
  } else bytes = new TextEncoder().encode(body);
  try { return new TextDecoder(charset).decode(bytes); } catch { return new TextDecoder().decode(bytes); }
}

export function parseMime(raw: string): { text: string; html: string; calendar?: string } {
  const out: { text: string; html: string; calendar?: string } = { text: "", html: "" };
  (function walk(part: string) {
    const { h, body } = headersOf(part);
    const ct = h["content-type"] ?? "text/plain";
    if (/^multipart\//i.test(ct)) {
      const b = param(ct, "boundary");
      if (!b) return;
      for (const seg of body.split("--" + b).slice(1)) { if (seg.startsWith("--")) break; walk(seg.replace(/^\r?\n/, "")); }
    } else if (isCalendarFile(ct, param(h["content-disposition"] ?? "", "filename") ?? param(ct, "name"))) {
      out.calendar ??= decodeBody(body, h["content-transfer-encoding"] ?? "7bit", param(ct, "charset"));
    } else if (!/attachment/i.test(h["content-disposition"] ?? "")) {
      const t = decodeBody(body, h["content-transfer-encoding"] ?? "7bit", param(ct, "charset"));
      if (/^text\/html/i.test(ct) && !out.html) out.html = t;
      else if (/^text\/plain/i.test(ct) && !out.text) out.text = t;
    }
  })(raw);
  return out;
}
