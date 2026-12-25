// A small HTML tokenizer that ends tags, comments and raw text exactly where a browser with scripting off does (the
// WHATWG tokenizer states). It never changes anything: tokens are offsets, and together they cover the whole source.

export interface Token {
	type: "text" | "start" | "end" | "comment" | "raw";
	start: number;
	end: number;
	/** Lowercase tag name (start, end, raw). */
	name: string;
	/** Lowercase names, undecoded values; the first of doubled attributes counts, as in browsers. */
	attrs: Map<string, string>;
	selfClosing: boolean;
	/** For "raw" (a whole <style>…</style>, <script>…</script>, …): its content. */
	content: string;
}

/** Elements whose content is not markup. (noscript is markup: mails are shown with scripting off.) */
const RAW_TEXT = new Set(["script", "style", "title", "textarea", "xmp", "iframe", "noembed", "noframes"]);
const NO_ATTRS: Map<string, string> = new Map();
const LETTER = /[a-zA-Z]/;
const isSpace = (c: string) => c === " " || c === "\n" || c === "\t" || c === "\r" || c === "\f";

export class Tokenizer {
	pos = 0;
	constructor(readonly src: string) {}

	/** The next token or null at the end. In [foreign] content (svg, math) nothing is raw text and CDATA exists. */
	next(foreign = false): Token | null {
		const { src } = this;
		const start = this.pos;
		if (start >= src.length) return null;
		if (src[start] === "<") {
			const c = src[start + 1] ?? "";
			if (LETTER.test(c)) return this.tag("start", start, start + 1, foreign);
			if (c === "/") {
				const d = src[start + 2] ?? "";
				if (LETTER.test(d)) return this.tag("end", start, start + 2, foreign);
				if (d) return this.token("comment", start, this.after(">", start + 2)); // "</>" and "</ …>"
			}
			if (c === "!") return this.token("comment", start, this.declaration(start, foreign));
			if (c === "?") return this.token("comment", start, this.after(">", start + 1));
		}
		// Text runs to the next "<" that opens something; a lone "<" is text.
		let i = start;
		do i = src.indexOf("<", i + 1);
		while (i >= 0 && !/[a-zA-Z!?]/.test(src[i + 1] ?? "") && !(src[i + 1] === "/" && i + 2 < src.length));
		return this.token("text", start, i < 0 ? src.length : i);
	}

	private token(type: Token["type"], start: number, end: number, name = "", attrs = NO_ATTRS, selfClosing = false, content = ""): Token {
		this.pos = end;
		return { type, start, end, name, attrs, selfClosing, content };
	}

	private after(what: string, from: number): number {
		const i = this.src.indexOf(what, from);
		return i < 0 ? this.src.length : i + what.length;
	}

	private declaration(start: number, foreign: boolean): number {
		const { src } = this;
		if (src.startsWith("<!--", start)) {
			if (src[start + 4] === ">") return start + 5;
			if (src.startsWith("->", start + 4)) return start + 6;
			const close = /--!?>/g;
			close.lastIndex = start + 4;
			return close.exec(src) ? close.lastIndex : src.length;
		}
		if (foreign && src.startsWith("<![CDATA[", start)) return this.after("]]>", start + 9);
		return this.after(">", start + 2); // doctype, <![if …]>, <!anything>
	}

	private tag(type: "start" | "end", start: number, nameAt: number, foreign: boolean): Token {
		const { src } = this;
		let i = nameAt;
		while (i < src.length && !isSpace(src[i]) && src[i] !== "/" && src[i] !== ">") i++;
		const name = src.slice(nameAt, i).toLowerCase();
		const attrs = new Map<string, string>();
		let selfClosing = false;
		for (;;) {
			while (i < src.length && (isSpace(src[i]) || src[i] === "/")) i++;
			// The end is inside the tag: browsers drop the unfinished tag, so nothing of it is text.
			if (i >= src.length) return this.token("comment", start, src.length);
			if (src[i] === ">") {
				selfClosing = src[i - 1] === "/";
				i++;
				break;
			}
			const from = i++; // a leading "=" belongs to the name
			while (i < src.length && !isSpace(src[i]) && src[i] !== "/" && src[i] !== ">" && src[i] !== "=") i++;
			const attr = src.slice(from, i).toLowerCase();
			while (i < src.length && isSpace(src[i])) i++;
			let value = "";
			if (src[i] === "=") {
				i++;
				while (i < src.length && isSpace(src[i])) i++;
				const quote = src[i];
				if (quote === '"' || quote === "'") {
					const end = src.indexOf(quote, i + 1);
					if (end < 0) return this.token("comment", start, src.length);
					value = src.slice(i + 1, end);
					i = end + 1;
				} else {
					const v = i;
					while (i < src.length && !isSpace(src[i]) && src[i] !== ">") i++;
					value = src.slice(v, i);
					// "<a href=x/>": the slash is part of the value, not a self-closing tag.
					if (src[i] === ">") {
						i++;
						if (!attrs.has(attr)) attrs.set(attr, value);
						break;
					}
				}
			}
			if (!attrs.has(attr)) attrs.set(attr, value);
		}
		if (type === "start" && !foreign) {
			if (name === "plaintext") return this.token("raw", start, src.length, name, attrs, false, src.slice(i));
			if (RAW_TEXT.has(name)) {
				const close = name === "script" ? this.scriptEnd(i) : this.rawEnd(name, i);
				if (close < 0) return this.token("raw", start, src.length, name, attrs, false, src.slice(i));
				const end = this.tag("end", close, close + 2, true).end;
				return this.token("raw", start, end, name, attrs, false, src.slice(i, close));
			}
		}
		return this.token(type, start, i, name, attrs, selfClosing);
	}

	/** Offset of the "</name" that ends a raw text element, or -1. */
	private rawEnd(name: string, from: number): number {
		const close = new RegExp(`</${name}(?=[\\s/>])`, "gi");
		close.lastIndex = from;
		return close.exec(this.src)?.index ?? -1;
	}

	/** Scripts can hide a </script> inside "<!-- <script>": the "double escaped" states. */
	private scriptEnd(from: number): number {
		const step = /<!--|-->|<(\/?)script(?=[\s/>])/gi;
		step.lastIndex = from;
		let state: "plain" | "escaped" | "double" = "plain";
		for (let m = step.exec(this.src); m; m = step.exec(this.src)) {
			if (m[0] === "<!--") {
				if (state !== "plain") continue;
				state = "escaped";
				step.lastIndex -= 2; // "<!-->" also closes
			} else if (m[0] === "-->") state = "plain";
			else if (m[1]) {
				if (state !== "double") return m.index;
				state = "escaped";
			} else if (state === "escaped") state = "double";
		}
		return -1;
	}
}
