// The editor's text: what is on the page and what is kept are the same, whatever the browser made of it.
import { beforeAll, describe, expect, it } from "vitest";
import { script } from "../../../../packages/web-ui/src/client";

let readText, showText, linkOf, listed;
beforeAll(async () => {
	globalThis.coco = new Function(`${script}; return coco;`)();
	({ readText, showText, linkOf, listed } = await import("../../public/editor.js"));
});
const read = (html) => {
	const box = document.createElement("div");
	box.innerHTML = html;
	return readText(box);
};

describe("the text of the editor", () => {
	it("comes back as it was shown", () => {
		const text = "Hi there\n\n• a link\n\ufffc end\n";
		const marks = [{ type: "bold", start: 0, end: 5 }, { type: "italic", start: 3, end: 8 }, { type: "link", start: 12, end: 18, href: "https://x.test/" }, { type: "image", start: 19, end: 20, file: "pic", width: 9 }, { type: "large", start: 21, end: 24 }];
		const box = document.createElement("div");
		box.append(...showText(text, marks, (id) => `/${id}`));
		expect(readText(box)).toEqual({ text, marks });
	});

	it("is read however the browser splits its lines", () => {
		for (const html of ["a<div>b</div><div><br></div><div>c</div>", "<div>a</div><div>b</div><div><br></div><div>c</div>", "a<br>b<br><br>c<br>", "<p>a</p><p>b<br></p><div><div><br></div></div><p>c</p>"]) expect(read(html).text).toBe("a\nb\n\nc");
		expect(read("<div><br></div><div>b</div>").text).toBe("\nb");
	});

	it("takes nothing along but words and what is known", () => {
		expect(read('<span style="x">a</span><script>b</script><a href="javascript:x">c</a><img src="https://t.test/x.png"><b>d</b><strong>e</strong>')).toEqual({ text: "abcde", marks: [{ type: "bold", start: 3, end: 5 }] });
	});
});

it("a typed link is completed, and one that could run isn't taken", () => {
	expect(["example.com/a", "http://x.test", "me@x.test", "tel:+1", "localhost", "javascript:alert(1)", "a b.test", ""].map(linkOf)).toEqual(["https://example.com/a", "http://x.test", "mailto:me@x.test", "tel:+1", null, null, null, null]);
});

it("lines become a list, another kind of list, and lines again, with their formatting", () => {
	const bold = [{ type: "bold", start: 2, end: 3 }];
	const bullets = listed("a\nb\nc", bold, 0, 3, false);
	expect(bullets).toEqual({ text: "• a\n• b\nc", marks: [{ type: "bold", start: 6, end: 7 }], end: 7 });
	const numbers = listed(bullets.text, bullets.marks, 0, 7, true);
	expect(numbers).toEqual({ text: "1. a\n2. b\nc", marks: [{ type: "bold", start: 8, end: 9 }], end: 9 });
	expect(listed(numbers.text, numbers.marks, 0, 9, true)).toEqual({ text: "a\nb\nc", marks: bold, end: 3 });
	expect(listed("", [], 0, 0, false)).toEqual({ text: "• ", marks: [], end: 2 });
});
