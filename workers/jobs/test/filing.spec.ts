import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { act, application, entry, ok, signIn } from "./helpers";

const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai.test${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const script = (...turns: object[]) => ai("/script", turns);
const says = (n: unknown) => ({ toolCalls: [{ name: "keep_with", arguments: { entry: n } }] });
type Turn = { messages: { content: string }[] };
/** What the AI was asked, without the proofreading of every bullet the owner writes. */
const turns = async () => ((await (await ai("/steps")).json()) as Turn[]).filter((s) => !s.messages[0].content.startsWith("You proofread"));
const brief = (turn: Turn) => JSON.parse(turn.messages[1].content);

beforeEach(async () => {
	await ai("/reset", {});
});

/** An application whose question was meant for its entry, and another entry it could be about. */
async function asking() {
	const a = await application();
	const other = await entry({ type: "project", data: { title: "Side project", summary: "Runs on workers" } });
	await a.complete({ cv: a.cv(), questions: [{ question: "Which cloud?", why: "They use one", entryId: a.entry.id }] });
	const { id } = await a.item("answer");
	/** The number an entry has for the AI. */
	const { entries } = await ok(signIn(), "GET", "/profile");
	const number = (entryId: string) => entries.findIndex((e: { id: string }) => e.id === entryId) + 1;
	const kept = async (entryId: string) => (await ok(signIn(), "GET", `/profile/entries/${entryId}`)).material.map((m: { text: string }) => m.text);
	return { a, other, id, number, kept };
}

describe("where an answer is kept", () => {
	it("is what the AI finds it is about, whatever the question was meant for", async () => {
		const { a, other, id, number, kept } = await asking();
		await script(says(number(other.id)));
		expect(await act(id, "answer", { text: "My side project" })).toEqual({ status: 200, data: { ok: true, entryId: other.id } });
		expect(await kept(other.id)).toContain("Which cloud?\n\nMy side project");
		const [turn] = await turns();
		const told = brief(turn);
		expect(told).toMatchObject({ question: "Which cloud?", why: "They use one", answer: "My side project", askedAbout: number(a.entry.id) });
		expect(told.entries[number(other.id) - 1]).toEqual({ entry: number(other.id), type: "project", title: "Side project", about: "Runs on workers" });
		// Asked again, the answer is the same and the AI isn't needed.
		expect((await act(id, "answer", { text: "My side project" })).data).toEqual({ ok: true, entryId: other.id });
		expect(await turns()).toHaveLength(1);
	});

	it("is the general material when it is about no single entry", async () => {
		const { id } = await asking();
		await script(says(0));
		expect((await act(id, "answer", { text: "I like all of them" })).data).toEqual({ ok: true, entryId: null });
	});

	it("is the entry the question was meant for when the AI is away or talks nonsense", async () => {
		for (const turn of [{ error: "ai_unavailable" }, says(9999), says("the job"), { text: "Hm." }]) {
			await ai("/reset", {});
			const { a, id, kept } = await asking();
			await script(turn, turn, turn);
			expect((await act(id, "answer", { text: "Cloudflare" })).data, JSON.stringify(turn)).toEqual({ ok: true, entryId: a.entry.id });
			expect(await kept(a.entry.id)).toContain("Which cloud?\n\nCloudflare");
		}
	});
});
