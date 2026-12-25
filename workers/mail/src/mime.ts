import { base64url, fromBase64url, base64 } from "@coco/worker-kit";
import { headerAddresses } from "./addresses";

export interface Part { partId?: string; headers?: { name: string; value: string }[]; mimeType?: string; filename?: string; body?: { data?: string; size?: number; attachmentId?: string }; parts?: Part[] }

export interface InlineImage { cid: string; attachmentId: string; mimeType: string; size: number }
const dec = new TextDecoder();

/** Where a message's calendar file is, when a provider has one that is not (only) an attachment. `mime`: only in the raw message (Outlook). */
export type CalendarPart = { text: string } | { attachmentId: string } | { mime: true };
export const isCalendarFile = (mimeType?: string, filename?: string) => /^\s*(text\/calendar|application\/ics)\s*(;|$)/i.test(mimeType ?? "") || /\.ics$/i.test(filename?.trim() ?? "");

export function extractBodies(root: Part) {
  let text = "", html = "";
  const attachments: { filename: string; mimeType: string; size: number; attachmentId: string; forwarded?: true }[] = [];
  const inline: InlineImage[] = [];
  let calendar: CalendarPart | undefined;
  // `forwarded`: inside an attached mail that has no file to list; its calendar is not this message's.
  const walk = (p: Part, forwarded: boolean) => {
    // A calendar part of the message itself: Gmail gives a small one inline, and one without a name isn't an attachment below.
    if (!forwarded && !calendar && isCalendarFile(p.mimeType, p.filename)) {
      if (p.body?.data) calendar = { text: dec.decode(fromBase64url(p.body.data)) };
      else if (p.body?.attachmentId) calendar = { attachmentId: p.partId ?? p.body.attachmentId };
    }
    const cid = p.headers?.find((h) => h.name.toLowerCase() === "content-id")?.value?.replace(/^<|>$/g, "");
    if (cid && p.body?.attachmentId && /^image\//i.test(p.mimeType ?? "")) inline.push({ cid, attachmentId: p.partId ?? p.body.attachmentId, mimeType: p.mimeType!, size: p.body.size ?? 0 });
    const mail = p.mimeType === "message/rfc822";
    const filename = p.filename || (mail ? "message.eml" : "");
    if (filename && p.body?.attachmentId) {
      attachments.push({ filename, mimeType: p.mimeType ?? "application/octet-stream", size: p.body.size ?? 0, attachmentId: p.partId ?? p.body.attachmentId, ...(forwarded ? { forwarded } : {}) }); // partId is stable; Gmail's own attachmentId changes between fetches
      if (mail) return; // an attached mail is a file, not part of this one
    } else if (p.body?.data) {
      const s = dec.decode(fromBase64url(p.body.data));
      if (p.mimeType === "text/plain" && !text) text = s;
      else if (p.mimeType === "text/html" && !html) html = s;
    }
    p.parts?.forEach((part) => walk(part, forwarded || mail));
  };
  walk(root, false);
  return { text, html, attachments, inline, calendar };
}

const hdrSafe = (s: string) => s.replace(/[\r\n]+/g, " ");
const encWord = (s: string) => (/^[\x20-\x7e]*$/.test(s) ? hdrSafe(s) : `=?UTF-8?B?${base64(hdrSafe(s))}?=`);

/** With a `cid` it is an image inside the HTML. */
export interface OutAttachment { filename: string; mimeType: string; data: string /* base64 */; cid?: string }
/** An iTIP message (RFC 6047): sent as the other form of the text, which is how calendars recognise an answer. */
export interface CalendarOut { method: "REPLY"; text: string }
/** The same as a file, for where the parts of a message can't be chosen. */
export const calendarAttachment = (c: CalendarOut): OutAttachment => ({ filename: "invite.ics", mimeType: `text/calendar; charset=utf-8; method=${c.method}`, data: base64(c.text) });
const wrap76 = (s: string) => s.replace(/(.{76})/g, "$1\r\n");
const fileName = (n: string) => `filename="${hdrSafe(n).replace(/[^\x20-\x7e]|"/g, "_")}"; filename*=UTF-8''${encodeURIComponent(n)}`;

export interface MimeIn { from: string; to: string; cc?: string; bcc?: string; subject: string; text: string; html?: string; inReplyTo?: string; references?: string; attachments?: OutAttachment[]; messageId?: string; date?: string; calendar?: CalendarOut }
export function buildRaw(o: MimeIn): string { return base64url(buildMime(o)); }

/** The mails before this one in its conversation, oldest first: what the answered mail named, then that mail. A long list keeps its start and its end. */
export function referencesOf(o: { inReplyTo?: string; references?: string }): string {
  const ids = [...new Set([...(o.references ?? "").split(/\s+/), o.inReplyTo ?? ""].filter(Boolean))];
  return (ids.length > 12 ? [ids[0], ...ids.slice(-11)] : ids).join(" ");
}

/** The RFC 5322 message as CRLF text (SMTP/IMAP APPEND use this directly; Gmail's API wants it base64url, see buildRaw). */
export function buildMime(o: MimeIn): string {
  const body = wrap76(base64(o.text));
  const boundary = "=_cocomail_" + crypto.randomUUID();
  const inline = o.html ? o.attachments?.filter((a) => a.cid) ?? [] : [], files = o.attachments?.filter((a) => !inline.includes(a)) ?? [];
  const head = [
    `From: ${headerAddresses(o.from)}`,
    ...(o.to ? [`To: ${headerAddresses(o.to)}`] : []),
    ...(o.cc ? [`Cc: ${headerAddresses(o.cc)}`] : []),
    ...(o.bcc ? [`Bcc: ${headerAddresses(o.bcc)}`] : []), // Gmail strips this header when delivering and only uses it for routing
    `Subject: ${encWord(o.subject)}`,
    ...(o.messageId ? [`Message-ID: ${hdrSafe(o.messageId)}`] : []),
    ...(o.date ? [`Date: ${hdrSafe(o.date)}`] : []),
    "MIME-Version: 1.0",
    ...(o.inReplyTo ? [`In-Reply-To: ${hdrSafe(o.inReplyTo)}`, `References: ${hdrSafe(referencesOf(o))}`] : []),
  ];
  const plainPart = ['Content-Type: text/plain; charset="UTF-8"', "Content-Transfer-Encoding: base64", "", body];
  const filePart = (a: OutAttachment) => [`Content-Type: ${hdrSafe(a.mimeType || "application/octet-stream")}`, "Content-Transfer-Encoding: base64",
    ...(a.cid ? [`Content-ID: <${hdrSafe(a.cid)}>`] : []), `Content-Disposition: ${a.cid ? "inline" : "attachment"}; ${fileName(a.filename)}`, "", wrap76(a.data)];
  const alternative = "=_cocomail_" + crypto.randomUUID(), related = "=_cocomail_" + crypto.randomUUID();
  const htmlOnly = ['Content-Type: text/html; charset="UTF-8"', "Content-Transfer-Encoding: base64", "", wrap76(base64(o.html ?? ""))];
  const htmlPart = inline.length
    ? [`Content-Type: multipart/related; type="text/html"; boundary="${related}"`, "", `--${related}`, ...htmlOnly, ...inline.flatMap((a) => ["", `--${related}`, ...filePart(a)]), "", `--${related}--`]
    : htmlOnly;
  const textPart = o.calendar || o.html
    ? [`Content-Type: multipart/alternative; boundary="${alternative}"`, "", `--${alternative}`, ...plainPart,
       ...(o.html ? ["", `--${alternative}`, ...htmlPart] : []),
       ...(o.calendar ? ["", `--${alternative}`, `Content-Type: text/calendar; charset="UTF-8"; method=${o.calendar.method}`, "Content-Transfer-Encoding: base64", "", wrap76(base64(o.calendar.text))] : []),
       "", `--${alternative}--`, ""]
    : plainPart;
  const lines = files.length
    ? [...head, `Content-Type: multipart/mixed; boundary="${boundary}"`, "", `--${boundary}`, ...textPart,
       ...files.flatMap((a) => ["", `--${boundary}`, ...filePart(a)]),
       "", `--${boundary}--`, ""]
    : [...head, ...textPart];
  return lines.join("\r\n");
}
