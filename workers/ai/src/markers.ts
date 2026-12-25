// Markers stand for formatting inside a sentence that is translated as a whole: <1>…</1> around words (a link, bold) and
// <2/> for a single thing (an image, a line break, a URL). The model may move them, but must keep them; this file checks.

/** Also what a literal text must not look like: such text is itself sent as a <n/> marker. */
export const MARKER = /<\/?\d+\s*\/?>/g;

const LETTER = /\p{L}/u;

export type MarkedToken = { type: "text"; text: string } | { type: "open" | "close" | "atom"; id: number };

interface Mark {
	atom: boolean;
	parent: number;
	/** There is something to read between open and close. */
	filled: boolean;
}

export function tokens(marked: string): MarkedToken[] {
	const out: MarkedToken[] = [];
	let last = 0;
	for (const m of marked.matchAll(MARKER)) {
		if (m.index > last) out.push({ type: "text", text: marked.slice(last, m.index) });
		const close = m[0][1] === "/";
		const atom = /\/>$/.test(m[0]);
		// "</1/>" is neither: id 0 is never given out, so the check refuses it.
		out.push({ type: atom ? "atom" : close ? "close" : "open", id: close && atom ? 0 : Number(/\d+/.exec(m[0])![0]) });
		last = m.index + m[0].length;
	}
	if (last < marked.length) out.push({ type: "text", text: marked.slice(last) });
	return out;
}

/** The markers of a text, or null when they are doubled or badly nested. */
function marks(marked: string): Map<number, Mark> | null {
	const found = new Map<number, Mark>();
	const stack: number[] = [];
	for (const t of tokens(marked)) {
		if (t.type === "text") {
			if (t.text.trim()) for (const id of stack) found.get(id)!.filled = true;
		} else if (t.type === "close") {
			if (stack.pop() !== t.id) return null;
		} else {
			if (found.has(t.id)) return null;
			found.set(t.id, { atom: t.type === "atom", parent: stack.at(-1) ?? 0, filled: false });
			if (t.type === "open") stack.push(t.id);
		}
	}
	return stack.length ? null : found;
}

/**
 * Whether [answer] has exactly the markers of [source]: each once, properly nested, inside the same marker as before (a
 * picture must not fall out of its link) and not empty when there were words in it (a link nobody can click).
 */
export function sameMarkers(source: string, answer: string): boolean {
	const want = marks(source);
	const got = marks(answer);
	if (!want || !got || want.size !== got.size) return false;
	for (const [id, w] of want) {
		const g = got.get(id);
		if (!g || g.atom !== w.atom || g.parent !== w.parent || (w.filled && !g.filled)) return false;
	}
	return true;
}

/** The texts between the markers that have words, trimmed: what is asked when the markers did not survive. */
export const runs = (source: string): string[] => tokens(source).flatMap((t) => (t.type === "text" && LETTER.test(t.text) ? [t.text.trim()] : []));

/** The source with every run replaced by its translation. */
export function withRuns(source: string, translate: (run: string) => string): string {
	return tokens(source)
		.map((t) => {
			if (t.type === "atom") return `<${t.id}/>`;
			if (t.type !== "text") return t.type === "open" ? `<${t.id}>` : `</${t.id}>`;
			const run = t.text.trim();
			return LETTER.test(run) ? t.text.replace(run, () => translate(run)) : t.text;
		})
		.join("");
}
