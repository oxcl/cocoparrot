// HTML → pieces. Follows how browsers nest elements (implied end tags, scopes, misplaced end tags) as far as it matters
// for two questions: where does a block end, and is this text shown.
import { StyleRules } from "./css";
import { decode } from "./entities";
import { MAX_PIECES } from "./limits";
import type { Piece } from "./segments";
import { hardBreaks } from "./text-reader";
import { Tokenizer, type Token } from "./tokenizer";

const set = (names: string) => new Set(names.split(" "));
const VOID = set("area base basefont bgsound br col embed frame hr image img input keygen link meta param source track wbr");
const BLOCK = set(
	"address article aside blockquote body caption center colgroup dd details dialog dir div dl dt fieldset figcaption figure footer form frameset h1 h2 h3 h4 h5 h6 head header hgroup html legend li listing main menu nav ol optgroup option p pre search section summary table tbody td tfoot th thead tr ul",
);
/** "Special" elements: an end tag of another kind does not reach past them. */
const SPECIAL = new Set([...BLOCK, ...set("applet button marquee noscript object select template")]);
for (const name of ["dialog", "legend", "optgroup", "option"]) SPECIAL.delete(name);
const FORMATTING = set("a b big code em font i nobr s small strike strong tt u");
const CLOSES_P = set("address article aside blockquote center dd details dialog dir div dl dt fieldset figcaption figure footer form h1 h2 h3 h4 h5 h6 header hgroup hr li listing main menu nav ol p pre search section summary table ul xmp");
const HEADING = set("h1 h2 h3 h4 h5 h6");
const SCOPE = set("applet caption marquee object table td template th");
const TABLE_PART = set("caption col colgroup tbody td tfoot th thead tr");
/** Not wording: shown as it is. */
const VERBATIM = set("audio canvas code kbd object samp select var video");
const HIDDEN = set("datalist noembed noframes rp template");
const FOREIGN = set("math svg");
/** Tags that end an <svg> or <math> they are found in. */
const BREAKOUT = set("b big blockquote body br center code dd div dl dt em embed h1 h2 h3 h4 h5 h6 head hr i img li listing menu meta nobr ol p pre ruby s small span strong strike sub sup table tt u ul var");
const HTML_INSIDE = set("annotation-xml desc foreignobject mi mn mo ms mtext title");
const MAX_DEPTH = 512; // as in browsers

/** What decides how the text in an element is treated. */
interface State {
	hidden: boolean;
	tiny: boolean;
	invisible: boolean;
	verbatim: boolean;
	pre: boolean;
}

interface Open {
	name: string;
	block: boolean;
	/** Only what the element says itself. */
	own: Partial<State>;
	/** With what it inherits. */
	state: State;
}

const ROOT: State = { hidden: false, tiny: false, invisible: false, verbatim: false, pre: false };

export function readHtml(html: string): Piece[] {
	return new Reader(html).read();
}

class Reader {
	private readonly tokens: Tokenizer;
	private readonly rules = new StyleRules();
	private readonly pieces: Piece[] = [];
	private readonly stack: Open[] = [];

	constructor(private readonly html: string) {
		this.tokens = new Tokenizer(html);
		if (/<style/i.test(html)) {
			const first = new Tokenizer(html);
			for (let t = first.next(); t; t = first.next()) if (t.type === "raw" && t.name === "style") this.rules.add(t.content, t.attrs.get("media"));
		}
	}

	private get state(): State {
		return this.stack.at(-1)?.state ?? ROOT;
	}

	private push(...elements: Open[]) {
		for (const e of elements) {
			if (this.stack.length >= MAX_DEPTH) return;
			this.stack.push({ ...e, state: { ...this.state, ...e.own } });
		}
	}

	read(): Piece[] {
		for (let t = this.tokens.next(); t; t = this.tokens.next()) {
			if (this.pieces.length >= MAX_PIECES) {
				this.pieces.push({ type: "cut", raw: this.html.slice(t.start), rest: true });
				break;
			}
			const raw = this.html.slice(t.start, t.end);
			if (t.type === "text") this.text(raw);
			// Unfinished markup swallows the rest: nothing may move behind it.
			else if (t.end === this.html.length && (t.type === "comment" || t.type === "raw")) this.put("cut", raw);
			else if (t.type === "comment") this.put("ghost", raw);
			else if (t.type === "raw") {
				this.impliedEnds(t.name);
				this.put(t.name === "xmp" || t.name === "plaintext" ? "cut" : t.name === "textarea" || t.name === "iframe" ? "atom" : "ghost", raw);
			} else if (t.type === "start") this.startTag(t, raw);
			else this.endTag(t.name, raw);
		}
		return this.pieces;
	}

	private put(type: Piece["type"], raw: string, extra: Partial<Piece> = {}) {
		const { hidden, tiny, invisible } = this.state;
		if ((hidden || tiny || invisible) && (type === "text" || type === "atom" || type === "break")) type = "hidden";
		this.pieces.push({ type, raw, ...extra });
	}

	private text(raw: string) {
		if (this.state.verbatim && raw.trim()) return this.put("atom", raw, { word: true });
		if (!this.state.pre) return this.put("text", raw);
		const lines = raw.split(/(\r\n|\r|\n)/);
		const hard = hardBreaks(lines.filter((_, i) => i % 2 === 0));
		lines.forEach((s, i) => {
			if (i % 2) this.put(hard[(i - 1) / 2] ? "break" : "text", s);
			else if (s) this.put("text", s);
		});
	}

	private startTag(t: Token, raw: string) {
		const name = t.name;
		if (name === "html" || name === "head" || name === "body") return this.put("cut", raw);
		if (FOREIGN.has(name)) {
			const start = t.start;
			const whole = t.selfClosing || this.skipForeign(name);
			// One that another tag had to end needs that tag right behind it.
			return this.put(whole ? "atom" : "cut", this.html.slice(start, this.tokens.pos));
		}
		const inTable = this.find("table", TABLE_ONLY) >= 0;
		if (TABLE_PART.has(name) && !inTable) return this.put("cut", raw); // browsers ignore it
		this.impliedEnds(name);
		if (name === "br") return this.put("break", raw);
		if (name === "wbr") return this.put("ghost", raw);
		if (VOID.has(name)) return this.put(name === "img" || name === "image" || name === "input" || name === "embed" ? "atom" : name === "hr" || TABLE_PART.has(name) ? "cut" : "ghost", raw);

		const attr = (n: string) => decode(t.attrs.get(n) ?? "").text;
		const classes = attr("class").split(/\s+/).filter(Boolean);
		const look = this.rules.look(name, attr("style"), attr("id"), classes);
		const translate = t.attrs.has("translate") ? attr("translate").toLowerCase() : undefined;
		const own: Partial<State> = {};
		if (look.hidden || t.attrs.has("hidden") || HIDDEN.has(name) || (name === "dialog" && !t.attrs.has("open"))) own.hidden = true;
		if (look.tiny !== undefined) own.tiny = look.tiny;
		else if (name === "font" && t.attrs.has("size")) own.tiny = false;
		if (look.invisible !== undefined) own.invisible = look.invisible;
		if (VERBATIM.has(name) || classes.includes("notranslate") || translate === "no") own.verbatim = true;
		else if (translate === "yes" || translate === "") own.verbatim = false;
		if (look.pre !== undefined) own.pre = look.pre;
		else if (name === "pre" || name === "listing") own.pre = true;
		const el: Open = { name, block: BLOCK.has(name) || look.block, own, state: ROOT };
		this.push(el);
		if (el.block) this.put("cut", raw);
		else this.put("open", raw, { name, styled: t.attrs.has("style") || t.attrs.has("class") });
	}

	/** What browsers close by themselves before this start tag. */
	private impliedEnds(name: string) {
		if (CLOSES_P.has(name)) this.closeTo(this.find("p", BUTTON_SCOPE));
		if (name === "li") this.closeItem(["li"]);
		else if (name === "dd" || name === "dt") this.closeItem(["dd", "dt"]);
		else if (HEADING.has(name) && HEADING.has(this.stack.at(-1)?.name ?? "")) this.stack.pop();
		else if (name === "a" || name === "nobr" || name === "button") {
			const open = this.find(name, SCOPE);
			if (open < 0) return;
			if (name === "button") this.closeTo(open);
			else this.endFormatting(open);
			// The open one ends here: the sentence is split, so that nothing moves across this place.
			this.put("cut", "");
		}
		else if ((name === "option" || name === "optgroup") && this.stack.at(-1)?.name === "option") this.stack.pop();
		else if (TABLE_PART.has(name)) {
			const keep = name === "td" || name === "th" ? ["tr", "tbody", "thead", "tfoot", "table"] : name === "tr" ? ["tbody", "thead", "tfoot", "table"] : ["table"];
			let i = this.stack.length - 1;
			while (i >= 0 && !keep.includes(this.stack[i].name)) i--;
			this.stack.length = i + 1;
		}
	}

	private closeItem(names: string[]) {
		for (let i = this.stack.length - 1; i >= 0; i--) {
			const { name } = this.stack[i];
			if (names.includes(name)) return this.closeTo(i);
			if (SPECIAL.has(name) && name !== "address" && name !== "div" && name !== "p") return;
		}
	}

	private endTag(name: string, raw: string) {
		if (name === "br") return this.put("break", raw);
		if (name === "html" || name === "head" || name === "body") return this.put("cut", raw);
		if (FORMATTING.has(name)) {
			const i = this.find(name, SCOPE);
			const block = i >= 0 && this.stack[i].block;
			this.endFormatting(i);
			return this.put(block ? "cut" : "close", raw, { name });
		}
		if (SPECIAL.has(name) && name !== "noscript") {
			const table = name === "table" || TABLE_PART.has(name);
			let i = this.find(name, table ? TABLE_ONLY : name === "li" ? LIST_SCOPE : name === "p" ? BUTTON_SCOPE : SCOPE);
			if (HEADING.has(name)) i = this.stack.findLastIndex((e, n) => HEADING.has(e.name) && this.find(e.name, SCOPE) === n);
			const inline = !BLOCK.has(name) && !(i >= 0 && this.stack[i].block);
			if (i >= 0) {
				if (table) this.stack.length = i;
				else this.closeTo(i);
			}
			return this.put(inline ? "close" : "cut", raw, { name });
		}
		for (let i = this.stack.length - 1; i >= 0; i--) {
			const e = this.stack[i];
			if (e.name === name) {
				this.closeTo(i);
				return this.put(e.block ? "cut" : "close", raw, { name });
			}
			if (SPECIAL.has(e.name)) break;
		}
		this.put(BLOCK.has(name) ? "cut" : "close", raw, { name });
	}

	/** Index of the innermost open [name] that is not behind one of [bounds], or -1. */
	private find(name: string, bounds: Set<string>): number {
		for (let i = this.stack.length - 1; i >= 0; i--) {
			if (this.stack[i].name === name) return i;
			if (bounds.has(this.stack[i].name)) return -1;
		}
		return -1;
	}

	/** Closes the element at [i] and everything in it; formatting that was not closed goes on after it, as in browsers. */
	private closeTo(i: number) {
		if (i < 0) return;
		const [, ...inside] = this.stack.splice(i);
		this.push(...inside.filter((e) => FORMATTING.has(e.name)));
	}

	/** "<b><div>x</b>y</div>": only the <b> ends, blocks in it stay open. */
	private endFormatting(i: number) {
		if (i < 0) return;
		const [, ...inside] = this.stack.splice(i);
		this.push(...inside.filter((e) => SPECIAL.has(e.name) || FORMATTING.has(e.name)));
	}

	/** Moves past an <svg> or <math>: pictures, never translated. Their tags follow their own rules. False when it has no end. */
	private skipForeign(root: string): boolean {
		const stack = [{ name: root, html: false }];
		while (stack.length) {
			const top = stack.at(-1)!;
			const foreign = !top.html && !HTML_INSIDE.has(top.name);
			const from = this.tokens.pos;
			const t = this.tokens.next(foreign);
			if (!t) return false;
			const breaksOut =
				t.type === "start"
					? BREAKOUT.has(t.name) || (t.name === "font" && ["color", "face", "size"].some((a) => t.attrs.has(a)))
					: t.type === "end" && (t.name === "p" || t.name === "br");
			if (foreign && breaksOut) {
				while (stack.length && !stack.at(-1)!.html && !HTML_INSIDE.has(stack.at(-1)!.name)) stack.pop();
				this.tokens.pos = from;
				if (!stack.length) return false;
			} else if (t.type === "start") {
				const html = !foreign && !FOREIGN.has(t.name);
				if ((html ? !VOID.has(t.name) : !t.selfClosing) && stack.length < MAX_DEPTH) stack.push({ name: t.name, html });
			} else if (t.type === "end") {
				let i = stack.length - 1;
				if (top.html) while (stack[i].html && stack[i].name !== t.name && !SPECIAL.has(stack[i].name)) i--;
				else while (i >= 0 && stack[i].name !== t.name) i--;
				if (i >= 0 && stack[i].name === t.name && stack[i].html === top.html) stack.length = i;
				else if (foreign && this.find(t.name, SCOPE) >= 0) {
					this.tokens.pos = from; // the end of an element around the picture
					return false;
				}
			}
		}
		return true;
	}
}

const TABLE_ONLY = set("table template");
const LIST_SCOPE = new Set([...SCOPE, "ol", "ul"]);
const BUTTON_SCOPE = new Set([...SCOPE, "button"]);
