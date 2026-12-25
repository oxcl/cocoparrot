// Formatted mail: marks on plain text become HTML, and nothing else does.
import { describe, expect, it } from "vitest";
import { parseMessage } from "../src/imap/mime";
import { buildMime } from "../src/mime";
import { cidOf, IMAGE, marksOf, outgoing, quoteOf } from "../src/rich";

const PHOTO = { id: "pic", name: 'a "b".png', type: "image/png" };
const body = (text: string, marks: object[], files = [PHOTO]) => outgoing(text, marksOf(marks, text, files), files).html?.replace(/^.*<body>|<\/body>.*$/g, "");

describe("formatted text", () => {
	it("stays plain text when nothing is marked", () => expect(outgoing("• a <b>", [], [])).toEqual({ text: "• a <b>", inline: new Set() }));

	it("nests what overlaps, and escapes what was written", () => {
		expect(body("a<b>c", [{ type: "bold", start: 0, end: 3 }, { type: "italic", start: 2, end: 5 }]))
			.toBe('<div dir="auto"><b>a&lt;</b><i><b>b</b></i><i>&gt;c</i></div>');
	});

	it("makes real lists and quotes, also inside each other, and keeps empty lines", () => {
		expect(body("Hi\n\n• one\n• two\n3. three\n> > deep\n> up", [{ type: "bold", start: 6, end: 9 }])).toBe(
			'<div dir="auto">Hi</div><div dir="auto"><br></div><ul><li dir="auto"><b>one</b></li><li dir="auto">two</li></ul><ol start="3"><li dir="auto">three</li></ol>'
			+ '<blockquote style="margin:0 0 0 .8ex;border-left:1px solid #ccc;padding-left:1ex"><blockquote style="margin:0 0 0 .8ex;border-left:1px solid #ccc;padding-left:1ex"><div dir="auto">deep</div></blockquote><div dir="auto">up</div></blockquote>');
	});

	it("takes no mark that is out of place, and no link that could run", () => {
		const bad = [{ type: "script", start: 0, end: 1 }, { type: "constructor", start: 0, end: 1 }, { type: "bold", start: 2, end: 1 }, { type: "bold", start: 0, end: 99 }, { type: "bold", start: "0", end: 1 }, null,
			{ type: "link", start: 0, end: 1, href: "javascript:alert(1)" }, { type: "link", start: 0, end: 1, href: "https://x.test/ onclick" }, { type: "image", start: 0, end: 1, file: "pic", width: 1 }, { type: "image", start: 4, end: 5, file: "other", width: 1 }];
		expect(marksOf(bad, `text${IMAGE}`, [PHOTO])).toEqual([]);
		expect(marksOf("no", "text", [])).toEqual([]);
		expect(body("x", [{ type: "link", start: 0, end: 1, href: 'https://x.test/"><script>' }])).toBe('<div dir="auto"><a href="https://x.test/&quot;&gt;&lt;script&gt;">x</a></div>');
	});

	it("puts what is answered under it as a quote, and what is forwarded as it is", () => {
		const reply = quoteOf({ kind: "reply", name: "Ann", head: "On Monday, Ann wrote:", text: `Hi${IMAGE}\n\n> old` })!;
		const out = outgoing("Yes", [], [], reply);
		expect(out.text).toBe("Yes\n\nOn Monday, Ann wrote:\n> Hi\n>\n> > old");
		expect(out.html).toMatch(/Ann wrote:<\/div><blockquote[^>]*><div dir="auto">Hi<\/div><div dir="auto"><br><\/div><blockquote[^>]*><div dir="auto">old<\/div><\/blockquote><\/blockquote>/);
		expect(outgoing("See", [], [], { ...reply, kind: "forward", head: "From: Ann", text: "Hi" }).text).toBe("See\n\n---------- Forwarded message ----------\nFrom: Ann\n\nHi");
		expect([null, "x", {}, { kind: "other", text: "x" }, { kind: "reply" }].map(quoteOf)).toEqual([null, null, null, null, null]);
	});

	it("says in the plain text where a link goes and which image was there", () => {
		const text = `See here or x.test ${IMAGE}`;
		expect(outgoing(text, marksOf([{ type: "link", start: 4, end: 8, href: "https://a.test/b" }, { type: "link", start: 12, end: 18, href: "https://x.test/" }, { type: "image", start: 19, end: 20, file: "pic", width: 900 }], text, [PHOTO]), [PHOTO]).text)
			.toBe('See here (https://a.test/b) or x.test [a "b".png]');
	});
});

it("a message carries the text, the HTML, the images in it and the files beside it", () => {
	const text = `Look ${IMAGE}`, marks = marksOf([{ type: "image", start: 5, end: 6, file: "pic", width: 2000 }], text, [PHOTO]), out = outgoing(text, marks, [PHOTO]);
	const raw = buildMime({ from: "a@b.test", to: "c@d.test", subject: "s", text: out.text, html: out.html, attachments: [{ filename: "p.png", mimeType: "image/png", data: "AAAA", cid: cidOf("pic") }, { filename: "f.pdf", mimeType: "application/pdf", data: "BBBB" }] });
	const m = parseMessage(new TextEncoder().encode(raw));
	expect(m.text).toBe('Look [a "b".png]');
	expect(m.html).toContain(`<img src="cid:${cidOf("pic")}" alt="a &quot;b&quot;.png" width="600"`);
	expect(m.inline).toMatchObject([{ cid: cidOf("pic"), mimeType: "image/png" }]);
	expect(m.attachments.map((a) => a.filename)).toContain("f.pdf");
	expect(raw.indexOf("multipart/mixed")).toBeLessThan(raw.indexOf("multipart/alternative"));
	expect(raw.indexOf("multipart/alternative")).toBeLessThan(raw.indexOf("multipart/related"));
});
