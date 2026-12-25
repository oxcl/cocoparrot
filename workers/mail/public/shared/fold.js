// Generated from packages/items/src/fold.ts (packages/web-ui/test/mail-shared.test.ts). Don't edit.
/**
 * Text folding shared by every Coco search, on the servers and on the phone (`core:items` TextFold.kt):
 * compatibility forms folded (ﬁ → fi, full-width → ASCII), accents and harakat dropped, Persian/Arabic letter variants
 * unified, Persian/Arabic-Indic digits made ASCII, tatweel and zero-width characters dropped, lowercase (final sigma
 * ς → σ). The vectors in `fixtures/normalize.json` are the contract (docs/SHARED.md §2).
 */

/** Persian/Arabic letter variants → the one letter they are searched as. */
export const LETTER_FOLDS                                   = {
	0x064a: 0x06cc, // ي → ی
	0x0649: 0x06cc, // ى → ی
	0x0643: 0x06a9, // ك → ک
	0x0629: 0x0647, // ة → ه
	0x0623: 0x0627, // أ → ا
	0x0625: 0x0627, // إ → ا
	0x0622: 0x0627, // آ → ا
	0x0671: 0x0627, // ٱ → ا
	0x0624: 0x0648, // ؤ → و
};

/** Dropped outright: tatweel and the zero-width characters (ZWNJ, ZWJ, zero-width space, BOM). */
export const DROPPED                    = [0x0640, 0x200c, 0x200d, 0x200b, 0xfeff];

/** First code point of each run of ten digits folded to 0-9: Persian (۰-۹) and Arabic-Indic (٠-٩). */
export const DIGIT_RUNS                    = [0x06f0, 0x0660];

const ASCII = /^[\x00-\x7f]*$/;
const MARK = /\p{Mn}/u;

function foldChar(ch        )         {
	if (MARK.test(ch)) return ""; // accents, harakat
	const c = ch.codePointAt(0) ;
	for (const zero of DIGIT_RUNS) if (c >= zero && c <= zero + 9) return String.fromCharCode(48 + c - zero);
	const letter = LETTER_FOLDS[c];
	if (letter !== undefined) return String.fromCharCode(letter);
	return DROPPED.includes(c) ? "" : ch;
}

export function normalize(s        )         {
	if (ASCII.test(s)) return s.toLowerCase(); // most text: plain ASCII
	let out = "";
	for (const ch of s.normalize("NFKD")) out += foldChar(ch);
	return out.toLowerCase().replaceAll("ς", "σ");
}

/**
 * Arabic combining marks (harakat, U+064B–U+065F, and the superscript alef U+0670). `normalize` drops every non-spacing
 * mark; SQL can't tell categories apart, so `sqlFold` lists these. (Latin accents and case are left to the FTS
 * tokenizer: `unicode61 remove_diacritics 2`.)
 */
const ARABIC_MARKS                    = [...Array.from({ length: 0x065f - 0x064b + 1 }, (_, i) => 0x064b + i), 0x0670];

/** Every replacement `sqlFold` makes, in order: [from, to] code points, to = null for "drop". */
export const SQL_FOLDS                                                = [
	...Object.entries(LETTER_FOLDS).map(([from, to]) => [Number(from), to]         ),
	...DIGIT_RUNS.flatMap((zero) => Array.from({ length: 10 }, (_, i) => [zero + i, 48 + i]         )),
	...DROPPED.map((c) => [c, null]         ),
	...ARABIC_MARKS.map((c) => [c, null]         ),
];

/**
 * A SQL expression applying the letter, digit, zero-width and harakat folds of `normalize` to `expr` (nested REPLACE()
 * calls, characters written as char(n) so the SQL stays plain ASCII). Meant for what an FTS5 `unicode61
 * remove_diacritics 2` index is fed: together they fold text the way `normalize` does, except compatibility forms.
 */
export function sqlFold(expr        )         {
	let out = expr;
	for (const [from, to] of SQL_FOLDS) out = `REPLACE(${out},char(${from}),${to === null ? "''" : `char(${to})`})`;
	return out;
}

/**
 * Where `terms` (already folded with `normalize`) occur in `text`: sorted, merged `[start, end)` ranges in UTF-16 units
 * of the original text. The Kotlin twin is `TextFold.highlights`.
 */
export function highlights(text        , terms                   )                     {
	if (!terms.length || !text) return [];
	// The folded text, and for each of its units the character of `text` it came from.
	let folded = "";
	const from           = [];
	const size           = [];
	let at = 0;
	for (const ch of text) {
		const out = normalize(ch);
		for (let i = 0; i < out.length; i++) {
			from.push(at);
			size.push(ch.length);
		}
		folded += out;
		at += ch.length;
	}
	const found                     = [];
	for (const t of terms) {
		if (!t) continue;
		for (let i = folded.indexOf(t); i >= 0; i = folded.indexOf(t, i + t.length)) {
			const last = i + t.length - 1;
			found.push([from[i] , from[last]  + size[last] ]);
		}
	}
	found.sort((a, b) => a[0] - b[0]);
	const merged                     = [];
	for (const [start, end] of found) {
		const prev = merged.at(-1);
		if (prev && start <= prev[1]) prev[1] = Math.max(prev[1], end);
		else merged.push([start, end]);
	}
	return merged;
}
