// web/translate.js without a page: detection (the fixtures shared with Kotlin), rules, and what the bar goes through.
// The routes are tested in the product workers.
import { describe, expect, it, vi } from "vitest";
import fixtures from "../fixtures/languages.json";
import { decide, detect, documentLanguage, DocumentTranslation, dominant, languageName, TranslateClient, TranslationPrefs } from "../web/translate.js";

const HY = "Բարև Աննա, ինչպես ես? Վաղը կհանդիպենք։";
const ANNA = "mail:anna@example.com";

const storage = (initial?: string) => {
	const items = new Map(initial === undefined ? [] : [["translation", initial]]);
	return { getItem: (k: string) => items.get(k) ?? null, setItem: (k: string, v: string) => void items.set(k, v) };
};

/** A bar's state with a server that answers when told to. */
function setup({ prefs = new TranslationPrefs(storage(), "en"), doc = { subject: "Բարև", text: HY } as Record<string, string> } = {}) {
	const waiting: { body: any; answer: (over?: object) => Promise<void>; fail: (message: string) => Promise<void> }[] = [];
	const settle = () => new Promise<void>((r) => setTimeout(r));
	const client = new TranslateClient(
		(body: any) =>
			new Promise((ok, no) =>
				waiting.push({
					body,
					answer: (over = {}) => (ok({ target: body.target, from: "hy", subject: "Hello", ...(body.html ? { html: body.html } : { text: "Hello Anna" }), truncated: false, ...over }), settle()),
					fail: (message) => (no(new Error(message)), settle()),
				}),
			),
	);
	const start = () => new DocumentTranslation({ client, prefs, contact: ANNA });
	return { prefs, client, doc, waiting, start, t: start() };
}

describe("language detection, the fixtures shared with Kotlin", () => {
	for (const { text, lang } of fixtures.detect) it(`${lang}: ${text}`, () => expect(detect(text)).toBe(lang));
	for (const { texts, lang } of fixtures.dominant) it(`most of ${JSON.stringify(texts)}: ${lang}`, () => expect(dominant(texts)).toBe(lang));
});

describe("documentLanguage", () => {
	it("is the writer's, not the quoted mail's", () => {
		expect(documentLanguage({ text: `Բարև Աննա\n> ${"Hello, are you coming to the party with us? ".repeat(5)}` })).toBe("hy");
	});
	it("is the whole mail's when the writer's part doesn't tell", () => {
		expect(documentLanguage({ subject: "Re:", text: `ok\n\n> ${HY}` })).toBe("hy");
	});
	it("is the writer's, not the one of \"… wrote:\" above the quote", () => {
		expect(documentLanguage({ text: `Շատ լավ\n\nOn Monday, 21 December 2026, Anna Alexandra Smith wrote:\n\n> Hello, are you coming to the party with us?` })).toBe("hy");
	});
	it("may be unknown", () => {
		expect(documentLanguage({ subject: null, text: null })).toBeNull();
	});
});

it("names languages in English", () => {
	expect(["hy", "fa", "not a code"].map(languageName)).toEqual(["Armenian", "Persian", "not a code"]);
});

describe("decide", () => {
	const base = { offer: true, target: "en", languages: {}, contacts: {} };
	it("asks, unless it's the target or offering is off", () => {
		expect(decide(base, "hy", ANNA)).toBe("offer");
		expect(decide(base, "en", ANNA)).toBe("hidden");
		expect(decide({ ...base, offer: false }, "hy", ANNA)).toBe("hidden");
	});
	it("follows the contact's rule before the language's", () => {
		expect(decide({ ...base, languages: { hy: "Always" }, contacts: { [ANNA]: "Never" } }, "hy", ANNA)).toBe("hidden");
		expect(decide({ ...base, languages: { hy: "Never" }, contacts: { [ANNA]: "Always" } }, "hy", ANNA)).toBe("auto");
		expect(decide({ ...base, offer: false, languages: { hy: "Always" } }, "hy", ANNA)).toBe("auto");
		expect(decide({ ...base, contacts: { [ANNA]: "Always" } }, null, ANNA)).toBe("auto");
		expect(decide(base, null, ANNA)).toBe("hidden");
		expect(decide({ ...base, languages: { hy: "Always" } }, "hy", null)).toBe("auto");
		expect(decide({ ...base, target: "hy", contacts: { [ANNA]: "Always" } }, "hy", ANNA)).toBe("hidden");
	});
});

describe("TranslationPrefs", () => {
	it("keeps the settings and tells subscribers", () => {
		const s = storage(), prefs = new TranslationPrefs(s, "en"), heard = vi.fn();
		prefs.subscribe(heard);
		prefs.setOffer(false);
		prefs.setTarget("fa");
		prefs.setRule("languages", "hy", "Always");
		prefs.setRule("contacts", ANNA, "Never");
		prefs.setRule("languages", "hy", null);
		expect(heard).toHaveBeenCalledTimes(6);
		expect(new TranslationPrefs(s, "en").settings).toEqual({ offer: false, target: "fa", languages: {}, contacts: { [ANNA]: "Never" } });
	});
	it("doesn't lose a rule another tab added", () => {
		const s = storage(), here = new TranslationPrefs(s, "en"), there = new TranslationPrefs(s, "en");
		there.setRule("languages", "hy", "Always");
		here.setRule("languages", "ru", "Never");
		expect(here.settings.languages).toEqual({ hy: "Always", ru: "Never" });
	});
	it("starts over when what is stored can't be read", () => {
		for (const stored of ["{broken", "null", '"x"', "5", "[]", '{"offer":"no","target":5,"languages":null,"contacts":"x"}', '{"target":"<b>","languages":["Always"],"contacts":{"mail:a@b.c":"Sometimes"}}']) {
			const { settings } = new TranslationPrefs(storage(stored), "en");
			expect(settings, stored).toMatchObject({ offer: true, target: "en", contacts: {} });
			expect(decide(settings, "hy", ANNA), stored).toBe("offer");
		}
	});
	it("keeps what makes sense of it", () => {
		expect(new TranslationPrefs(storage('{"target":"pt-BR","languages":{"hy":"Always","ru":1},"contacts":null}'), "en").settings).toEqual({ offer: true, target: "pt-BR", languages: { hy: "Always" }, contacts: {} });
	});
	it("a choice holds on this page when the browser can't store it", () => {
		const full = { getItem: () => null, setItem: () => { throw new Error("QuotaExceededError"); } };
		const { t, prefs, doc } = setup({ prefs: new TranslationPrefs(full, "en") });
		t.open(doc);
		t.setRule("languages", "Never");
		expect([t.phase, prefs.settings.languages]).toEqual(["idle", { hy: "Never" }]);
	});
});

describe("DocumentTranslation", () => {
	it("offers, translates, and switches back and forth without asking again", async () => {
		const { t, doc, waiting } = setup();
		t.open(doc);
		expect([t.phase, t.language, t.answer]).toEqual(["offer", "hy", null]);
		t.translate();
		expect([t.phase, t.busy]).toEqual(["working", true]);
		expect(waiting[0].body).toEqual({ target: "en", subject: "Բարև", text: HY });
		await waiting[0].answer();
		expect([t.phase, t.busy, t.answer?.text]).toEqual(["translated", false, "Hello Anna"]);
		t.showOriginal();
		expect([t.phase, t.answer]).toEqual(["offer", null]);
		t.translate();
		expect([t.phase, t.answer?.text]).toEqual(["translated", "Hello Anna"]); // at once
		expect(waiting).toHaveLength(1);
	});

	it("a mail opened again is not asked for again", async () => {
		const { t, start, doc, waiting } = setup();
		t.open(doc);
		t.translate();
		await waiting[0].answer();
		const again = start();
		again.open(doc);
		again.translate();
		expect(again.phase).toBe("translated");
		expect(waiting).toHaveLength(1);
	});

	it("says nothing for the target language or an unknown one", () => {
		for (const text of ["Hello, are you coming to the party with us?", "ok", ""]) {
			const { t } = setup();
			t.open({ text });
			expect(t.phase).toBe("idle");
		}
	});

	it("translates at once by rule; Never closes the bar", async () => {
		const { t, start, doc, prefs, waiting } = setup();
		t.open(doc);
		t.setRule("contacts", "Always");
		expect([t.phase, prefs.settings.contacts]).toEqual(["working", { [ANNA]: "Always" }]);
		await waiting[0].answer();
		const next = start();
		next.open({ text: HY + " Շնորհակալություն" });
		expect(next.phase).toBe("working");
		next.setRule("contacts", null);
		next.setRule("languages", "Never");
		expect([next.phase, next.busy]).toEqual(["idle", false]);
		const quiet = start();
		quiet.open(doc);
		expect(quiet.phase).toBe("idle");
	});

	it("retranslates freshly, keeping the old text until the new one is there", async () => {
		const { t, doc, waiting } = setup();
		t.open(doc);
		t.translate();
		await waiting[0].answer();
		t.retranslate();
		expect([t.phase, t.busy, t.answer?.text]).toEqual(["translated", true, "Hello Anna"]);
		expect(waiting[1].body.fresh).toBe(true);
		await waiting[1].answer({ text: "Hi Anna" });
		expect([t.busy, t.answer?.text]).toEqual([false, "Hi Anna"]);
		t.showOriginal();
		t.translate();
		expect(t.answer?.text).toBe("Hi Anna");
	});

	it("a failed Retranslate keeps the translation, and Retry asks freshly again", async () => {
		const { t, doc, waiting } = setup();
		t.open(doc);
		t.translate();
		await waiting[0].answer();
		t.retranslate();
		await waiting[1].fail("ai_unavailable");
		expect([t.phase, t.busy, t.answer?.text]).toEqual(["failed", false, "Hello Anna"]);
		t.retry();
		expect(waiting[2].body.fresh).toBe(true);
		await waiting[2].answer({ text: "Hi Anna" });
		expect([t.phase, t.answer?.text]).toEqual(["translated", "Hi Anna"]);
	});

	it("never asks (and pays) twice for what is on its way", async () => {
		const { t, start, doc, waiting } = setup();
		t.open(doc);
		t.translate();
		t.setRule("languages", "Always"); // from the menu, while it works
		const again = start(); // the mail was left and opened again
		again.open(doc);
		expect([t.phase, again.phase, waiting.length]).toEqual(["working", "working", 1]);
		await waiting[0].answer();
		expect([t.phase, again.phase]).toEqual(["translated", "translated"]);
	});

	it("an always translated sender's text too short to tell goes to the server, which can", async () => {
		const { prefs, start, waiting } = setup();
		prefs.setRule("contacts", ANNA, "Always");
		const t = start();
		t.open({ text: "Yani shat lav" });
		expect([t.phase, t.language]).toEqual(["working", null]);
		await waiting[0].answer();
		expect([t.phase, t.language]).toEqual(["translated", "hy"]);
		const english = start();
		english.open({ text: "ok, fine" });
		await waiting[1].answer({ from: "en" });
		expect(english.phase).toBe("idle");
		start().open({ subject: " ", text: "12:30 👍" }); // no words
		expect(waiting).toHaveLength(2);
	});

	it("asks the server for a language this page can't tell, by the beginning", async () => {
		const { start, prefs, waiting } = setup();
		const doc = { subject: "Patvery", text: "Barev dzez, dzer patvery chanaparhin e. ".repeat(50) + `\n> ${"Hello, are you coming to the party with us? ".repeat(50)}` };
		const t = start();
		t.open(doc);
		expect([t.phase, waiting[0].body.text.length, waiting[0].body.text.slice(0, 14)]).toEqual(["idle", 1000, "Patvery\n\nBarev"]);
		await waiting[0].answer();
		expect([t.phase, t.language]).toEqual(["offer", "hy"]);
		prefs.setRule("languages", "hy", "Always");
		const again = start();
		again.open(doc);
		await new Promise((r) => setTimeout(r));
		expect([again.phase, waiting.length]).toEqual(["working", 2]); // the language is known, only the mail is asked for
	});

	it("shows no bar when the server says it is the target language, fails, or comes too late", async () => {
		const { start, prefs, waiting } = setup();
		const [english, failed, closed] = ["See you tomorrow", "Barev Ani jan", "Vaghy kgam"].map((text) => {
			const t = start();
			t.open({ text });
			return t;
		});
		closed.dismiss();
		await waiting[0].answer({ from: "en" });
		await waiting[1].fail("ai_unavailable");
		await waiting[2].answer();
		expect([english.phase, failed.phase, closed.phase]).toEqual(["idle", "idle", "idle"]);
		prefs.setOffer(false);
		start().open({ text: "Barev Ani jan" });
		expect(waiting).toHaveLength(3); // nothing would come of it
	});

	it("says why it failed, and can try again", async () => {
		const { t, doc, waiting } = setup();
		t.open(doc);
		t.translate();
		await waiting[0].fail("ai_unavailable");
		expect([t.phase, t.busy, t.error]).toEqual(["failed", false, "the translator isn't answering right now, or its usage limit is reached."]);
		t.translate();
		expect([t.phase, t.error]).toEqual(["working", ""]);
		await waiting[1].fail("The document is too long");
		expect(t.error).toBe("The document is too long");
		t.retry();
		await waiting[2].fail("<html><title>520</title></html>");
		expect(t.error).toBe("the server had a problem.");
		t.retry();
		await waiting[3].fail("Load failed"); // Safari's fetch
		expect(t.error).toBe("you seem to be offline.");
	});

	it("an answer that comes after the bar was closed changes nothing, but is kept", async () => {
		const { t, doc, waiting } = setup();
		t.open(doc);
		t.translate();
		t.dismiss();
		await waiting[0].answer();
		expect([t.phase, t.answer]).toEqual(["idle", null]);
		t.translate();
		expect(t.phase).toBe("translated");
	});

	it("asks again for another target language", async () => {
		const { t, doc, prefs, waiting } = setup();
		t.open(doc);
		t.translate();
		await waiting[0].answer();
		prefs.setTarget("fr");
		t.translate();
		expect(waiting[1].body.target).toBe("fr");
	});
});

describe("TranslateClient", () => {
	it("keeps inline pictures here and puts them back", async () => {
		const { client, waiting } = setup();
		const [a, b] = ["AAAA", "BBBB+/="].map((d) => `data:image/png;base64,${d}`);
		const html = `<img src="${a}"><p>Բարև</p><img src="${b}"><img src="data:,coco-image-7">`;
		const done = client.translate({ html }, "en");
		expect(waiting[0].body).toEqual({ target: "en", html: '<img src="data:,coco-image-0"><p>Բարև</p><img src="data:,coco-image-1"><img src="data:,coco-image-7">' });
		await waiting[0].answer({ html: waiting[0].body.html.replace("Բարև", "Hello") });
		expect((await done).html).toBe(html.replace("Բարև", "Hello"));
	});
	it("takes out pictures whose base64 is folded, and nothing after them", async () => {
		const { client, waiting } = setup();
		const html = `<img src="data:image/png;base64,AAAA\r\nBBBB\n"><p>Բարև</p><img src=data:image/png;base64,CCCC width=9>`;
		const done = client.translate({ html }, "en");
		expect(waiting[0].body.html).toBe('<img src="data:,coco-image-0"><p>Բարև</p><img src=data:,coco-image-1 width=9>');
		await waiting[0].answer();
		expect((await done).html).toBe(html);
	});
	it("refuses an answer without the body", async () => {
		const { client, waiting } = setup();
		for (const kind of ["html", "text"]) {
			const done = client.translate({ [kind]: "<p>Բարև</p>" }, "en");
			void waiting.at(-1)!.answer({ [kind]: undefined });
			await expect(done).rejects.toThrow("incomplete");
		}
	});
});
