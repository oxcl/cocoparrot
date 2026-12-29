// translateDocument against a fake model: what is sent, how often, what it costs and what comes back.
import { env } from "cloudflare:test";
import { isAiError, type TranslateDocumentRequest } from "@coco/ai-sdk";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MARKER } from "../src/markers";
import { translate, translateDocument } from "../src/translate";
import * as mails from "./fixtures/mails";
import { answering, completion, model, quoted, sentTexts, useModel } from "./model";

useModel();
let userId = 50_000;
beforeEach(async () => {
	userId++;
	vi.spyOn(console, "error").mockImplementation(() => {});
	await env.DB.prepare("DELETE FROM ai_translations").run();
});

const doc = (body: Partial<TranslateDocumentRequest>) => translateDocument(env, { userId, target: "en", ...body });
const ok = async (body: Partial<TranslateDocumentRequest>) => {
	const r = await doc(body);
	if (isAiError(r)) throw new Error(`unexpected ${r.error}`);
	return r;
};
const size = (texts: string[]) => texts.reduce((n, t) => n + t.length, 0);

describe("whole mails", () => {
	it("a newsletter with its subject is one call and keeps its markup", async () => {
		const r = await ok({ subject: "Summer sale!", html: mails.NEWSLETTER });
		expect(model.calls()).toBe(1);
		expect(r).toMatchObject({ target: "en", from: "hy", subject: "«Summer sale!»", truncated: false });
		expect(r.html!.replace(/[«»]/g, "").replace("&mdash;", "—").replace("50&nbsp;%", "50 %").replace("&copy;", "©").replace(/<br>\s+our/, "<br> our")).toBe(
			mails.NEWSLETTER.replace("&mdash;", "—").replace("50&nbsp;%", "50 %").replace("&copy;", "©").replace(/<br>\s+our/, "<br> our"),
		);
		expect(JSON.stringify(model.texts())).not.toMatch(/https?:|Secret|SUMMER50|preview|desktop|<br|style/);
		expect(r).not.toHaveProperty("text");
	});

	it("plain text, only a subject, nothing to translate", async () => {
		expect(await ok({ text: "Hello Bob,\n\n> old words\n" })).toEqual({ target: "en", from: "hy", text: "«Hello Bob,»\n\n> «old words»\n", truncated: false });
		expect(await ok({ subject: "Hello" })).toEqual({ target: "en", from: "hy", subject: "«Hello»", truncated: false });
		model.fetch.mockClear();
		const nothing = `<p>12:30</p><img src="https://a.example/b"><p>https://a.example/c</p>`;
		expect(await ok({ html: nothing, target: "pt-BR" })).toEqual({ target: "pt-BR", from: "pt", html: nothing, truncated: false });
		expect(await ok({ subject: "", text: "" })).toEqual({ target: "en", from: "en", subject: "", text: "", truncated: false });
		expect(model.calls()).toBe(0);
	});

	it("Persian to English gets its direction, a text already in the target stays byte for byte", async () => {
		model.fetch.mockImplementation(answering((t) => (t.includes("آنا") ? "Hello Anna, we meet <1>tomorrow at 10</1>." : "Please see the <1>address</1>!"), "fa"));
		const r = await ok({ html: mails.PERSIAN });
		expect(r.from).toBe("fa");
		expect(r.html).toBe(
			`<div dir="rtl" style="font-family:Tahoma"><p><span dir="ltr">Hello Anna, we meet <b>tomorrow at 10</b>.</span></p><p><span dir="ltr">Please see the <a href="https://map.example/?q=1&amp;z=2">address</a>!</span></p></div>`,
		);
		model.fetch.mockImplementation(answering((t) => t, "en"));
		expect(await ok({ html: mails.OUTLOOK })).toMatchObject({ from: "en", html: mails.OUTLOOK });
	});

	it("`from` is the language of most letters that were translated", async () => {
		model.fetch.mockImplementation(async (_u, init) =>
			completion(JSON.stringify(sentTexts(init).map(({ i, text }) => ({ i, text: `${text}.`, from: /long/.test(text) ? "de" : /footer/.test(text) ? "en" : "fr" })))),
		);
		const footer = "an English footer that is by far more text than all the rest of this mail together, as they are";
		expect((await ok({ html: `<p>un</p><p>a long German one</p><p>deux</p><p>${footer}</p>` })).from).toBe("de");
	});
});

describe("quotes and signatures come from the cache", () => {
	it("a Gmail reply to a translated mail pays only for what is new", async () => {
		await ok({ html: mails.ORIGINAL });
		model.fetch.mockClear();
		const r = await ok({ html: mails.GMAIL_REPLY });
		expect(model.calls()).toBe(1);
		expect(model.texts()).toEqual(["Thanks Tom, I will sign it tomorrow.", "On Mon, Dec 21, 2026 at 10:15 AM Tom Becker <1/> wrote:"]);
		expect(r.html).toContain(`«the <b>new contract</b> is attached, please sign it <a href="https://sign.example/doc/42">on this page</a> before Friday.»`);
		expect(r.html).toContain("«Tom Becker<br>Head of Sales»");
	});

	it("the same through three plain text mails", async () => {
		await ok({ text: mails.TEXT_ORIGINAL });
		model.fetch.mockClear();
		await ok({ text: mails.TEXT_REPLY });
		expect(model.texts()).toEqual(["Thanks Tom, I will sign it tomorrow.", "On Mon, Dec 21, 2026 at 10:15 AM Tom Becker <1/> wrote:"]);
		model.fetch.mockClear();
		const r = await ok({ text: mails.TEXT_SECOND_REPLY });
		expect(model.texts()).toEqual(["Great, see you on Friday.", "On Tue, Dec 22, 2026 at 9:01 AM Maria <1/> wrote:"]);
		expect(r.text).toContain("\n>> «Needed from you:\n>> - the signed contract\n>> - your tax number»\n");
	});

	it("shares the cache with translate and between HTML and plain text, and asks repeated texts once", async () => {
		const words = "The very same words";
		await translate(env, { userId, target: "en", texts: [words] });
		expect((await ok({ html: `<p>${words}</p><p><b>${words}</b></p>` })).html).toBe(`<p>«${words}»</p><p><b>«${words}»</b></p>`);
		await ok({ text: `> ${words}` });
		expect(model.calls()).toBe(1);
		await ok({ html: "<p>twice here</p><td>twice here</td>" });
		expect(model.texts()).toEqual([words, "twice here"]);
	});

	it("opening the same mail again costs nothing; fresh asks for all of it and replaces what is stored", async () => {
		await ok({ subject: "Sale", html: mails.NEWSLETTER });
		const texts = model.texts();
		await ok({ subject: "Sale", html: mails.NEWSLETTER });
		expect(model.calls()).toBe(1);
		model.fetch.mockClear();
		model.fetch.mockImplementation(answering((t) => `new ${t}`));
		await ok({ subject: "Sale", html: mails.NEWSLETTER, fresh: true });
		expect(model.texts()).toEqual(texts);
		expect((await ok({ subject: "Sale" })).subject).toBe("new Sale");
		expect(model.calls()).toBe(1);
	});
});

describe("long mails", () => {
	it("100 000 characters: translated up to the limit in few calls, the rest unchanged and reported", async () => {
		const html = mails.longHtml(100_000);
		const r = await ok({ html });
		expect(r.truncated).toBe(true);
		expect(size(model.texts())).toBeGreaterThan(59_000);
		expect(size(model.texts())).toBeLessThanOrEqual(60_000);
		expect(model.texts().length).toBeGreaterThan(300);
		expect(model.calls()).toBeLessThanOrEqual(5);
		for (const [, init] of model.fetch.mock.calls) {
			const { max_tokens } = JSON.parse(init!.body as string);
			expect(max_tokens).toBeLessThanOrEqual(16_000);
			expect(max_tokens).toBeGreaterThan(size(sentTexts(init).map((t) => t.text)) / 2);
		}
		expect(r.html!.replace(/[«»]/g, "")).toBe(html);
		expect(r.html!.slice(-200)).toBe(html.slice(-200));
	});

	it("many tiny pieces stop at the segment limit", async () => {
		const r = await ok({ html: `<ul>${Array.from({ length: 2_000 }, (_, i) => `<li>item ${i}</li>`).join("")}</ul>` });
		expect(r.truncated).toBe(true);
		expect(model.texts()).toHaveLength(1_500);
		expect(r.html).toContain("<li>«item 1499»</li><li>item 1500</li>");
	});
});

describe("answers that are not usable", () => {
	it("lost markers: the words are asked once more on their own, all segments in one call, and the result is cached", async () => {
		model.fetch.mockImplementation(answering((t) => (/<\d/.test(t) ? `lost ${t.replace(MARKER, "")}` : t.toUpperCase())));
		const html = `<p>Click <a href="https://a.example">here now</a> please</p><p>Good <b>morning</b></p><p>plain words</p>`;
		const r = await ok({ html });
		expect(r.html).toBe(`<p>CLICK <a href="https://a.example">HERE NOW</a> PLEASE</p><p>GOOD <b>MORNING</b></p><p>PLAIN WORDS</p>`);
		expect(model.calls()).toBe(2);
		expect(sentTexts(model.fetch.mock.calls[1][1]).map((t) => t.text)).toEqual(["Click", "here now", "please", "Good", "morning"]);
		await ok({ html });
		expect(model.calls()).toBe(2);
	});

	it("a segment without any usable answer stays as it was, is not cached and not charged", async () => {
		model.fetch.mockImplementation(answering((t) => (t.includes("bad") ? "<9/>" : quoted(t))));
		const r = await ok({ html: "<p>bad one</p><p>good one</p>" });
		expect(r.html).toBe("<p>bad one</p><p>«good one»</p>");
		model.fetch.mockImplementation(answering(quoted));
		expect((await ok({ html: "<p>bad one</p>" })).html).toBe("<p>«bad one»</p>");
	});

	it("a document without any usable answer is an error", async () => {
		model.fetch.mockImplementation(answering(() => " "));
		expect(await doc({ html: "<p>one text</p>" })).toMatchObject({ error: "ai_unavailable", status: 502 });
	});

	it("whatever the model writes, no markup of its own gets into the mail", async () => {
		const attacks = [
			`<script>alert(1)</script>`,
			`<img src=x onerror=alert(1)>`,
			`</p></body><iframe src=//evil>`,
			`" onmouseover="x`,
			`<1 onclick=x>a</1>`,
			`<!-- --><style>*{display:none}</style>`,
			`&lt;script&gt;`,
			`<1><script></1>`,
			`<2/><a href="https://evil.example">click</a>`,
		];
		const html = "<div><p>one plain text</p><p>with <b>bold</b> words</p></div>";
		const tags = (s: string) => s.match(/<[^>]*>/g);
		for (const attack of attacks) {
			for (const answer of [() => attack, (t: string) => t.replace(/\p{L}+/gu, attack), (t: string) => t + attack]) {
				await env.DB.prepare("DELETE FROM ai_translations").run();
				model.fetch.mockImplementation(answering(answer));
				const r = await doc({ html });
				if (isAiError(r)) continue;
				expect(tags(r.html!), attack).toEqual(tags(html));
			}
		}
	});

	it("a poisoned cache entry cannot do it either", async () => {
		await ok({ html: "<p>with <b>bold</b> words</p>" });
		await env.DB.prepare("UPDATE ai_translations SET text='<1><script>x</script></1><7/>'").run();
		expect((await ok({ html: "<p>with <b>bold</b> words</p>" })).html).toBe("<p>«with <b>bold</b> words»</p>");
	});
});

describe("failures", () => {
	it("after a call that failed, a retry pays only for the rest", async () => {
		const html = mails.longHtml(50_000);
		let n = 0;
		model.fetch.mockImplementation(async (url, init) => (++n === 2 || n > 3 ? new Response("", { status: 500 }) : answering(quoted)(url, init)));
		expect(await doc({ html })).toMatchObject({ error: "ai_unavailable" });
		model.fetch.mockClear();
		model.fetch.mockImplementation(answering(quoted));
		expect((await ok({ html })).truncated).toBe(false);
		expect(size(model.texts())).toBeLessThan(40_000);
	});

	it("rejects bad input", async () => {
		for (const bad of [{}, { html: "a", text: "b" }, { html: 5 as never }, { subject: null as never }, { text: "a", target: "English" }]) expect(await doc(bad), JSON.stringify(bad)).toMatchObject({ error: "invalid_request", status: 400 });
		for (const big of [{ subject: "x".repeat(8_001) }, { html: " ".repeat(8 * 1024 * 1024 + 1) }]) expect(await doc(big)).toMatchObject({ error: "too_large", status: 413 });
		expect(model.calls()).toBe(0);
	});
});

it("a mail with big inline pictures is no problem", async () => {
	const picture = `<img src="data:image/png;base64,${"A".repeat(3_000_000)}">`;
	expect((await ok({ html: `<p>look at ${picture} this</p>` })).html).toBe(`<p>«look at ${picture} this»</p>`);
	expect(model.texts()).toEqual(["look at <1/> this"]);
});
