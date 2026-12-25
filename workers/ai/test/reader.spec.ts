// The parts that need no model: tokenizer, what is text and what is hidden, markers, writing back.
import { describe, expect, it } from "vitest";
import { decode } from "../src/entities";
import { readHtml } from "../src/html-reader";
import { sameMarkers } from "../src/markers";
import { Segment, segments, type Part } from "../src/segments";
import { readText } from "../src/text-reader";
import { Tokenizer } from "../src/tokenizer";
import * as mails from "./fixtures/mails";

const html = (s: string) => segments(readHtml(s), { html: true });
const text = (s: string) => segments(readText(s), { html: false });
const texts = (parts: Part[]) => parts.flatMap((p) => (typeof p === "string" ? [] : [p.text]));
const raw = (parts: Part[]) => parts.map((p) => (typeof p === "string" ? p : p.raw)).join("");
const only = (s: string): Segment => {
	const found = html(s).filter((p) => typeof p !== "string");
	expect(found).toHaveLength(1);
	return found[0];
};
const write = (parts: Part[], translate: (s: string) => string) => parts.map((p) => (typeof p === "string" ? p : p.render(translate(p.text)))).join("");

describe("tokenizer", () => {
	/** "type:source" of every token. */
	const cut = (s: string) => {
		const t = new Tokenizer(s);
		const out: string[] = [];
		for (let x = t.next(); x; x = t.next()) out.push(`${x.type}:${s.slice(x.start, x.end)}`);
		return out;
	};
	it.each([
		["quoted > in attributes", `<a title="a>b" x='>'>c</a>`, [`start:<a title="a>b" x='>'>`, "text:c", "end:</a>"]],
		["a quote inside an unquoted value", `<a b=c"d>e`, [`start:<a b=c"d>`, "text:e"]],
		["lone < is text", "1 < 2 <3 <", ["text:1 < 2 <3 <"]],
		["comments end at --> and --!>", "<!--a>b--!>c<!-- <!-- -->d", ["comment:<!--a>b--!>", "text:c", "comment:<!-- <!-- -->", "text:d"]],
		["short comments", "<!-->a<!--->b", ["comment:<!-->", "text:a", "comment:<!--->", "text:b"]],
		["bogus comments", "<![if !mso]>a</ b>c<?x?>d</>e", ["comment:<![if !mso]>", "text:a", "comment:</ b>", "text:c", "comment:<?x?>", "text:d", "comment:</>", "text:e"]],
		["style content is raw", "<style>a>b{} </styles></style >c", ["raw:<style>a>b{} </styles></style >", "text:c"]],
		["a script that hides its end", "<script><!-- <script></script> --></script>c", ["raw:<script><!-- <script></script> --></script>", "text:c"]],
		["noscript is markup without scripting", "<noscript><b>a</b></noscript>", ["start:<noscript>", "start:<b>", "text:a", "end:</b>", "end:</noscript>"]],
		["an unfinished tag is no text", `a<b title="c>d`, ["text:a", `comment:<b title="c>d`]],
		["unfinished raw text", "<title>a<b>", ["raw:<title>a<b>"]],
	])("%s", (_name, source, expected) => expect(cut(source)).toEqual(expected));

	it("the first of doubled attributes counts, names are lowercase", () => {
		const t = new Tokenizer(`<IMG SRC=a src=b/>`).next()!;
		expect([t.name, t.attrs.get("src"), t.selfClosing]).toEqual(["img", "a", false]);
	});
});

describe("character references", () => {
	it("decodes like a browser and maps back to the source", () => {
		const d = decode("a &amp; b&nbsp;c &#8217;&#x80; AT&T &copy2 &foo; 😀&lt");
		expect(d.text).toBe("a & b\u00a0c ’€ AT&T ©2 &foo; 😀<");
		expect(d.at(d.text.indexOf("c"))).toBe("a &amp; b&nbsp;".length);
		expect(d.opaque.map(([a, b]) => d.text.slice(a, b))).toEqual(["&foo;"]);
	});
});

describe("html", () => {
	it.each([
		["a named anchor stays outside the link after it", `<p><a name="x"></a><a href="/a">Click here</a></p>`, `<p><a name="x"></a><a href="/a">CLICK HERE</a></p>`],
		["a hidden link stays outside the link after it", `<p><span hidden><a href="/h">x</a></span><a href="/a">Click here</a></p>`, `<p><span hidden><a href="/h">x</a></span><a href="/a">CLICK HERE</a></p>`],
		["what is in an empty element stays in it", `<p>Hi <span class="dot"><i></i></span> there</p>`, `<p>HI <span class="dot"><i></i></span> THERE</p>`],
		["a link that ends the one before it is not moved across", `<p><a href="/a">some words<a></a> more</p>`, `<p><a href="/a">SOME WORDS<a></a> MORE</p>`],
		["a reference cut off by a comment is not completed", `<p>fish &am<!---->p; chips</p>`, `<p><!---->FISH &amp;AMP; CHIPS</p>`],
	])("%s", (_name, source, expected) => {
		expect(write(html(source), (s) => s.replace(/(<[^>]*>)|[^<]+/g, (m, marker) => marker ?? m.toUpperCase()))).toBe(expected);
	});

	it("nothing changes when nothing is translated, whatever the markup", () => {
		for (const s of [mails.NEWSLETTER, mails.OUTLOOK, mails.GMAIL_REPLY, mails.PERSIAN, "<b>a</i>b<p>c</b>d", "<td>x <", "a<br>b</p>c<svg><p>d"]) {
			expect(raw(html(s))).toBe(s);
			expect(write(html(s), (t) => t)).toBe(s);
		}
	});

	it("newsletter: shown text only, one segment per block", () => {
		expect(texts(html(mails.NEWSLETTER))).toEqual([
			"Summer sale — up to 50 % off",
			"Dear Anna,<1/> our <2>biggest</2> sale starts <3>today at noon</3> and ends on Sunday.",
			"Shop now",
			"Open the app for free delivery",
			"You get this mail because you signed up. <1>Unsubscribe</1> © 2026",
		]);
	});

	it("newsletter: links, buttons, images, styles and hidden text stay byte for byte", () => {
		const out = write(html(mails.NEWSLETTER), (t) => t.replace(/\p{L}{2,}/gu, "wort"));
		const markup = (s: string) => s.match(/<style[\s\S]*?<\/style>|<[^>]*>/g);
		expect(markup(out)).toEqual(markup(mails.NEWSLETTER));
		expect(out).toContain("Secret preheader for the list");
		expect(out).toContain("<code>SUMMER50</code>");
		expect(out).toContain(`<a href="https://shop.example/go?u=1&amp;t=abc" style="display:inline-block;padding:12px 24px;color:#ffffff"><strong>wort wort</strong></a>`);
	});

	it("Outlook: conditional comments are comments, wrappers are no markers", () => {
		expect(texts(html(mails.OUTLOOK))).toEqual(["Dear team,", "The meeting moves to <1>Friday</1>, room 4 <first floor>.", "Please confirm."]);
		const out = write(html(mails.OUTLOOK), (t) => t.replace("Friday", "Freitag").replace("room", "Raum"));
		expect(out).toContain(`<b><span style="color:red">Freitag</span></b>, Raum 4 &lt;first floor&gt;.`);
		expect(out).toContain("<td>Only in Outlook</td>");
	});

	it.each([
		["the hidden attribute", "<p hidden>zz</p>"],
		["display:none in any spelling", `<div STYLE="color:red; DISPLAY : none !important">zz</div>`],
		["visibility, with a visible child", `<div style="visibility:hidden">zz<p style="visibility:visible">shown text</p></div>`],
		["opacity", `<div style="opacity:0.0">zz</div>`],
		["a class of the mail's own style", "<style>.x{display:none}</style><div class='a x'>zz</div>"],
		["an id with a tag", "<style>div#x{color:red;display:none}</style><div id=x>zz</div>"],
		["an unclosed hidden block ends with its parent", "<div><div hidden>zz<p>zz</div></div>"],
		["translate=no", `<p translate="no">zz</p>`],
		["notranslate", `<p class="notranslate">zz</p>`],
		["textarea and title", "<title>zz</title><textarea>zz</textarea>"],
		["svg text", "<svg><text>zz</text><style>zz</style><title>zz</title></svg>"],
		["template and select", "<template>zz</template><select><option>zz</select>"],
	])("does not translate %s", (_name, s) => {
		expect(texts(html(`${s}<p>shown text</p>`)).join("|")).not.toContain("zz");
		expect(texts(html(`${s}<p>shown text</p>`))).toContain("shown text");
	});

	it.each([
		["display:none only in a media query", "<style>@media (max-width:1px){.x{display:none}}</style><p class=x>word</p>"],
		["a hidden block that phones show", "<style>@media (max-width:600px){.x{display:block!important}}</style><p class=x style='display:none'>word</p>"],
		["max-height:0 without overflow", "<p style='max-height:0'>word</p>"],
		["font-size:0 undone inside", "<div style='font-size:0'><p style='font-size:14px'>word</p></div>"],
		["a hidden paragraph that the next one closes", "<p hidden>zz<p>word"],
	])("does translate %s", (_name, s) => expect(texts(html(s))).toEqual(["word"]));

	it("hidden text inside a sentence is neither sent nor moved out of its element", () => {
		const s = only(`one <span style="display:none">zz <i>zz</i></span>two`);
		expect(s.text).toBe("one two");
		expect(s.render("eins zwei")).toBe(`<span style="display:none">zz <i>zz</i></span>eins zwei`);
	});

	it("addresses, code and lookalikes of markers are markers themselves", () => {
		const s = only(`Mail <a href="mailto:a@b.example">a@b.example</a>, see https://x.example/a_(b). Run <code>npm i</code> not &lt;3&gt; or &foo;`);
		expect(s.text).toBe("Mail <1/>, see <2/>. Run <3/> not <4/> or <5/>");
		expect(s.render("Oder <5/> nicht <4/>: <3/>, <2/> <1/>")).toBe(`Oder &foo; nicht &lt;3&gt;: <code>npm i</code>, https://x.example/a_(b) <a href="mailto:a@b.example">a@b.example</a>`);
	});

	it("wrapping the whole text or splitting blocks does not change what is asked", () => {
		for (const s of ["<p>Hello world</p>", "<div><b><span>Hello\n   world</span></b></div>", "<td><img src=x>&nbsp;Hello&nbsp;world<br></td>", "<u></u>Hello<!-- x --> world"]) expect(texts(html(s)), s).toEqual(["Hello world"]);
		expect(texts(html("Hi there<br><br>new part<br>next line"))).toEqual(["Hi there", "new part<1/>next line"]);
	});

	it("an element that spans blocks separates instead of becoming a marker", () => {
		const s = "before <b>bold<p>inside</p>after</b> end";
		expect(texts(html(s))).toEqual(["before", "bold", "inside", "after", "end"]);
		expect(write(html(s), (t) => t.toUpperCase())).toBe("BEFORE <b>BOLD<p>INSIDE</p>AFTER</b> END");
	});

	it("text in <pre> keeps its lines", () => {
		const s = "<pre>first line\nsecond line\n\nnew part</pre>";
		expect(texts(html(s))).toEqual(["first line<1/>second line", "new part"]);
		expect(write(html(s), (t) => t.replace("line", "Zeile"))).toBe("<pre>first Zeile\nsecond line\n\nnew part</pre>");
	});

	it("sets the direction only where it changes", () => {
		const out = write(html(mails.PERSIAN), (t) => (t.includes("<1>") && t.includes("!") ? "Please see the <1>address</1>!" : t));
		expect(out).toContain(`<p><span dir="ltr">Please see the <a href="https://map.example/?q=1&amp;z=2">address</a>!</span></p>`);
		expect(only("<p>Hello world.</p>").render("سلام دنیا.")).toBe(`<p><span dir="rtl">سلام دنیا.</span></p>`.slice(3, -4));
		expect(only("<p>Hello world.</p>").render("Hallo Welt.")).toBe("Hallo Welt.");
	});

	it("very long blocks are cut at sentence ends and put together again", () => {
		const sentence = "This is one of very many sentences &amp; it is <b>important</b>. ";
		const s = `<p>${sentence.repeat(300)}</p>`;
		const parts = html(s);
		expect(texts(parts).length).toBeGreaterThan(3);
		for (const t of texts(parts)) {
			expect(t.length).toBeLessThan(3_100);
			expect(t).toMatch(/^This .*\.$/);
		}
		expect(raw(parts)).toBe(s);
		expect(write(parts, (t) => t.replaceAll("many", "viele"))).toBe(s.replaceAll("many", "viele"));
		const wall = "字".repeat(7_000);
		expect(texts(html(wall)).join("")).toBe(wall);
	});

	it("stays fast on hostile input", () => {
		const start = Date.now();
		for (const s of ["<b>", "<div hidden>", "<!--", "<a b='", "&nbsp;", " ", "<p><b>", "</b>", "<svg>", "<style>a{}", "a@", "<1", "<table><td>", "&amp"]) {
			const big = s.repeat(Math.ceil(300_000 / s.length));
			expect(raw(html(big)).length).toBe(big.length);
			expect(raw(text(big)).length).toBe(big.length);
		}
		html(`<style>${".a{display:none}".repeat(20_000)}</style>${"<p class=a>x</p>".repeat(20_000)}`);
		expect(Date.now() - start).toBeLessThan(20_000);
	});
});

describe("markers", () => {
	const source = "a <1>b <2/></1> <3>c</3>";
	it.each(["a <1>b <2/></1> <3>c</3>", "<3>c</3> <1><2/> b</1> a"])("accepts moved markers: %s", (a) => expect(sameMarkers(source, a)).toBe(true));
	it.each([
		["missing", "a <1>b <2/></1> c"],
		["doubled", "a <1>b <2/><2/></1> <3>c</3>"],
		["badly nested", "a <1>b <2/><3></1>c</3>"],
		["never closed", "a <1>b <2/></1> <3>c"],
		["invented", "a <1>b <2/></1> <3>c</3> <4/>"],
		["out of its parent", "a <1>b</1> <2/> <3>c</3>"],
		["emptied", "a <1>b <2/></1> <3></3> c"],
		["another kind", "a <1/>b <2/> <3>c</3>"],
	])("refuses %s markers", (_name, a) => expect(sameMarkers(source, a)).toBe(false));
});

describe("escaping", () => {
	it("the answer can only add words", () => {
		const s = only(`<p>Click <a href="https://a.example">here</a></p>`);
		expect(s.render(`<script>alert(1)</script> <1>"onclick=x</1> <img src=x onerror=y>&lt;b&gt;`)).toBe(
			`&lt;script&gt;alert(1)&lt;/script&gt; <a href="https://a.example">&quot;onclick=x</a> &lt;img src=x onerror=y&gt;&amp;lt;b&amp;gt;`,
		);
	});
	it("takes out direction overrides and control characters", () => {
		expect(only("<p>Hello</p>").render("Ha\u202el\u0000l\u2066o")).toBe("Hallo");
	});
	it("markup with changed markers is refused: the original stays", () => {
		const s = only("<p>Click <b>here</b> now</p>");
		for (const bad of ["Klick hier", "<1>x</1><1>y</1>", "<2/>", "<1>x", "</1>x<1>"]) expect(s.render(bad)).toBe("Click <b>here</b> now");
	});
});

describe("plain text", () => {
	it("a quoted paragraph is the same text as the original, however deep", () => {
		const original = texts(text(mails.TEXT_ORIGINAL));
		expect(original).toEqual([
			"Hello Maria,",
			"the new contract is attached, please sign it on the page we talked about last week before Friday. If anything is unclear, write to <1/> or call me.",
			"Needed from you:<1/>- the signed contract<2/>- your tax number",
			"Tom Becker<1/>Head of Sales",
		]);
		const reply = texts(text(mails.TEXT_REPLY));
		expect(reply).toEqual(["Thanks Tom, I will sign it tomorrow.", "On Mon, Dec 21, 2026 at 10:15 AM Tom Becker <1/> wrote:", ...original]);
		expect(texts(text(mails.TEXT_SECOND_REPLY)).slice(2)).toEqual(reply);
	});

	it("quote marks, line ends and the signature line are put back", () => {
		for (const s of [mails.TEXT_ORIGINAL, mails.TEXT_REPLY, mails.TEXT_SECOND_REPLY, "a b\r\n\r\n> c d\r\n", "", "\n\n", "> > x y\n>\n"]) expect(raw(text(s)).replace(/\r/g, "")).toBe(s.replace(/\r/g, ""));
		const out = write(text(mails.TEXT_REPLY), (t) => t.replace("Needed from you", "Wir brauchen").replace("Head", "Chef"));
		expect(out).toContain("\n> Wir brauchen:\n> - the signed contract\n> - your tax number\n>\n> --\n> Tom Becker\n> Chef of Sales\n".replace("> --\n", "> -- \n"));
	});

	it("the attribution is its own text, also without a blank line before it", () => {
		expect(texts(text("Fine with me.\nOn Mon, Jan 5, 2026 Bob wrote:\n> Is it ok?"))).toEqual(["Fine with me.", "On Mon, Jan 5, 2026 Bob wrote:", "Is it ok?"]);
	});

	it("is not HTML: nothing is escaped", () => {
		const [part] = text("Tom & Anna say 1 < 2").filter((p) => typeof p !== "string");
		expect(part.render("Tom & Anna <b>sagen</b>")).toBe("Tom & Anna <b>sagen</b>");
	});

	it("a paragraph is the same text in HTML and in plain text", () => {
		expect(texts(html("<p>Dear Anna,<br>see you &amp; Tom at https://x.example/1</p>"))).toEqual(texts(text("Dear Anna,\nsee you & Tom at https://x.example/1")));
	});
});

describe("hostile mail", () => {
	const rep = (s: string, n = 300_000) => s.repeat(Math.ceil(n / s.length));

	// Each of these took from seconds to many minutes when one step looked at everything before it again.
	it.each([
		["punctuation after a long address", `http://${rep(")")}`],
		["end tags that match nothing, deep inside a picture", `<svg>${rep("<g>")}${rep("</y>")}`],
		["a sentence with very many comments", rep("<!--x-->ab ")],
		["elements that match very many style rules", `<style>${rep(".a{display:block}", 40_000)}</style>${rep('<p class="a a b c">ab</p>')}`],
		["very many elements that never end", rep("<span>a ", 800_000)],
		["very many formatting elements", rep("<b><i>ab ", 800_000)],
	])("%s", { timeout: 4_000 }, (_name, source) => {
		expect(raw(html(source)).length).toBe(source.length); // comments inside a cut-up sentence move to its start
	});

	it("reading stops after a limit and leaves the rest as it is", () => {
		const source = rep("<p>some words</p>", 900_000);
		const pieces = readHtml(source);
		expect(pieces.at(-1)).toMatchObject({ type: "cut", rest: true });
		expect(pieces.length).toBeLessThanOrEqual(100_001);
		expect(raw(segments(pieces, { html: true })) === source).toBe(true);
		const long = rep("some words\n\n", 700_000);
		expect(readText(long).at(-1)).toMatchObject({ type: "cut", rest: true });
		expect(raw(text(long)) === long).toBe(true);
	});
});
