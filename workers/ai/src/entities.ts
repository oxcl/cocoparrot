// Character references (&amp; &#1234; &nbsp;) as a browser decodes them in text, with a map back to the source so that a
// slice of the decoded text can be put back byte for byte.

// The HTML 4 names; a name that is not here is reported as opaque and never touched. U+00A0 to U+00FF in order:
const LATIN1 =
	"nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest " +
	"Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig " +
	"agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml";
const OTHERS =
	"quot:22 amp:26 lt:3c gt:3e QUOT:22 AMP:26 LT:3c GT:3e COPY:a9 REG:ae apos:27 Tab:9 NewLine:a num:23 excl:21 comma:2c period:2e colon:3a semi:3b sol:2f lpar:28 rpar:29 commat:40 equals:3d plus:2b percnt:25 dollar:24 ast:2a lowbar:5f NonBreakingSpace:a0 ZeroWidthSpace:200b " +
	"OElig:152 oelig:153 Scaron:160 scaron:161 Yuml:178 fnof:192 circ:2c6 tilde:2dc " +
	"Alpha:391 Beta:392 Gamma:393 Delta:394 Epsilon:395 Zeta:396 Eta:397 Theta:398 Iota:399 Kappa:39a Lambda:39b Mu:39c Nu:39d Xi:39e Omicron:39f Pi:3a0 Rho:3a1 Sigma:3a3 Tau:3a4 Upsilon:3a5 Phi:3a6 Chi:3a7 Psi:3a8 Omega:3a9 " +
	"alpha:3b1 beta:3b2 gamma:3b3 delta:3b4 epsilon:3b5 zeta:3b6 eta:3b7 theta:3b8 iota:3b9 kappa:3ba lambda:3bb mu:3bc nu:3bd xi:3be omicron:3bf pi:3c0 rho:3c1 sigmaf:3c2 sigma:3c3 tau:3c4 upsilon:3c5 phi:3c6 chi:3c7 psi:3c8 omega:3c9 thetasym:3d1 upsih:3d2 piv:3d6 " +
	"ensp:2002 emsp:2003 numsp:2007 puncsp:2008 thinsp:2009 hairsp:200a zwnj:200c zwj:200d lrm:200e rlm:200f ndash:2013 mdash:2014 horbar:2015 lsquo:2018 rsquo:2019 sbquo:201a ldquo:201c rdquo:201d bdquo:201e dagger:2020 Dagger:2021 bull:2022 hellip:2026 permil:2030 prime:2032 Prime:2033 lsaquo:2039 rsaquo:203a oline:203e frasl:2044 NoBreak:2060 euro:20ac " +
	"image:2111 weierp:2118 real:211c trade:2122 alefsym:2135 larr:2190 uarr:2191 rarr:2192 darr:2193 harr:2194 crarr:21b5 lArr:21d0 uArr:21d1 rArr:21d2 dArr:21d3 hArr:21d4 " +
	"forall:2200 part:2202 exist:2203 empty:2205 nabla:2207 isin:2208 notin:2209 ni:220b prod:220f sum:2211 minus:2212 lowast:2217 radic:221a prop:221d infin:221e ang:2220 and:2227 or:2228 cap:2229 cup:222a int:222b there4:2234 sim:223c cong:2245 asymp:2248 ne:2260 equiv:2261 le:2264 ge:2265 sub:2282 sup:2283 nsub:2284 sube:2286 supe:2287 oplus:2295 otimes:2297 perp:22a5 sdot:22c5 " +
	"lceil:2308 rceil:2309 lfloor:230a rfloor:230b lang:27e8 rang:27e9 loz:25ca spades:2660 clubs:2663 hearts:2665 diams:2666 star:2606 starf:2605 phone:260e check:2713 cross:2717";

const NAMED = new Map<string, string>();
/** Names that browsers also accept without the semicolon ("&nbsp", "&copy2026"). */
const LEGACY = new Set<string>(["quot", "amp", "lt", "gt", "QUOT", "AMP", "LT", "GT", "COPY", "REG"]);
LATIN1.split(" ").forEach((name, i) => {
	NAMED.set(name, String.fromCharCode(0xa0 + i));
	LEGACY.add(name);
});
for (const pair of OTHERS.split(" ")) {
	const [name, hex] = pair.split(":");
	NAMED.set(name, String.fromCharCode(parseInt(hex, 16)));
}

/** What numeric references 0x80 to 0x9F mean (windows-1252), as the HTML standard has it. */
const C1 = [0x20ac, 0, 0x201a, 0x192, 0x201e, 0x2026, 0x2020, 0x2021, 0x2c6, 0x2030, 0x160, 0x2039, 0x152, 0, 0x17d, 0, 0, 0x2018, 0x2019, 0x201c, 0x201d, 0x2022, 0x2013, 0x2014, 0x2dc, 0x2122, 0x161, 0x203a, 0x153, 0, 0x17e, 0x178];

function numeric(code: number): string {
	if (code >= 0x80 && code <= 0x9f && C1[code - 0x80]) code = C1[code - 0x80];
	if (!(code > 0 && code <= 0x10ffff) || (code >= 0xd800 && code <= 0xdfff)) return "\ufffd";
	return String.fromCodePoint(code);
}

export interface Decoded {
	text: string;
	/** Source offset of a decoded offset (0 to text.length). */
	at(offset: number): number;
	/** Decoded ranges that are references this table does not know: kept as the source has them. */
	opaque: [start: number, end: number][];
}

const REFERENCE = /&(?:#[xX]([0-9a-fA-F]+);?|#([0-9]+);?|([a-zA-Z][a-zA-Z0-9]*)(;?))/g;

export function decode(raw: string): Decoded {
	if (!raw.includes("&")) return { text: raw, at: (i) => i, opaque: [] };
	let text = "";
	let last = 0;
	const opaque: [number, number][] = [];
	// After decoded offset jumps[n].out the source continues at jumps[n].src, one to one until the next jump.
	const jumps: { out: number; src: number }[] = [{ out: 0, src: 0 }];
	for (const m of raw.matchAll(REFERENCE)) {
		let value: string | undefined;
		let length = m[0].length;
		if (m[1] !== undefined) value = numeric(parseInt(m[1], 16));
		else if (m[2] !== undefined) value = numeric(parseInt(m[2], 10));
		else if (m[4] && NAMED.has(m[3])) value = NAMED.get(m[3]);
		else {
			for (let n = Math.min(m[3].length, 6); n >= 2 && value === undefined; n--) {
				if (LEGACY.has(m[3].slice(0, n))) {
					value = NAMED.get(m[3].slice(0, n));
					length = n + 1;
				}
			}
		}
		if (value === undefined && !m[4]) continue; // "AT&T": just an ampersand
		text += raw.slice(last, m.index);
		if (value === undefined) opaque.push([text.length, text.length + length]);
		else jumps.push({ out: text.length, src: m.index });
		text += value ?? m[0];
		last = m.index + length;
		if (value !== undefined) jumps.push({ out: text.length, src: last });
	}
	text += raw.slice(last);
	const at = (offset: number) => {
		let lo = 0;
		let hi = jumps.length - 1;
		while (lo < hi) {
			const mid = (lo + hi + 1) >> 1;
			if (jumps[mid].out <= offset) lo = mid;
			else hi = mid - 1;
		}
		return jumps[lo].src + (offset - jumps[lo].out);
	};
	return { text, at, opaque };
}

/** For text between tags and for quoted attribute values. */
export const escapeHtml = (s: string): string => s.replace(/[&<>"]/g, (c) => (c === "&" ? "&amp;" : c === "<" ? "&lt;" : c === ">" ? "&gt;" : "&quot;"));
