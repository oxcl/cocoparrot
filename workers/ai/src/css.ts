// The few style rules that decide whether text can be seen: inline styles and the simple class / id rules of the mail's
// own <style> elements. Not a cascade: enough for what mails do (preheaders, blocks for one kind of screen only).

type Decls = Map<string, { value: string; important: boolean }>;

const PROPS = new Set(["display", "visibility", "opacity", "font-size", "max-height", "height", "overflow", "overflow-y", "white-space"]);
const MAX_RULES = 2_000;
/** Rules looked at for one mail; a real one needs a fraction. Past this, only inline styles count. */
const MAX_MATCHING = 5_000_000;

function declarations(css: string): Decls {
	const out: Decls = new Map();
	for (const part of css.split(";")) {
		const colon = part.indexOf(":");
		if (colon < 0) continue;
		let prop = part.slice(0, colon).trim().toLowerCase();
		let value = part.slice(colon + 1).trim().toLowerCase();
		const important = /!\s*important$/.test(value);
		if (important) value = value.replace(/\s*!\s*important$/, "");
		if (prop === "font") {
			prop = "font-size";
			value = /(?:^|\s)((?:\d+\.?\d*|\.\d+)(?:px|pt|em|rem|%)?)(?=[\s/])/.exec(value)?.[1] ?? "inherit";
		}
		if (PROPS.has(prop) && (important || !out.get(prop)?.important)) out.set(prop, { value, important });
	}
	return out;
}

interface Rule {
	tag: string;
	classes: string[];
	ids: string[];
	decls: Decls;
	/** Inside an @media (or other conditional) block. */
	conditional: boolean;
}

export class StyleRules {
	private readonly rules = new Map<string, Rule[]>();
	private count = 0;
	private looked = 0;

	/** Adds the content of one <style>; [media] is its attribute. */
	add(css: string, media = ""): void {
		if (/\bprint\b/i.test(media)) return;
		this.parse(css.replace(/\/\*[\s\S]*?(?:\*\/|$)|<!--|-->/g, ""), /[a-z]/i.test(media.replace(/\b(?:all|screen)\b/gi, "")));
	}

	private parse(css: string, conditional: boolean): void {
		let i = 0;
		while (i < css.length && this.count < MAX_RULES) {
			const open = css.indexOf("{", i);
			if (open < 0) return;
			const prelude = css.slice(i, open).split(";").at(-1)!.trim(); // after "@import …;"
			let close = css.indexOf("}", open);
			if (prelude.startsWith("@")) {
				let depth = 1;
				let j = open + 1;
				for (; j < css.length && depth; j++) depth += css[j] === "{" ? 1 : css[j] === "}" ? -1 : 0;
				close = depth ? css.length : j - 1;
				if (!conditional && /^@(?:media|supports|layer)\b/i.test(prelude) && !/\bprint\b/i.test(prelude)) this.parse(css.slice(open + 1, close), true);
			} else {
				if (close < 0) close = css.length;
				const decls = declarations(css.slice(open + 1, close));
				if (decls.size) for (const selector of prelude.split(",")) this.rule(selector.trim(), decls, conditional);
			}
			i = close + 1;
		}
	}

	private rule(selector: string, decls: Decls, conditional: boolean): void {
		const m = /^([a-z][a-z0-9]*|\*)?((?:[.#][\w-]+)+)$/i.exec(selector);
		if (!m) return;
		const names = m[2].match(/[.#][\w-]+/g)!;
		const rule: Rule = {
			tag: m[1] && m[1] !== "*" ? m[1].toLowerCase() : "",
			classes: names.filter((n) => n[0] === ".").map((n) => n.slice(1)),
			ids: names.filter((n) => n[0] === "#").map((n) => n.slice(1)),
			decls,
			conditional,
		};
		const list = this.rules.get(names[0]);
		if (list) list.push(rule);
		else this.rules.set(names[0], [rule]);
		this.count++;
	}

	private matching(tag: string, id: string, classes: string[]): Rule[] {
		if (!this.count) return [];
		const out: Rule[] = [];
		const own = new Set(classes);
		for (const key of [...[...own].map((c) => `.${c}`), `#${id}`]) {
			const rules = this.rules.get(key) ?? [];
			if ((this.looked += rules.length) > MAX_MATCHING) break;
			for (const r of rules) {
				if ((!r.tag || r.tag === tag) && r.classes.every((c) => own.has(c)) && r.ids.every((x) => x === id)) out.push(r);
			}
		}
		return out;
	}

	look(tag: string, style: string, id: string, classes: string[]): Look {
		const rules = this.matching(tag, id, classes);
		if (!style && !rules.length) return PLAIN;
		const decls: Decls = new Map();
		const apply = (from: Decls) => from.forEach((d, prop) => (d.important || !decls.get(prop)?.important) && decls.set(prop, d));
		for (const r of rules) if (!r.conditional) apply(r.decls);
		if (style) apply(declarations(style.replace(/\/\*[\s\S]*?\*\//g, "")));
		const get = (prop: string) => decls.get(prop)?.value ?? "";
		const display = get("display");
		const clipped = /^(?:hidden|clip)/.test(get("overflow") || get("overflow-y")) && (isZero(get("max-height")) || isZero(get("height")));
		let hidden = display === "none" || clipped || isZero(get("opacity"));
		// Blocks for small screens are hidden inline and shown by an @media rule: on the phone that text is read.
		if (hidden && rules.some((r) => r.conditional && r.decls.has("display") && r.decls.get("display")!.value !== "none")) hidden = false;
		const size = get("font-size");
		const visibility = get("visibility");
		const space = get("white-space");
		return {
			hidden,
			block: /^(?:block|flex|grid|table|list-item|flow-root)/.test(display),
			// 1px text is hidden text; em and % of a hidden size stay hidden.
			tiny: !size || size === "inherit" ? undefined : isZero(size) || /^(?:0?\.\d+|1(?:\.0*)?)(?:px|pt)$/.test(size) ? true : /(?:em|%)$/.test(size) && !/rem$/.test(size) ? undefined : false,
			invisible: visibility === "hidden" || visibility === "collapse" ? true : visibility === "visible" ? false : undefined,
			pre: !space || space === "inherit" ? undefined : /^(?:pre|break-spaces)/.test(space),
		};
	}
}

/** What the styles of one element say; undefined = inherited. */
export interface Look {
	/** Not shown, whatever its descendants say. */
	hidden: boolean;
	block: boolean;
	tiny?: boolean;
	invisible?: boolean;
	/** Line breaks in the source are line breaks on the screen. */
	pre?: boolean;
}
const PLAIN: Look = { hidden: false, block: false };

const isZero = (v: string) => /^(?:0+\.?0*|\.0+)(?:[a-z]+|%)?$/.test(v);
