// What is translated: a document is cut into parts that stay as they are and segments (the text of one block). A segment
// knows the canonical text the model and the cache see (one line, formatting as markers, see markers.ts) and how to turn
// an answer back into the document's own markup.
import { decode, escapeHtml } from "./entities";
import { MARKER, sameMarkers, tokens } from "./markers";

/** What the HTML and the plain text reader produce, in document order; the raws joined are the source. */
export interface Piece {
	type:
		| "text" // to be read and translated
		| "atom" // one thing in the sentence that is not translated (image, code)
		| "break" // a line break
		| "ghost" // has no effect on what is seen wherever it stands (comment)
		| "hidden" // hidden by an element around it: must not leave that element
		| "open" // inline element
		| "close"
		| "cut"; // block boundary
	raw: string;
	/** What a text reads as, when that is not its raw (a line wrap with the quote mark after it is a space). */
	as?: string;
	/** Tag name of open / close. */
	name?: string;
	/** An atom that is part of the wording (code, a name): never moved out of the sentence. */
	word?: boolean;
	/** An inline element that shows something even when empty. */
	styled?: boolean;
	/** The cut that holds everything after the point where reading stopped. */
	rest?: boolean;
}

export type Part = string | Segment;

type Node = { type: "text"; raw: string } | { type: "atom"; raw: string; word: boolean } | { type: "pair"; open: string; close: string; kids: Node[] };

/** A longer block is cut at sentence ends, so that one answer never has to hold it all. */
const MAX_SEGMENT = 3_000;
/** Inline elements in each other; what is deeper separates. */
const MAX_NESTING = 60;
/** What one marker counts towards that: many markers are easy to get wrong. */
const MARKER_WEIGHT = 30;

const LETTERS = /\p{L}/gu;
const WIDE = /[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]/;
const RTL = /[\u0590-\u08ff\ufb1d-\ufdff\ufe70-\ufefc]/;
/** Spaces and characters nobody sees (preheader filler). */
const VISIBLE = /[^\s\u00ad\u034f\u200b-\u200f\u2060\ufeff]/;
/** Direction overrides and isolates would leak out of the translated text; other control characters have no place in it. */
const UNSAFE_CHARS = /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f\u202a-\u202e\u2066-\u2069]/g;

/** Addresses, and text that looks like one of our markers. */
const FIXED = new RegExp(
	[
		"(?<![\\p{L}\\p{N}])(?:https?://|www\\.)[^\\s<>\"«»“”\\u3000-\\u9fff\\uff00-\\uffef]+",
		"(?:mailto:)?[\\p{L}\\p{N}._%+-]{1,64}@[\\p{L}\\p{N}-]+(?:\\.[\\p{L}\\p{N}-]+)+",
		MARKER.source,
	].join("|"),
	"giu",
);

const count = (s: string, re: RegExp) => s.match(re)?.length ?? 0;
export const letterCount = (s: string): number => count(s.replace(MARKER, ""), LETTERS);
/** One letter is a bullet or an initial; one Chinese character can be a word. */
const isWording = (s: string) => {
	const letters = count(s, LETTERS);
	return letters > 1 || (letters === 1 && WIDE.test(s));
};

export function direction(s: string): "ltr" | "rtl" {
	const letters = s.replace(MARKER, "").match(LETTERS) ?? [];
	return letters.filter((c) => RTL.test(c)).length * 2 > letters.length ? "rtl" : "ltr";
}

export interface Format {
	html: boolean;
}

export class Segment {
	/** Canonical text: NFC, one line, markers numbered from 1. */
	readonly text: string;
	private readonly raws = new Map<number, { open: string; close: string }>();

	constructor(
		private readonly format: Format,
		/** Exactly what the document has here. */
		readonly raw: string,
		private readonly lead: string,
		nodes: Node[],
		private readonly trail: string,
	) {
		const write = (list: Node[]): string =>
			list
				.map((n) => {
					if (n.type === "text") return this.decode(n.raw);
					const id = this.raws.size + 1;
					this.raws.set(id, n.type === "atom" ? { open: n.raw, close: "" } : n);
					return n.type === "atom" ? `<${id}/>` : `<${id}>${write(n.kids)}</${id}>`;
				})
				.join("");
		this.text = write(nodes).normalize("NFC").replace(/\s+/g, " ").trim();
	}

	private decode(raw: string) {
		return this.format.html ? decode(raw).text : raw;
	}

	/** The document's markup around [answer], which comes from outside: only its words are used, and they are escaped. */
	render(answer: string): string {
		const clean = answer.replace(UNSAFE_CHARS, "").replace(/\s+/g, " ").trim();
		if (clean === this.text || !sameMarkers(this.text, clean)) return this.raw;
		const body = tokens(clean)
			.map((t) => {
				if (t.type === "text") return this.format.html ? escapeHtml(t.text) : t.text;
				const raw = this.raws.get(t.id)!;
				return t.type === "close" ? raw.close : raw.open;
			})
			.join("");
		const dir = direction(clean);
		return this.lead + (this.format.html && dir !== direction(this.text) ? `<span dir="${dir}">${body}</span>` : body) + this.trail;
	}
}

/** Pieces → the parts of the document. */
export function segments(pieces: Piece[], format: Format): Part[] {
	const parts: Part[] = [];
	let run: Piece[] = [];
	const flush = () => {
		if (run.length) append(parts, runParts(run, format));
		run = [];
	};
	// Two line breaks with nothing between them end a paragraph.
	const cut = new Set<number>();
	let lastBreak = -1;
	pieces.forEach((p, i) => {
		if (p.type === "break") {
			if (lastBreak >= 0) cut.add(lastBreak).add(i);
			lastBreak = i;
		} else if (p.type === "atom" || p.type === "cut" || (p.type === "text" && !isBlank(p.as ?? p.raw, format))) lastBreak = -1;
	});
	pieces.forEach((p, i) => {
		if (p.type === "cut" || cut.has(i)) {
			flush();
			parts.push(p.raw);
		} else run.push(p);
	});
	flush();
	return parts;
}

/** Not parts.push(...more): a mail can have more parts than a call takes arguments. */
const append = (parts: Part[], more: Part[]) => {
	for (const p of more) parts.push(p);
};

const isBlank = (raw: string, format: Format) => !VISIBLE.test(format.html ? decode(raw).text : raw);

function runParts(run: Piece[], format: Format): Part[] {
	if (!run.some((p) => p.type === "text")) return [run.map((p) => p.raw).join("")];
	const parts: Part[] = [];
	let from = 0;
	const add = (to: number) => {
		if (to > from) append(parts, sentence(run.slice(from, to), format));
	};
	// An element that starts here and ends in another block (or the reverse) cannot be a marker: it separates.
	for (const i of unpaired(run)) {
		add(i);
		parts.push(run[i].raw);
		from = i + 1;
	}
	add(run.length);
	return parts;
}

/** Indexes of the open and close pieces without a partner, and of pairs that have one of those inside. */
function unpaired(run: Piece[]): number[] {
	const partner = new Map<number, number>();
	const stack: number[] = [];
	run.forEach((p, i) => {
		if (p.type === "open") {
			if (stack.length < MAX_NESTING) stack.push(i);
		} else if (p.type === "close") {
			const at = stack.findLastIndex((s) => run[s].name === p.name);
			if (at < 0) return;
			partner.set(stack[at], i);
			partner.set(i, stack[at]);
			stack.length = at;
		}
	});
	const single = run.flatMap((p, i) => ((p.type === "open" || p.type === "close") && !partner.has(i) ? [i] : []));
	if (!single.length) return single;
	const before = new Int32Array(run.length + 1);
	for (const i of single) before[i + 1] = 1;
	for (let i = 0; i < run.length; i++) before[i + 1] += before[i];
	const out = new Set(single);
	for (const [a, b] of partner) if (a < b && before[b] > before[a]) out.add(a).add(b);
	return [...out].sort((a, b) => a - b);
}

/** One run with only whole elements in it → a segment, several when it is very long, or its raw text. */
function sentence(run: Piece[], format: Format): Part[] {
	const raw = run.map((p) => p.raw).join("");
	const ghosts: string[] = [];
	const nodes = simplify(tree(run, format), ghosts, format);
	const lead: string[] = [];
	const trail: string[] = [];
	const core = trim(nodes, lead, trail, format);
	if (!hasWording(core, format)) return [raw];
	const hidden = ghosts.join("");
	if (weight(core) <= MAX_SEGMENT) return [new Segment(format, raw, lead.join("") + hidden, core, trail.join(""))];
	return [lead.join("") + hidden, ...divide(core, format), trail.join("")];
}

type RawNode = Exclude<Node, { type: "pair" }> | { type: "ghost"; raw: string } | { type: "hidden"; raw: string } | { type: "pair"; open: string; close: string; kids: RawNode[]; styled: boolean; veiled: boolean };

function tree(run: Piece[], format: Format): RawNode[] {
	const root: RawNode[] = [];
	const stack: { piece: Piece; kids: RawNode[] }[] = [];
	for (const p of run) {
		const into = stack.at(-1)?.kids ?? root;
		if (p.type === "open") stack.push({ piece: p, kids: [] });
		else if (p.type === "close") {
			const top = stack.pop()!;
			// Holds hidden things and nothing that can be seen.
			const veiled = top.kids.some(isVeiled) && top.kids.every((k) => k.type === "ghost" || isVeiled(k));
			(stack.at(-1)?.kids ?? root).push({ type: "pair", open: top.piece.raw, close: p.raw, kids: top.kids, styled: !!top.piece.styled, veiled });
		} else if (p.type === "atom" || p.type === "break") into.push({ type: "atom", raw: p.raw, word: !!p.word });
		else if (p.type === "ghost" || p.type === "hidden") into.push({ type: p.type, raw: p.raw });
		else into.push({ type: "text", raw: p.as ?? (format.html ? closed(p.raw) : p.raw) });
	}
	return root;
}

const sourceOf = (n: RawNode): string => (n.type === "pair" ? n.open + n.kids.map(sourceOf).join("") + n.close : n.raw);
const isVeiled = (n: RawNode): boolean => n.type === "hidden" || (n.type === "pair" && n.veiled);

/** Elements that end an open one of their own kind when they start. */
const ENDS_ITS_KIND = /<(?:a|button|nobr)(?=[\s/>])/i;

/**
 * A reference that a tag or comment cuts off ("&#8<!-- -->39;") ends there. Written out, so that the text after it does
 * not complete it once the comment has moved away.
 */
function closed(raw: string): string {
	const cut = /&#?\w*$/.exec(raw);
	return cut ? raw.slice(0, cut.index) + escapeHtml(decode(cut[0]).text) : raw;
}

/** As few markers as possible, so that the same sentence looks the same whoever wrapped or quoted it. */
function simplify(input: RawNode[], ghosts: string[], format: Format): Node[] {
	const flat: Node[] = [];
	const push = (n: Node) => {
		const last = flat.at(-1);
		if (n.type === "text" && last?.type === "text") flat[flat.length - 1] = { type: "text", raw: last.raw + n.raw };
		else flat.push(n);
	};
	for (const n of input) {
		// An empty "<a></a>" (a named anchor) or a hidden link cannot move: a browser closes the link it lands in.
		if (n.type === "ghost") ghosts.push(n.raw);
		else if (n.type === "hidden") push({ type: "atom", raw: n.raw, word: false });
		else if (n.type !== "pair") push(n);
		else if (n.veiled) {
			const raw = sourceOf(n);
			if (ENDS_ITS_KIND.test(raw)) push({ type: "atom", raw, word: false });
			else ghosts.push(raw);
		} else {
			const inner: string[] = [];
			const kids = simplify(n.kids, inner, format);
			const only = kids.length === 1 ? kids[0] : undefined;
			const blank = kids.every((k) => k.type === "text" && isBlank(k.raw, format));
			// Nothing to read in it: it stays in one piece, with what is inside where it was.
			const silent = kids.every((k) => k.type === "atom" || (k.type === "text" && isBlank(k.raw, format)));
			if (blank && (kids.length || !n.styled) && !ENDS_ITS_KIND.test(sourceOf(n))) {
				// Empty wrappers ("<u></u>", "<span>&nbsp;</span>") are only the space inside them.
				ghosts.push(n.open + inner.join("") + n.close);
				kids.forEach(push);
			} else if (silent) {
				push({ type: "atom", raw: sourceOf(n), word: kids.some((k) => k.type === "atom" && k.word) });
			} else {
				ghosts.push(...inner);
				if (only?.type === "pair") push({ type: "pair", open: n.open + only.open, close: only.close + n.close, kids: only.kids });
				else push({ type: "pair", open: n.open, close: n.close, kids });
			}
		}
	}
	return mergeAtoms(bracketed(flat.flatMap((n) => (n.type === "text" ? fixed(n.raw, format) : [n])), format), format);
}

/** Cuts URLs, e-mail addresses, marker lookalikes and unknown references out of a text. */
function fixed(raw: string, format: Format): Node[] {
	const { text, at, opaque } = format.html ? decode(raw) : { text: raw, at: (i: number) => i, opaque: [] };
	const spans: [number, number][] = [...opaque];
	for (const m of text.matchAll(FIXED)) {
		let end = m.index + m[0].length;
		if (/^(?:http|www)/i.test(m[0])) {
			// Punctuation after an address belongs to the sentence; a bracket only when it was opened before.
			// Counted once: an address can be as long as the mail.
			let open = count(m[0], /\(/g);
			let close = count(m[0], /\)/g);
			for (; end > m.index; end--) {
				const last = text[end - 1];
				if (last === ")" && open < close) close--;
				else if (!".,;:!?'\]}…،؛؟։".includes(last)) break;
			}
		}
		spans.push([m.index, end]);
	}
	if (!spans.length) return [{ type: "text", raw }];
	const out: Node[] = [];
	let last = 0;
	for (const [start, end] of spans.sort((a, b) => a[0] - b[0])) {
		if (start < last) continue;
		if (start > last) out.push({ type: "text", raw: raw.slice(at(last), at(start)) });
		out.push({ type: "atom", raw: raw.slice(at(start), at(end)), word: true });
		last = end;
	}
	if (last < text.length) out.push({ type: "text", raw: raw.slice(at(last)) });
	return out;
}

/** "<bob@example.org>" is one address, also when only its inside is a link. */
function bracketed(nodes: Node[], format: Format): Node[] {
	const before = format.html ? /(?:&lt;?|<)$/i : /<$/;
	const after = format.html ? /^(?:&gt;?|>)/i : /^>/;
	for (let i = 1; i + 1 < nodes.length; i++) {
		const [a, atom, b] = [nodes[i - 1], nodes[i], nodes[i + 1]];
		if (a.type !== "text" || atom.type !== "atom" || !atom.word || b.type !== "text") continue;
		const open = before.exec(a.raw)?.[0];
		const close = after.exec(b.raw)?.[0];
		if (!open || !close) continue;
		a.raw = a.raw.slice(0, -open.length);
		b.raw = b.raw.slice(close.length);
		atom.raw = open + atom.raw + close;
	}
	return nodes.filter((n) => n.type !== "text" || n.raw);
}

/** Things next to each other that say nothing (an image and its line break) are one marker. */
function mergeAtoms(nodes: Node[], format: Format): Node[] {
	const out: Node[] = [];
	for (const n of nodes) {
		const last = out.at(-1);
		const gap = last?.type === "text" && isBlank(last.raw, format) ? last.raw : "";
		const prev = gap ? out.at(-2) : last;
		if (n.type === "atom" && !n.word && prev?.type === "atom" && !prev.word) {
			if (gap) out.pop();
			out[out.length - 1] = { type: "atom", raw: prev.raw + gap + n.raw, word: false };
		} else out.push(n);
	}
	return out;
}

/** Takes everything that is not wording off both ends, including a wrapper around the whole. */
function trim(nodes: Node[], lead: string[], trail: string[], format: Format): Node[] {
	let list = [...nodes];
	for (;;) {
		const first = list[0];
		const last = list.at(-1);
		if (!first || !last) return list;
		if (first.type === "text") {
			const [blank, rest] = splitBlank(first.raw, true, format);
			if (blank) {
				lead.push(blank);
				list = rest ? [{ type: "text", raw: rest }, ...list.slice(1)] : list.slice(1);
				continue;
			}
		} else if (first.type === "atom" && !first.word) {
			lead.push(first.raw);
			list = list.slice(1);
			continue;
		}
		if (last.type === "text") {
			const [blank, rest] = splitBlank(last.raw, false, format);
			if (blank) {
				trail.unshift(blank);
				list = rest ? [...list.slice(0, -1), { type: "text", raw: rest }] : list.slice(0, -1);
				continue;
			}
		} else if (last.type === "atom" && !last.word) {
			trail.unshift(last.raw);
			list = list.slice(0, -1);
			continue;
		}
		if (list.length === 1 && first.type === "pair") {
			lead.push(first.open);
			trail.unshift(first.close);
			list = first.kids;
			continue;
		}
		return list;
	}
}

/** [the blank start or end of the text, the rest], both as in the source. */
function splitBlank(raw: string, start: boolean, format: Format): [string, string] {
	const { text, at } = format.html ? decode(raw) : { text: raw, at: (i: number) => i };
	let i = start ? 0 : text.length;
	if (start) while (i < text.length && !VISIBLE.test(text[i])) i++;
	else while (i > 0 && !VISIBLE.test(text[i - 1])) i--;
	if (i === (start ? 0 : text.length)) return ["", raw];
	if (i === (start ? text.length : 0)) return [raw, ""];
	return start ? [raw.slice(0, at(i)), raw.slice(at(i))] : [raw.slice(at(i)), raw.slice(0, at(i))];
}

const rawOf = (nodes: Node[]): string => nodes.map((n) => (n.type === "pair" ? n.open + rawOf(n.kids) + n.close : n.raw)).join("");
const weight = (nodes: Node[]): number => nodes.reduce((n, x) => n + (x.type === "text" ? x.raw.length : MARKER_WEIGHT + (x.type === "pair" ? weight(x.kids) : 0)), 0);
const hasWording = (nodes: Node[], format: Format): boolean =>
	nodes.some((n) => (n.type === "text" ? isWording(format.html ? decode(n.raw).text : n.raw) : n.type === "pair" && hasWording(n.kids, format)));

const SENTENCE_END = /(?<=[.!?…։؟۔]["'»”)]?)(?=\s)|(?<=[。！？])/u;

/** Cuts a very long block into segments, at sentence ends where it can. */
function divide(nodes: Node[], format: Format): Part[] {
	const parts: Part[] = [];
	let list: Node[] = [];
	let size = 0;
	/** How many of [list] end with a whole sentence. */
	let good = 0;
	const emit = (n: number) => {
		const lead: string[] = [];
		const trail: string[] = [];
		const chunk = list.splice(0, n);
		const core = trim(simplifyText(chunk), lead, trail, format);
		if (hasWording(core, format)) parts.push(new Segment(format, rawOf(chunk), lead.join(""), core, trail.join("")));
		else if (chunk.length) parts.push(rawOf(chunk));
		size = weight(list);
		good = 0;
	};
	const add = (n: Node, end: boolean) => {
		const w = weight([n]);
		if (size + w > MAX_SEGMENT && list.length) emit(good || list.length);
		list.push(n);
		size += w;
		if (end) good = list.length;
	};
	for (const n of nodes) {
		if (n.type === "text") for (const s of n.raw.split(SENTENCE_END)) for (const p of slices(s)) add({ type: "text", raw: p }, p !== s || SENTENCE_END.test(`${s} `));
		else if (weight([n]) <= MAX_SEGMENT) add(n, n.type === "atom" && !n.word);
		else if (n.type === "pair") {
			emit(list.length);
			parts.push(n.open);
			append(parts, divide(n.kids, format));
			parts.push(n.close);
		}
	}
	emit(list.length);
	return parts;
}

const simplifyText = (nodes: Node[]): Node[] =>
	nodes.reduce<Node[]>((out, n) => {
		const last = out.at(-1);
		if (n.type === "text" && last?.type === "text") out[out.length - 1] = { type: "text", raw: last.raw + n.raw };
		else out.push(n);
		return out;
	}, []);

/** A "sentence" without an end: cut at a space, or anywhere that is not inside a character. */
function slices(raw: string): string[] {
	const out: string[] = [];
	while (raw.length > MAX_SEGMENT) {
		let i = raw.lastIndexOf(" ", MAX_SEGMENT);
		if (i < MAX_SEGMENT / 2) {
			i = MAX_SEGMENT;
			const amp = raw.lastIndexOf("&", i);
			if (amp > i - 32 && !raw.slice(amp, i).includes(";")) i = amp;
			if (/[\udc00-\udfff]/.test(raw[i])) i--;
		}
		out.push(raw.slice(0, i));
		raw = raw.slice(i);
	}
	out.push(raw);
	return out;
}
