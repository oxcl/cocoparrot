import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { withFixes } from "../src/profile/proofread";
import { act, application, entry, ok, signIn } from "./helpers";

const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai.test${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const says = (...typos: [string, string][]) => ({ toolCalls: [{ name: "correct", arguments: { typos: typos.map(([wrong, right]) => ({ wrong, right })) } }] });
const script = (...turns: object[]) => ai("/script", turns);
const t = signIn();

beforeEach(async () => {
	await ai("/reset", {});
});

describe("typos", () => {
	it("are put right and nothing else is", () => {
		const text = "Wrote tests for nest js, an cut **5 stpes**{hl} to 2";
		const fix = (wrong: string, right: string) => withFixes(text, [{ wrong, right }]);
		expect(fix("nest js, an cut", "NestJS, and cut")).toBe("Wrote tests for NestJS, and cut **5 stpes**{hl} to 2");
		expect(fix("stpes", "steps")).toBe("Wrote tests for nest js, an cut **5 steps**{hl} to 2");
		for (const [wrong, right] of [["Wrote tests", "Engineered tests"], ["to 2", "to 3"], ["**5", "5"], ["not there", "nor there"], ["t", "s"], ["cut", ""], ["est", "ist"], ["Wrote tests for", "Wrote extensive tests for"]]) expect(fix(wrong, right), wrong).toBe(text);
	});

	it("are put right when a word was misheard, which is further off", () => {
		const text = "Built to fetch with coating agent on cloud flair workers";
		expect(withFixes(text, [["to fetch", "tunfetch"], ["coating agent", "a coding agent"], ["cloud flair", "Cloudflare"]].map(([wrong, right]) => ({ wrong, right })))).toBe("Built tunfetch with a coding agent on Cloudflare workers");
	});

	it("are looked for with what was meant beside them", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		await script(says());
		await act((await a.item("rewrite")).id, "rewrite", { text: "Wrote it" });
		const steps = (await (await ai("/steps")).json()) as { messages: { content: string }[] }[];
		expect(JSON.parse(steps.at(-1)!.messages[1].content)).toEqual({ text: "Wrote it", about: "Engineer, Acme GmbH", instead: "Draft x" });
	});

	it("are put right in a rewrite", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		const item = await a.item("rewrite");
		await script(says(["tests an automating", "tests and automating"]));
		expect((await act(item.id, "rewrite", { text: "Wrote tests an automating docs" })).status).toBe(200);
		const { bullets } = await ok(t, "GET", `/profile/entries/${a.entry.id}`);
		expect(bullets.map((b: { text: string }) => b.text)).toContain("Wrote tests and automating docs");
	});

	it("are put right in a bullet of the owner, who can change it back", async () => {
		const { id: entryId } = await entry();
		await script(says(["teh", "the"]));
		const b = await ok(t, "POST", "/profile/bullets", { entryId, text: "Ran teh shop" });
		expect(b.text).toBe("Ran the shop");
		await script(says(["teh", "the"]));
		expect((await ok(t, "PUT", `/profile/bullets/${b.id}`, { text: "Ran teh shop" })).text).toBe("Ran teh shop");
	});

	it("stay when the AI is away or talks nonsense", async () => {
		const { id: entryId } = await entry();
		for (const turn of [{ error: "ai_unavailable" }, { text: "Fine." }, { toolCalls: [{ name: "correct", arguments: { typos: "teh" } }] }]) {
			await ai("/reset", {});
			await script(turn, turn, turn);
			expect((await ok(t, "POST", "/profile/bullets", { entryId, text: "Ran teh shop" })).text).toBe("Ran teh shop");
		}
	});
});
