// Draws a CV: A4, one column, real text in reading order. Everything is first broken into rows (one line of text each,
// with what is drawn on it); then the rows are laid on pages, and rows that belong together stay together.
import PDFDocument from "pdfkit";
import regular from "../../fonts/NotoSans-Regular.ttf";
import semiBold from "../../fonts/NotoSans-SemiBold.ttf";
import type { CvContent, CvEntry, Linked, Part } from "./content";

/** Part of the name of every file: raise it when the drawing changes, so that CVs that aren't sent yet are drawn anew with the next change of the profile. */
export const LAYOUT = 3;

const PAGE = { width: 595.28, height: 841.89, left: 58, right: 58, top: 50, bottom: 52 };
const WIDTH = PAGE.width - PAGE.left - PAGE.right;
const FLOOR = PAGE.height - PAGE.bottom;

type Font = "regular" | "semiBold";
interface Style {
	font: Font;
	size: number;
	color: string;
	/** Height of a line. */
	leading: number;
}
const INK = "#1b1f24";
const GREY = "#5b6470";
const ACCENT = "#1f4e5f";
const RULE = "#c9d3d8";
const NAME: Style = { font: "semiBold", size: 23, color: INK, leading: 30 };
const HEADLINE: Style = { font: "semiBold", size: 12, color: ACCENT, leading: 18 };
const CONTACT: Style = { font: "regular", size: 9, color: GREY, leading: 14 };
const HEADING: Style = { font: "semiBold", size: 11.5, color: ACCENT, leading: 16 };
const TITLE: Style = { font: "semiBold", size: 10, color: INK, leading: 14.5 };
const ABOUT: Style = { font: "regular", size: 9.25, color: GREY, leading: 13.5 };
const TEXT: Style = { font: "regular", size: 9.75, color: INK, leading: 14.25 };
const FOOTER: Style = { font: "regular", size: 8, color: GREY, leading: 11 };

/** Of the fonts: from the top of a line to its baseline, for size 1. */
const ASCENT = 1.069;
const DOT_INDENT = 12;
/** The names of the skills stand in a column of their own, no wider than this. */
const SKILL_COLUMN = 150;
const SEPARATOR = "  ·  ";

interface Piece extends Linked {
	x: number;
	style: Style;
}
interface Row {
	height: number;
	/** Space above, dropped at the top of a page. */
	gap: number;
	/** No page ends between this row and the next. */
	keep: boolean;
	pieces: Piece[];
	/** A thin line below, the width of the page. */
	rule?: true;
}

type Doc = PDFKit.PDFDocument;
// No font features but these: a ligature would come out of the file as another letter.
const OPTIONS = { lineBreak: false, features: ["ccmp", "locl", "kern", "mark", "mkmk"] as PDFKit.Mixins.OpenTypeFeatures[] };

/** Measures texts, each once. */
type Ruler = (text: string, style: Style) => number;

function ruler(doc: Doc): Ruler {
	const known = new Map<string, number>();
	return (text, { font, size }) => {
		const key = `${font} ${size} ${text}`;
		const width = known.get(key) ?? doc.font(font).fontSize(size).widthOfString(text, OPTIONS);
		known.set(key, width);
		return width;
	};
}

/** The text in lines no wider than `width`. A word that is wider itself (an address) is broken where it has to be. */
function wrap(widthOf: Ruler, text: string, style: Style, width: number): string[] {
	const lines: string[] = [];
	const space = widthOf(" ", style);
	let [line, used] = ["", 0];
	const add = (piece: string, before: number) => {
		const more = widthOf(piece, style);
		if (line && used + before + more > width) {
			lines.push(line);
			[line, used] = [piece, more];
		} else {
			[line, used] = [line + (before ? " " : "") + piece, used + before + more];
		}
	};
	for (const word of text.split(" ")) {
		if (widthOf(word, style) <= width) add(word, line ? space : 0);
		else for (const [i, { segment }] of [...new Intl.Segmenter().segment(word)].entries()) add(segment, line && !i ? space : 0);
	}
	return line ? [...lines, line] : lines;
}

/** A text as rows. No page ends after its first line or before its last. */
function paragraph(widthOf: Ruler, text: string, style: Style, { indent = 0, gap = 0, narrower = 0 } = {}): Row[] {
	const lines = wrap(widthOf, text, style, WIDTH - indent - narrower);
	return lines.map((l, i) => ({
		height: style.leading,
		gap: i ? 0 : gap,
		keep: i < lines.length - 1 && (i === 0 || i === lines.length - 2),
		pieces: [{ text: l, x: indent, style }],
	}));
}

/** Short texts next to each other with dots between, going on in the next line where the line is full. */
function inline(widthOf: Ruler, items: readonly Linked[], style: Style, gap: number): Row[] {
	const rows: Row[] = [];
	const dot = widthOf(SEPARATOR, style);
	let x = 0;
	const add = (piece: Omit<Piece, "style">) => rows.at(-1)!.pieces.push({ ...piece, style });
	for (const item of items) {
		const parts = wrap(widthOf, item.text, style, WIDTH);
		for (const [i, text] of parts.entries()) {
			const width = widthOf(text, style);
			if (!rows.length || i || x + dot + width > WIDTH) {
				rows.push({ height: style.leading, gap: rows.length ? 0 : gap, keep: true, pieces: [] });
				x = 0;
			} else {
				add({ text: SEPARATOR, x });
				x += dot;
			}
			add({ text, x, url: item.url });
			x += width;
		}
	}
	return rows;
}

function entryRows(widthOf: Ruler, entry: CvEntry, first: boolean): Row[] {
	const dates = entry.dates ? widthOf(entry.dates, ABOUT) : 0;
	const head = [...paragraph(widthOf, entry.title, TITLE, { gap: first ? 0 : 9, narrower: dates && dates + 16 }), ...inline(widthOf, entry.about, ABOUT, 0)];
	if (dates) head[0].pieces.push({ text: entry.dates, x: WIDTH - dates, style: ABOUT });
	const text = entry.text.flatMap((p) => paragraph(widthOf, p, TEXT, { gap: 3 }));
	const bullets = entry.bullets.flatMap((text, i) => {
		const rows = paragraph(widthOf, text, TEXT, { indent: DOT_INDENT, gap: i ? 2.5 : 3 });
		rows[0].pieces.unshift({ text: "•", x: 1.5, style: TEXT });
		return rows;
	});
	// An entry never starts at the foot of a page without what it is about.
	for (const [i, row] of head.entries()) row.keep = i < head.length - 1 || text.length + bullets.length > 0;
	return [...head, ...text, ...bullets];
}

/** The name of each group with its skills beside it. */
function skillRows(widthOf: Ruler, skills: NonNullable<Part["skills"]>): Row[] {
	const names = skills.map((s) => wrap(widthOf, s.name, TITLE, SKILL_COLUMN));
	const indent = Math.max(...names.flat().map((n) => widthOf(n, TITLE))) + 14;
	return skills.flatMap((s, i) => {
		const items = wrap(widthOf, s.items, TEXT, WIDTH - indent);
		const height = Math.max(names[i].length, items.length);
		return Array.from({ length: height }, (_, l) => ({
			height: TEXT.leading,
			gap: l ? 0 : 3,
			keep: l < height - 1,
			pieces: [...(names[i][l] ? [{ text: names[i][l], x: 0, style: TITLE }] : []), ...(items[l] ? [{ text: items[l], x: indent, style: TEXT }] : [])],
		}));
	});
}

function rowsOf(widthOf: Ruler, cv: CvContent): Row[] {
	const section = ({ title, paragraphs = [], entries = [], skills, items = [] }: Part): Row[] => {
		const rows = [
			...paragraphs.flatMap((p, i) => paragraph(widthOf, p, TEXT, { gap: i ? 4 : 11 })),
			...entries.flatMap((e, i) => entryRows(widthOf, e, !i)),
			...(skills?.length ? skillRows(widthOf, skills) : []),
			...inline(widthOf, items.map((text) => ({ text })), TEXT, 0),
		];
		if (!title || !rows.length) return rows;
		rows[0].gap = 7;
		return [{ height: HEADING.leading, gap: 17, keep: true, rule: true, pieces: [{ text: title, x: 0, style: HEADING }] }, ...rows];
	};
	return [
		...paragraph(widthOf, cv.name, NAME),
		...(cv.headline ? paragraph(widthOf, cv.headline, HEADLINE) : []),
		...inline(widthOf, cv.contact, CONTACT, 2),
		...cv.parts.flatMap(section),
	];
}

/** Where each row goes. `squeeze` makes lines and even more so the space between them smaller (1 = as designed). */
function paginate(rows: readonly Row[], squeeze: number): { row: Row; y: number }[][] {
	const height = (r: Row) => r.height * squeeze;
	const gap = (r: Row) => r.gap * (2 * squeeze - 1);
	const pages: { row: Row; y: number }[][] = [[]];
	let y = PAGE.top;
	const turn = () => {
		if (pages.at(-1)!.length) pages.push([]);
		y = PAGE.top;
	};
	for (let i = 0; i < rows.length; ) {
		let end = i;
		while (rows[end].keep && end < rows.length - 1) end++;
		const together = rows.slice(i, end + 1);
		if (y + together.reduce((sum, r) => sum + gap(r) + height(r), 0) > FLOOR) turn();
		for (const row of together) {
			// Only when more belongs together than a page can hold.
			if (y + gap(row) + height(row) > FLOOR) turn();
			if (pages.at(-1)!.length) y += gap(row);
			pages.at(-1)!.push({ row, y });
			y += height(row);
		}
		i = end + 1;
	}
	return pages;
}

/** On as few pages as a little less space makes possible: a last page with two lines on it is no way to end a CV. */
function layOut(rows: readonly Row[]): { row: Row; y: number }[][] {
	const designed = paginate(rows, 1);
	return [0.97, 0.94, 0.91, 0.88].map((squeeze) => paginate(rows, squeeze)).find((pages) => pages.length < designed.length) ?? designed;
}

function draw(doc: Doc, widthOf: Ruler, row: Row, y: number): void {
	const tallest = Math.max(...row.pieces.map((p) => p.style.size));
	for (const { text, x, url, style } of row.pieces) {
		// All on one baseline, whatever their sizes.
		const top = y + (tallest - style.size) * ASCENT;
		if (url) doc.link(PAGE.left + x, y, widthOf(text, style), row.height, url);
		doc.font(style.font).fontSize(style.size).fillColor(style.color).text(text, PAGE.left + x, top, OPTIONS);
	}
	if (row.rule) doc.moveTo(PAGE.left, y + row.height + 1).lineTo(PAGE.left + WIDTH, y + row.height + 1).lineWidth(0.6).strokeColor(RULE).stroke();
}

/** The characters of the CV that the fonts don't have, each with the text it is in. */
function missing(doc: Doc, rows: readonly Row[]): Map<string, string> {
	const found = new Map<string, string>();
	for (const { text, style } of rows.flatMap((r) => r.pieces)) {
		// pdfkit's own handle on the fontkit font; its types don't know it.
		const { font } = (doc.font(style.font) as unknown as { _font: { font: { hasGlyphForCodePoint(code: number): boolean } } })._font;
		for (const character of text) if (!font.hasGlyphForCodePoint(character.codePointAt(0)!) && !found.has(character)) found.set(character, text);
	}
	return found;
}

/** The CV as a PDF file, or in plain words why there can't be one. The same content always gives the same bytes. */
export async function renderCv(cv: CvContent): Promise<{ file: Uint8Array<ArrayBuffer> } | { problem: string }> {
	const title = `${cv.name} – CV`;
	const doc = new PDFDocument({
		size: [PAGE.width, PAGE.height],
		margin: 0,
		lang: "en",
		displayTitle: true,
		// None of the built-in ones: all text is in the two embedded fonts.
		font: "",
		info: { Title: title, Author: cv.name, CreationDate: new Date(cv.at) },
	});
	doc.registerFont("regular", regular);
	doc.registerFont("semiBold", semiBold);
	const chunks: Uint8Array[] = [];
	const done = new Promise<void>((resolve, reject) => {
		doc.on("data", (chunk: Uint8Array) => chunks.push(chunk));
		doc.on("end", resolve);
		doc.on("error", reject);
	});

	const widthOf = ruler(doc);
	if (!cv.name) return { problem: "The basics have no name" };
	if (!cv.parts.some((p) => p.entries?.length)) return { problem: "There is nothing on it that may be on a CV" };
	const rows = rowsOf(widthOf, cv);
	const strange = missing(doc, rows);
	if (strange.size) {
		const names = [...strange].map(([c, text]) => `“${c}” (U+${c.codePointAt(0)!.toString(16).toUpperCase().padStart(4, "0")}, in “${text}”)`);
		return { problem: `The font of the CV has no character for ${names.slice(0, 5).join(", ")}${names.length > 5 ? ` and ${names.length - 5} more` : ""}. Write it another way` };
	}

	const pages = layOut(rows);
	for (const [i, page] of pages.entries()) {
		if (i) doc.addPage();
		for (const { row, y } of page) draw(doc, widthOf, row, y);
		if (pages.length === 1) continue;
		const text = `${cv.name}, page ${i + 1} of ${pages.length}`;
		draw(doc, widthOf, { height: FOOTER.leading, gap: 0, keep: false, pieces: [{ text, x: WIDTH - widthOf(text, FOOTER), style: FOOTER }] }, PAGE.height - 36);
	}
	doc.end();
	await done;
	return { file: new Uint8Array(await new Blob(chunks).arrayBuffer()) };
}
