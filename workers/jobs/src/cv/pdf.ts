// Draws a CV: A4, one column, real text in reading order. Nothing stands in a column of its own (dates at the right, names of
// skills at the left): the programs companies read CVs with take such columns apart and lose what belongs together.
// Everything is first broken into rows (one line of text each,
// with what is drawn on it); then the rows are laid on the page. It is one page, always: what doesn't fit is left out.
import PDFDocument from "pdfkit";
import regular from "../../fonts/NotoSans-Regular.ttf";
import semiBold from "../../fonts/NotoSans-SemiBold.ttf";
import type { CvContent, CvEntry, Linked, Part } from "./content";

/** Part of the name of every file: raise it when the drawing changes, so that CVs that aren't sent yet are drawn anew with the next change of the profile. */
export const LAYOUT = 5;

const PAGE = { width: 595.28, height: 841.89, left: 58, right: 58, top: 44, bottom: 40 };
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

/** Of the fonts: from the top of a line to its baseline, for size 1. */
const ASCENT = 1.069;
const DOT_INDENT = 12;
const SEPARATOR = "  ·  ";
/** The photo, beside the name in the corner, and the space around it. */
const PHOTO = { width: 72, height: 92, beside: 18, below: 2 };

interface Piece extends Linked {
	x: number;
	style: Style;
}
interface Row {
	height: number;
	/** Space above. */
	gap: number;
	pieces: Piece[];
	/** A thin line below, the width of the page. */
	rule?: true;
	/** It begins no higher than this far below the top of the page: under the photo. */
	under?: number;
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

/** A text as rows. */
function paragraph(widthOf: Ruler, text: string, style: Style, { indent = 0, gap = 0, narrower = 0 } = {}): Row[] {
	const lines = wrap(widthOf, text, style, WIDTH - indent - narrower);
	return lines.map((l, i) => ({
		height: style.leading,
		gap: i ? 0 : gap,
		pieces: [{ text: l, x: indent, style }],
	}));
}

/** Short texts next to each other with dots between, going on in the next line where the line is full. */
function inline(widthOf: Ruler, items: readonly Linked[], style: Style, gap: number, narrower = 0): Row[] {
	const rows: Row[] = [];
	const dot = widthOf(SEPARATOR, style);
	let x = 0;
	const add = (piece: Omit<Piece, "style">) => rows.at(-1)!.pieces.push({ ...piece, style });
	for (const item of items) {
		const parts = wrap(widthOf, item.text, style, WIDTH - narrower);
		for (const [i, text] of parts.entries()) {
			const width = widthOf(text, style);
			if (!rows.length || i || x + dot + width > WIDTH - narrower) {
				rows.push({ height: style.leading, gap: rows.length ? 0 : gap, pieces: [] });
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
	const dates = entry.dates && `${SEPARATOR}${entry.dates}`;
	const title = paragraph(widthOf, entry.title, TITLE, { gap: first ? 0 : 9, narrower: dates ? widthOf(dates, ABOUT) : 0 });
	if (dates) title.at(-1)!.pieces.push({ text: dates, x: widthOf(title.at(-1)!.pieces[0].text, TITLE), style: ABOUT });
	const head = [...title, ...inline(widthOf, entry.about, ABOUT, 0)];
	const text = entry.text.flatMap((p) => paragraph(widthOf, p, TEXT, { gap: 3 }));
	const bullets = entry.bullets.flatMap((text, i) => {
		const rows = paragraph(widthOf, text, TEXT, { indent: DOT_INDENT, gap: i ? 2.5 : 3 });
		rows[0].pieces.unshift({ text: "•", x: 1.5, style: TEXT });
		return rows;
	});
	return [...head, ...text, ...bullets];
}

/** Each group as one text: its name, then its skills. */
function skillRows(widthOf: Ruler, skills: NonNullable<Part["skills"]>): Row[] {
	return skills.flatMap((s) => {
		const name = paragraph(widthOf, `${s.name}:`, TITLE, { gap: 3 });
		const last = name.at(-1)!;
		// The space is written too: a reader that doesn't measure gaps would make one word of the two.
		last.pieces[0].text += " ";
		const x = widthOf(last.pieces[0].text, TITLE);
		// The first line has less room, the others all of it.
		const [beside] = wrap(widthOf, s.items, TEXT, WIDTH - x);
		if (beside) last.pieces.push({ text: beside, x, style: TEXT });
		return [...name, ...paragraph(widthOf, s.items.slice(beside?.length ?? 0).trimStart(), TEXT)];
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
		return [{ height: HEADING.leading, gap: 17, rule: true, pieces: [{ text: title, x: 0, style: HEADING }] }, ...rows];
	};
	const narrower = cv.photo ? PHOTO.width + PHOTO.beside : 0;
	const body = cv.parts.flatMap(section);
	if (cv.photo && body.length) body[0].under = PHOTO.height + PHOTO.below;
	return [
		...paragraph(widthOf, cv.name, NAME, { narrower }),
		...(cv.headline ? paragraph(widthOf, cv.headline, HEADLINE, { narrower }) : []),
		...inline(widthOf, cv.contact, CONTACT, 2, narrower),
		...body,
	];
}

/** Where each row goes, or null when they don't fit. `squeeze` makes lines and even more so the space between them smaller (1 = as designed). */
function place(rows: readonly Row[], squeeze: number): { row: Row; y: number }[] | null {
	let y = PAGE.top;
	const placed = rows.map((row, i) => {
		y = Math.max(y, PAGE.top + (row.under ?? 0)) + (i ? row.gap * (2 * squeeze - 1) : 0);
		const at = { row, y };
		y += row.height * squeeze;
		return at;
	});
	return y > FLOOR ? null : placed;
}

/** Space as designed, and as little of it as still reads well. */
const SQUEEZES = [1, 0.97, 0.94, 0.91, 0.88];

/** Something that had no room: a bullet, a project (or volunteering, or writing), a group of skills, a detail of an education, a job. */
export interface LeftOut {
	of: "bullets" | "extras" | "skills" | "details" | "jobs";
	/** The bullet or detail itself, else its name. */
	text: string;
}

/** What is left out of a CV that doesn't fit, one after the other: at first what is there in plenty, at last what matters. `keep`: how many of them stay for now. */
const LEAST_FIRST: { of: LeftOut["of"]; keep: number }[] = [
	{ of: "bullets", keep: 5 },
	{ of: "extras", keep: 3 },
	{ of: "skills", keep: 6 },
	{ of: "details", keep: 0 },
	{ of: "bullets", keep: 4 },
	{ of: "skills", keep: 5 },
	{ of: "extras", keep: 2 },
	{ of: "bullets", keep: 3 },
	{ of: "skills", keep: 3 },
	{ of: "extras", keep: 1 },
	{ of: "bullets", keep: 2 },
	{ of: "jobs", keep: 2 },
	{ of: "extras", keep: 0 },
	{ of: "bullets", keep: 1 },
	{ of: "skills", keep: 1 },
	{ of: "jobs", keep: 1 },
];

/** The last item of the longest list, when that has more than `keep`: the first ones matter most, and of equal lists the first. */
function dropLast<T>(lists: readonly T[][], keep: number): T | null {
	const longest = lists.reduce<T[]>((a, b) => (b.length >= a.length ? b : a), []);
	return longest.length > keep ? longest.pop()! : null;
}

/** Leaves one thing out of `cv`, the least important one, and says which. Null when there is nothing left to leave out. */
function shorten(cv: CvContent): LeftOut | null {
	const entries = (of: Part["of"][]) => cv.parts.filter((p) => of.includes(p.of)).map((p) => p.entries ?? []);
	const all = cv.parts.flatMap((p) => p.entries ?? []);
	const take = (of: LeftOut["of"], keep: number): string | undefined | null => {
		switch (of) {
			case "bullets":
				return dropLast(all.map((e) => e.bullets), keep);
			case "extras":
				return dropLast(entries(["projects", "volunteering", "writing"]), keep)?.title;
			case "skills":
				return dropLast(cv.parts.map((p) => p.skills ?? []), keep)?.name;
			case "details":
				return dropLast(entries(["education"]).flat().map((e) => e.text), keep);
			case "jobs":
				return dropLast(entries(["experience"]), keep)?.title;
		}
	};
	for (const { of, keep } of LEAST_FIRST) {
		const text = take(of, keep);
		if (text != null) return { of, text };
	}
	return null;
}

/** The CV on its one page. What doesn't fit there, even with the least space, is left out; null when nothing helps. */
function onePage(widthOf: Ruler, whole: CvContent): { page: { row: Row; y: number }[]; leftOut: LeftOut[] } | null {
	const cv = structuredClone(whole);
	const leftOut: LeftOut[] = [];
	for (;;) {
		const rows = rowsOf(widthOf, cv);
		for (const squeeze of SQUEEZES) {
			const page = place(rows, squeeze);
			if (page) return { page, leftOut };
		}
		const next = shorten(cv);
		if (!next) return null;
		leftOut.push(next);
	}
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

/** The photo in its corner. One of another shape is cut to it, never at the top: there is the head. */
function drawPhoto(doc: Doc, file: ArrayBuffer): void {
	const [x, y] = [PAGE.width - PAGE.right - PHOTO.width, PAGE.top];
	doc.save().roundedRect(x, y, PHOTO.width, PHOTO.height, 4).clip();
	doc.image(file, x, y, { cover: [PHOTO.width, PHOTO.height], align: "center" });
	doc.restore();
}

/**
 * The CV as a PDF file of exactly one page, or in plain words why there can't be one. The same content always gives the
 * same bytes. `photo`: the file of the one it names; without it its place stays empty.
 */
export async function renderCv(cv: CvContent, photo?: ArrayBuffer): Promise<{ file: Uint8Array<ArrayBuffer>; leftOut: LeftOut[] } | { problem: string }> {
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

	const fitted = onePage(widthOf, cv);
	if (!fitted) return { problem: "It doesn't fit on one page, however much is left out. Make the intro or the texts of its entries shorter" };
	for (const { row, y } of fitted.page) draw(doc, widthOf, row, y);
	if (photo) drawPhoto(doc, photo);
	doc.end();
	await done;
	return { file: new Uint8Array(await new Blob(chunks).arrayBuffer()), leftOut: fitted.leftOut };
}
