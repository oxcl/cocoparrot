#!/usr/bin/env node
// Differential test: does the HTML reader see a mail as a browser does? Real-looking mails, mutations of them and tag
// soup are "translated" by a model that shouts, one that attacks and one that moves things; Chromium parses input and
// output (scripting off, like the frame that shows mails), and only words may have changed.
//   node scripts/diff-chromium.mjs [--seed 1] [--cases 4000]
// Needs Playwright with Chromium, which is not a dependency of this repository: `npm i -g playwright` is enough.
import { execFileSync } from "node:child_process";
import { createRequire } from "node:module";
import { parseArgs } from "node:util";
import { fileURLToPath } from "node:url";
import { build } from "esbuild";

const { values } = parseArgs({ options: { seed: { type: "string", default: "1" }, cases: { type: "string", default: "4000" }, show: { type: "string", default: "5" } } });
const { chromium } = createRequire(`${execFileSync("npm", ["root", "-g"], { encoding: "utf8" }).trim()}/`)("playwright");

const at = (path) => fileURLToPath(new URL(path, import.meta.url));
const bundle = await build({
	stdin: { contents: `export * from "./src/html-reader"; export * from "./src/segments"; export * from "./src/markers"; export * as mails from "./test/fixtures/mails";`, resolveDir: at("..") },
	bundle: true,
	format: "esm",
	write: false,
});
const { readHtml, segments, tokens, mails } = await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].contents).toString("base64")}`);

// ---- reproducible chance ----
let state = Number(values.seed) >>> 0;
const random = () => {
	state = (state + 0x6d2b79f5) >>> 0;
	let t = Math.imul(state ^ (state >>> 15), 1 | state);
	t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
	return ((t ^ (t >>> 14)) >>> 0) / 2 ** 32;
};
const below = (n) => Math.floor(random() * n);
const pick = (list) => list[below(list.length)];

// ---- inputs ----
const REAL = [mails.NEWSLETTER, mails.OUTLOOK, mails.GMAIL_REPLY, mails.PERSIAN, mails.longHtml(2_000)];
const NAMES = (
	"a a b b i u em strong span span font div div p p td tr table tbody th ul li ol h1 h2 blockquote center pre code br img hr button form input label nobr big small " +
	"svg math style script title textarea select option optgroup noscript template xmp iframe noembed noframes foreignObject desc mi mtext annotation-xml g path " +
	"dl dd dt ruby rt rp object applet marquee fieldset legend details summary body html head caption colgroup col thead frameset plaintext listing o:p wbr video dialog address"
).split(" ");
const ATTRS = [` title="a > b"`, ` title='it "is"'`, ` href=x/`, ` href="https://a.example/?a=1&amp;b=2"`, ` hidden`, ` style="display:none"`, ` style='font-size:0'`, ` class=x`, ` alt="`, ` title='`, ` =x`, ` a='b'c="d"`, `/`, ` translate=no`, ` encoding="text/html"`, ` color=red`];
const BITS = ["some words", "more words here", " ", "\n", "&amp;", "&lt;b&gt;", "&#8217;", "&nbsp;", "&notit;", "AT&T", "1 < 2", "<", "</", "<!--", "-->", "--!>", "<!-->", "<![CDATA[", "]]>", "<!doctype html>", "<?xml", ">", `"`, "'", "&", "<!-- note -->", "</ x>", "https://x.example/a.", "سلام دنیا", "\0", "\r\n"];
const tag = () => (random() < 0.4 ? `</${pick(NAMES)}>` : `<${pick(NAMES)}${random() < 0.3 ? pick(ATTRS) : ""}${random() < 0.05 ? "" : ">"}`);
const bit = () => (random() < 0.55 ? tag() : pick(BITS));
/** Where raw text ends or not depends on what is around it: a wrong guess puts words into an attribute. */
const TRAPS = "svg math style title script mi mtext annotation-xml foreignObject desc select option a xmp noscript textarea template table p iframe".split(" ");
const trap = () => Array.from({ length: 3 + below(8) }, () => (random() < 0.7 ? `<${random() < 0.4 ? "/" : ""}${pick(TRAPS)}${random() < 0.1 ? pick(ATTRS) : ""}>` : pick([`<a title='`, `<a title="`, "' some words", `" some words`, "more words", "<!--", "-->", "'>", `">`]))).join("");
const soup = () => Array.from({ length: 2 + below(14) }, bit).join("");
function mutated() {
	let s = pick(REAL);
	for (let n = 1 + below(5); n; n--) {
		const i = below(s.length), j = Math.min(s.length, i + 1 + below(random() < 0.7 ? 3 : 60));
		const kind = below(4);
		s = kind === 0 ? s.slice(0, i) + s.slice(j) : kind === 1 ? s.slice(0, i) + bit() + s.slice(i) : kind === 2 ? s.slice(0, j) + s.slice(i) : s.slice(0, i) + bit() + s.slice(j);
	}
	return s;
}

// ---- models ----
const ATTACKS = [`'"><img src=x onerror=y>`, `' onclick='x`, `" onclick="x`, `--><i>x</i>`, `</style></script></title><i>x</i>`, `]]><i>`, `&lt;i&gt;`, "x=y /> z", "<!--", "`"];
const words = (text, f) => tokens(text).map((t) => (t.type === "text" ? f(t.text) : t.type === "atom" ? `<${t.id}/>` : t.type === "open" ? `<${t.id}>` : `</${t.id}>`)).join("");
const shout = (text) => words(text, (s) => s.replace(/[a-z]/g, (c) => c.toUpperCase()));
const attack = (text) => words(text, (s) => s.replace(/\p{L}+/u, () => pick(ATTACKS) + "zz"));
/** Everything on the top level in reverse order, as a language with another word order might. */
function move(text) {
	const parts = [];
	let depth = 0;
	for (const m of text.matchAll(/<\/?\d+\/?>|[^<]+|</g)) {
		if (depth) parts[parts.length - 1] += m[0];
		else parts.push(m[0]);
		if (/^<\d+>$/.test(m[0])) depth++;
		else if (/^<\/\d/.test(m[0])) depth--;
	}
	return parts.reverse().join(" ");
}
const translated = (parts, model) => parts.map((p) => (typeof p === "string" ? p : p.render(model(p.text)))).join("");

// ---- the browser's view ----
/** Every element with its ancestors, attributes and own text; sorted, as comments and moved words may change the order. */
function view(html) {
	const doc = new DOMParser().parseFromString(html, "text/html");
	for (const e of doc.querySelectorAll("span[dir]")) if (e.attributes.length === 1) e.replaceWith(...e.childNodes); // the translator's own
	const out = [];
	const walk = (node, path) => {
		const own = [...node.childNodes].filter((n) => n.nodeType === 3).map((n) => n.data).join(" "); // kept apart, or "&" and the next word look like a reference
		// Blink decodes "&ampz" in an attribute now and then, whatever the standard says.
		const attrs = [...(node.attributes ?? [])].map((a) => `${a.name}=${a.value.replace(/&(?:amp)+;?/g, "&").replace(/&not/g, "\u00ac")}`).join("|");
		// What stands before the first word is in the head, the same behind it in the body: no difference to see.
		const top = /^(HTML|HEAD|BODY)$/.test(node.nodeName);
		const here = top ? "" : `${path}/${node.namespaceURI?.includes("xhtml") === false ? "x:" : ""}${node.nodeName}[${attrs}]`;
		const raw = /^(style|script|title|textarea|xmp|iframe|noembed|noframes)$/i.test(node.nodeName);
		const empty = !node.childElementCount && !own.trim() && !/^(img|br|hr|input|embed)$/i.test(node.nodeName);
		if (!top || own.trim()) out.push({ here, empty, text: raw ? "" : own, raw: raw ? own : "" });
		for (const c of node.childNodes) c.nodeType === 1 ? walk(c, here) : c.nodeType === 8 && out.push({ here: `<!--${c.data}`, text: "", raw: "" });
		if (node.content) walk(node.content, here);
	};
	for (const c of doc.childNodes) c.nodeType === 1 ? walk(c, "") : c.nodeType === 8 && out.push({ here: `<!--${c.data}`, text: "", raw: "" });
	return out;
}
const compare = (cases) =>
	cases.map(({ from, to, model }) => {
		// Empty wrappers and <wbr> go to the start of the sentence. In broken markup an element that was never closed can
		// hold a moved one or not. Then only what is there counts, not where.
		const elements = (v) => v.map((e) => `${model === "move" || e.empty ? e.here.replace(/^.*\](?=\/)/s, "") : e.here} ${e.raw}`).sort().join("\n");
		const letters = (v) => v.filter((e) => !e.empty).map((e) => `${e.here} ${e.text.normalize("NFC").toUpperCase().replace(/[\s\0-\x1f\x7f\ufffd]/g, "")}`).sort().join("\n");
		const a = view(from), b = view(to);
		const differ = (x, y) => (x === y ? "" : `\n  ${x.split("\n").filter((l) => !y.includes(l)).join("\n  ")}\n  => ${y.split("\n").filter((l) => !x.includes(l)).join("\n  ")}`);
		return differ(elements(a), elements(b)) || (model === "shout" ? differ(letters(a), letters(b)) : "");
	});

// ---- run ----
const browser = await chromium.launch();
const page = await browser.newPage();
await page.addScriptTag({ content: `${view}\nwindow.compare = ${compare}` });
const failures = [];
let changed = 0;
const total = Number(values.cases);
for (let done = 0; done < total; done += 250) {
	const batch = [];
	for (let i = 0; i < 250 && done + i < total; i++) {
		const from = [mutated, soup, trap][below(3)]();
		const parts = segments(readHtml(from), { html: true });
		if (parts.map((p) => (typeof p === "string" ? p : p.raw)).join("") !== from) failures.push({ why: "lost source", from, to: "" });
		for (const [model, f] of Object.entries({ shout, attack, move })) {
			const to = translated(parts, f);
			if (to !== from) batch.push({ from, to, model });
		}
	}
	changed += batch.length;
	const verdicts = await page.evaluate((cases) => window.compare(cases), batch);
	verdicts.forEach((why, i) => why && failures.push({ why: `${batch[i].model}: ${why}`, ...batch[i] }));
}
await browser.close();
console.log(`seed ${values.seed}: ${total} documents, ${changed} translations compared, ${failures.length} differ`);
for (const f of failures.sort((a, b) => a.from.length - b.from.length).slice(0, Number(values.show))) console.log(`\n${f.why.slice(0, 900)}\n  in:  ${JSON.stringify(f.from.slice(0, 600))}\n  out: ${JSON.stringify(f.to.slice(0, 600))}`);
process.exitCode = failures.length ? 1 : 0;
