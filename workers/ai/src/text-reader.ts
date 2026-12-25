// Plain text → pieces. Paragraphs end at blank lines; quote marks, the "-- " line and line ends stay outside the
// translated text, so a quoted paragraph is the same text as in the mail it quotes.
import { MAX_PLAIN_CHARS } from "./limits";
import type { Piece } from "./segments";

/** Lines longer than this were not wrapped by a mail program. */
const MAX_WRAP = 100;
const MIN_WRAP = 60;
const LIST_ITEM = /^\s*(?:[-*+•·–—]|\(?\d{1,3}[.)]|[a-z][.)])\s/i;

/** For each of [lines] but the last: true when the break after it was meant, false when a mail program wrapped there. */
export function hardBreaks(lines: string[]): boolean[] {
	const longest = lines.reduce((n, l) => (l.trimEnd().length <= MAX_WRAP ? Math.max(n, l.trimEnd().length) : n), MIN_WRAP);
	return lines.slice(0, -1).map((line, i) => {
		const length = line.trimEnd().length;
		const next = lines[i + 1].trim();
		if (!length || !next || length > MAX_WRAP || LIST_ITEM.test(next)) return true;
		// Wrapped only if the next word did not fit any more.
		return length + 1 + next.split(/\s/, 1)[0].length <= longest;
	});
}

interface Line {
	quote: string;
	depth: number;
	text: string;
	eol: string;
}

const QUOTE = /^(?:[ \t]{0,3}>)+ ?/;
const SIGNATURE = /^-- ?$/;

export function readText(source: string): Piece[] {
	// A very long text is read up to the last line that ends within the limit.
	const limit = source.length > MAX_PLAIN_CHARS ? source.lastIndexOf("\n", MAX_PLAIN_CHARS) + 1 || MAX_PLAIN_CHARS : source.length;
	const split = source.slice(0, limit).split(/(\r\n|\r|\n)/);
	const lines: Line[] = [];
	for (let i = 0; i < split.length; i += 2) {
		const quote = QUOTE.exec(split[i])?.[0] ?? "";
		lines.push({ quote, depth: quote.split(">").length - 1, text: split[i].slice(quote.length), eol: split[i + 1] ?? "" });
	}
	const pieces: Piece[] = [];
	const paragraph = (from: number, to: number) => {
		const block = lines.slice(from, to);
		const hard = hardBreaks(block.map((l) => l.text));
		block.forEach((l, i) => {
			// The quote mark of a line goes with the break before it.
			if (i === 0 && l.quote) pieces.push({ type: "cut", raw: l.quote });
			pieces.push({ type: "text", raw: l.text });
			if (i === block.length - 1) pieces.push({ type: "cut", raw: l.eol });
			else {
				const raw = l.eol + block[i + 1].quote;
				pieces.push(hard[i] ? { type: "break", raw } : { type: "text", raw, as: " " });
			}
		});
	};
	let i = 0;
	while (i < lines.length) {
		const l = lines[i];
		if (!l.text.trim() || SIGNATURE.test(l.text)) {
			pieces.push({ type: "cut", raw: l.quote + l.text + l.eol });
			i++;
			continue;
		}
		let end = i + 1;
		while (end < lines.length && lines[end].depth === l.depth && lines[end].text.trim() && !SIGNATURE.test(lines[end].text)) end++;
		// "On … wrote:" above a quote is its own text: the body before it is what others quote.
		const intro = end < lines.length && lines[end].depth > l.depth ? attribution(lines, i, end) : end;
		if (intro > i) paragraph(i, intro);
		if (intro < end) paragraph(intro, end);
		i = end;
	}
	if (limit < source.length) pieces.push({ type: "cut", raw: source.slice(limit), rest: true });
	return pieces;
}

/** First line of the attribution that ends just before line [end], or [end] when there is none. */
function attribution(lines: Line[], from: number, end: number): number {
	if (!/[:：]\s*$/.test(lines[end - 1].text)) return end;
	let i = end - 1;
	const dated = () => /\d{4}|\d:\d\d/.test(lines.slice(i, end).map((l) => l.text).join(" "));
	while (i > from && end - i < 3 && !dated()) i--;
	return dated() ? i : end - 1;
}
