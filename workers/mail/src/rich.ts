// Formatted mail. A draft is its plain text and the marks on it, never HTML: what goes out is built here, from nothing a
// client could have slipped in. Lists ("• ", "1. ") and quotes ("> ") are plain text already and become real ones. docs/mail/API.md §5

const STYLES = { bold: "b", italic: "i", underline: "u", strike: "s", large: "span" } as const;
type Style = keyof typeof STYLES;
/** From `start` to `end` in the text (UTF-16 units). An image stands for the one character {@link IMAGE} there, and is a file of the draft. */
export type Mark = { start: number; end: number } & ({ type: Style } | { type: "link"; href: string } | { type: "image"; file: string; width: number });
export const IMAGE = "\ufffc";
const MAX_MARKS = 5_000;
const WIDEST = 600; // what mail programs show without scrolling sideways
const HREF = /^(https?:\/\/|mailto:|tel:)[^\s\u0000-\u001f]+$/i;

interface FileOf { id: string; name: string; type: string }

/** The marks of `v` that make sense on this text, in order. */
export function marksOf(v: unknown, text: string, files: FileOf[]): Mark[] {
  const out: Mark[] = [];
  for (const m of Array.isArray(v) ? v.slice(0, MAX_MARKS) : []) {
    const start = m?.start, end = m?.end;
    if (!Number.isInteger(start) || !Number.isInteger(end) || start < 0 || end <= start || end > text.length) continue;
    if (Object.hasOwn(STYLES, m.type)) out.push({ type: m.type, start, end });
    else if (m.type === "link" && typeof m.href === "string" && m.href.length <= 4000 && HREF.test(m.href)) out.push({ type: "link", start, end, href: m.href });
    else if (m.type === "image" && end === start + 1 && text[start] === IMAGE && files.some((f) => f.id === m.file && /^image\//i.test(f.type)))
      out.push({ type: "image", start, end, file: m.file, width: Math.min(Math.max(Math.round(Number(m.width)) || WIDEST, 1), 10_000) });
  }
  return out.sort((a, b) => a.start - b.start || b.end - a.end);
}

const escaped = (s: string) => s.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]!);
/** The Content-ID of an image in the text. */
export const cidOf = (file: string) => `${file}@cocomail`;

/** The mail that is answered or forwarded: who wrote it, the lines that introduce it, and its words. It goes out under the text. */
export interface Quote { kind: "reply" | "forward"; name: string; head: string; text: string }

export function quoteOf(v: any): Quote | null {
  if (!v || (v.kind !== "reply" && v.kind !== "forward") || typeof v.text !== "string") return null;
  const clean = (s: unknown) => (typeof s === "string" ? s.replaceAll(IMAGE, "") : "");
  return { kind: v.kind, name: clean(v.name), head: clean(v.head), text: clean(v.text) };
}

const quoted = (q: Quote) => `\n\n${q.kind === "forward" ? "---------- Forwarded message ----------\n" : ""}${q.head}\n${q.kind === "reply" ? q.text.split("\n").map((l) => (l ? `> ${l}` : ">")).join("\n") : `\n${q.text}`}`;

/** What is sent: the plain text, and the HTML beside it when anything is marked or quoted. `inline`: the files that are in the text. */
export function outgoing(words: string, marks: Mark[], files: FileOf[], quote?: Quote): { text: string; html?: string; inline: Set<string> } {
  const inline = new Set(marks.flatMap((m) => (m.type === "image" ? [m.file] : [])));
  const text = quote ? words + quoted(quote) : words;
  return marks.length || quote ? { text: plain(text, marks, files), html: html(text, marks, files), inline } : { text, inline };
}

const nameOf = (files: FileOf[], id: string) => files.find((f) => f.id === id)?.name ?? "image";

/** For who reads mail as text: a link's address behind its words, an image's name in its place. */
function plain(text: string, marks: Mark[], files: FileOf[]) {
  const extra = marks.flatMap((m): { from: number; to: number; put: string }[] => {
    if (m.type === "image") return [{ from: m.start, to: m.end, put: `[${nameOf(files, m.file)}]` }];
    if (m.type !== "link") return [];
    const words = text.slice(m.start, m.end).trim();
    return !words || words === IMAGE || m.href.replace(/^(https?:\/\/|mailto:|tel:)/i, "").replace(/\/$/, "") === words.replace(/^https?:\/\//i, "").replace(/\/$/, "") ? [] : [{ from: m.end, to: m.end, put: ` (${m.href})` }];
  });
  return extra.sort((a, b) => b.from - a.from).reduce((s, x) => s.slice(0, x.from) + x.put + s.slice(x.to), text);
}

interface Line { from: number; to: number }
const KINDS = [
  { is: /^>+ ?/, one: /^> ?/, open: '<blockquote style="margin:0 0 0 .8ex;border-left:1px solid #ccc;padding-left:1ex">', close: "</blockquote>" },
  { is: /^• /, one: /^• /, open: "<ul>", close: "</ul>" },
  { is: /^\d{1,3}\. /, one: /^\d{1,3}\. /, open: "<ol", close: "</ol>" },
];

function html(text: string, marks: Mark[], files: FileOf[]) {
  const inside = ({ from, to }: Line) => {
    const here = marks.filter((m) => m.start < to && m.end > from);
    const cuts = [...new Set([from, to, ...here.flatMap((m) => [m.start, m.end]).filter((x) => x > from && x < to)])].sort((a, b) => a - b);
    return cuts.slice(0, -1).map((a, i) => {
      const b = cuts[i + 1], on = here.filter((m) => m.start <= a && m.end >= b);
      const image = on.find((m) => m.type === "image");
      const content = image?.type === "image"
        ? `<img src="cid:${cidOf(image.file)}" alt="${escaped(nameOf(files, image.file))}" width="${Math.min(image.width, WIDEST)}" style="max-width:100%;height:auto">`
        : escaped(text.slice(a, b)).replace(/ {2}/g, " &nbsp;");
      const styles = [...new Set(on.map((m) => m.type))].filter((t): t is Style => Object.hasOwn(STYLES, t));
      const styled = styles.reduce((s, t) => `<${STYLES[t]}${t === "large" ? ' style="font-size:1.4em"' : ""}>${s}</${STYLES[t]}>`, content);
      const link = on.find((m) => m.type === "link");
      return link?.type === "link" ? `<a href="${escaped(link.href)}">${styled}</a>` : styled;
    }).join("");
  };
  const kindOf = (l: Line) => KINDS.findIndex((k) => k.is.test(text.slice(l.from, l.to)));
  const blocks = (lines: Line[]): string => {
    let out = "";
    for (let i = 0; i < lines.length; ) {
      const k = kindOf(lines[i]);
      if (k < 0) {
        out += `<div dir="auto">${inside(lines[i++]) || "<br>"}</div>`;
        continue;
      }
      const group: Line[] = [], first = lines[i];
      for (; i < lines.length && kindOf(lines[i]) === k; i++) group.push({ from: lines[i].from + KINDS[k].one.exec(text.slice(lines[i].from, lines[i].to))![0].length, to: lines[i].to });
      const { open, close } = KINDS[k];
      out += k === 0 ? open + blocks(group) + close
        : (k === 2 ? `${open} start="${parseInt(text.slice(first.from, first.to), 10)}">` : open) + group.map((l) => `<li dir="auto">${inside(l)}</li>`).join("") + close;
    }
    return out;
  };
  const lines: Line[] = [];
  for (let from = 0; from <= text.length; ) {
    const end = text.indexOf("\n", from), to = end < 0 ? text.length : end;
    lines.push({ from, to });
    from = to + 1;
  }
  return `<!DOCTYPE html><html><body>${blocks(lines)}</body></html>`;
}
