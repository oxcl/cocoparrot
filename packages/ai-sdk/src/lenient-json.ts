/**
 * Reads the JSON a language model writes: single or curly quotes, bare keys and words, trailing or missing commas,
 * comments, Python's True/False/None, raw newlines in strings and missing closing brackets. Output cut off inside a
 * value is refused: half a "m12" reads as another, real ref.
 */

export class JsonError extends Error {}

const CLOSING: Record<string, string> = { '"': '"', "'": "'", "“": "”", "‘": "’" };
const ESCAPES: Record<string, string> = { n: "\n", t: "\t", r: "\r", b: "\b", f: "\f" };
const WORDS: Record<string, unknown> = { true: true, false: false, null: null, True: true, False: false, None: null, undefined: null };
const MAX_DEPTH = 32;

/** The object or array starting at `start`, and where it ends. Throws JsonError saying what is wrong. */
export function readJson(text: string, start = 0): { value: unknown; end: number } {
	let at = start;
	const fail = (what: string): never => {
		throw new JsonError(`${what} at character ${at + 1}${at < text.length ? ` (near "${text.slice(at, at + 20)}")` : ""}`);
	};
	const skip = () => {
		for (;;) {
			while (at < text.length && /\s/.test(text[at]!)) at++;
			if (text.startsWith("//", at)) at = text.indexOf("\n", at) < 0 ? text.length : text.indexOf("\n", at);
			else if (text.startsWith("/*", at)) at = text.indexOf("*/", at + 2) < 0 ? text.length : text.indexOf("*/", at + 2) + 2;
			else return;
		}
	};
	const string = (): string => {
		const close = CLOSING[text[at++]!]!;
		let out = "";
		while (at < text.length) {
			const ch = text[at++]!;
			// A curly-quoted string may hold straight quotes; a straight one only ends it when no curly close follows.
			if (ch === close || (close === "”" && ch === '"' && !text.includes("”", at))) return out;
			if (ch !== "\\" || at >= text.length) {
				out += ch;
				continue;
			}
			const e = text[at++]!;
			const hex = e === "u" ? /^[0-9a-fA-F]{4}/.exec(text.slice(at, at + 4)) : null;
			if (hex) {
				out += String.fromCharCode(parseInt(hex[0], 16));
				at += 4;
			} else out += ESCAPES[e] ?? e;
		}
		return fail("The text stops inside a string (cut off?)");
	};
	const bare = (): unknown => {
		const m = /^[^,{}[\]\n"]+/.exec(text.slice(at));
		if (!m) return fail("A value is missing");
		at += m[0].length;
		const word = m[0].trim();
		if (word in WORDS) return WORDS[word];
		if (at >= text.length) return fail("The text stops in the middle of a value (cut off?)");
		const n = Number(word);
		return word && Number.isFinite(n) ? n : word;
	};
	const value = (depth: number): unknown => {
		if (depth > MAX_DEPTH) return fail("Nested too deeply");
		skip();
		const ch = text[at];
		if (ch === undefined) return fail("A value is missing");
		if (ch in CLOSING) return string();
		if (ch === "[") {
			at++;
			const list: unknown[] = [];
			for (;;) {
				skip();
				if (text[at] === ",") at++;
				else if (at >= text.length) return list;
				else if (text[at] === "]") {
					at++;
					return list;
				} else if (text[at] === "}") return fail("Expected ]");
				else list.push(value(depth + 1));
			}
		}
		if (ch === "{") {
			at++;
			const object: Record<string, unknown> = {};
			for (;;) {
				skip();
				if (text[at] === ",") {
					at++;
					continue;
				}
				if (at >= text.length) return object;
				if (text[at] === "}") {
					at++;
					return object;
				}
				let key: string;
				if (text[at]! in CLOSING) key = string();
				else {
					const m = /^[A-Za-z_][A-Za-z0-9_-]*/.exec(text.slice(at));
					if (!m) return fail("Expected a property name");
					key = m[0];
					at += key.length;
				}
				skip();
				if (text[at] !== ":" && text[at] !== "=") return fail(`Expected : after "${key}"`);
				at++;
				object[key] = value(depth + 1);
			}
		}
		return bare();
	};
	skip();
	if (text[at] !== "{" && text[at] !== "[") fail("Expected { or [");
	const out = value(0);
	return { value: out, end: at };
}

/** Every object or array written somewhere in `text` (prose and code fences around them are ignored). */
export function findJson(text: string): { value: unknown; start: number }[] {
	const found: { value: unknown; start: number }[] = [];
	let tries = 0;
	for (let i = 0; i < text.length && tries < 100; i++) {
		if (text[i] !== "{" && text[i] !== "[") continue;
		tries++;
		try {
			const { value, end } = readJson(text, i);
			found.push({ value, start: i });
			i = end - 1;
		} catch {
			// not JSON here; look further
		}
	}
	return found;
}
