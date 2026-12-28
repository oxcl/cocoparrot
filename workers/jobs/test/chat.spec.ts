import { AI_LIMITS } from "@coco/ai-sdk";
import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { answerLeftBehind } from "../src/chat/chat";
import type { AppEnv } from "../src/lib";
import { agent, application, call, entry, job, ok, signIn, undo, uuid, workFor } from "./helpers";

const e = env as unknown as AppEnv;
const t = signIn();
const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai.test${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const script = (...turns: object[]) => ai("/script", turns);
const use = (name: string, args: object = {}) => ({ toolCalls: [{ name, arguments: args }] });
const answer = (reply: string, jobs?: string[]) => use("answer", { reply, jobs });
type Turn = { feature: string; tools: { name: string }[]; messages: { role: string; content: string }[] };
const turns = async () => ((await (await ai("/steps")).json()) as Turn[]).filter((s) => s.messages[0].content.startsWith("You are Coco. In the app Coco Jobs you find"));
const told = (turn: Turn) => JSON.parse(turn.messages[1].content);
const say = (text: string, id = uuid()) => ok(t, "POST", "/chat", { id, text });
const get = (id: string) => ok(t, "GET", `/jobs/${id}`);
const rules = async () => (await ok(t, "GET", "/settings")).guideText as string;
/** What the last tool answered. */
const lastSaid = async () => (await turns()).at(-1)!.messages.at(-1)!.content;

beforeEach(async () => {
	await ai("/reset", {});
	for (const table of ["jobs_work", "jobs_items", "jobs_cvs", "jobs_names", "jobs_notes", "jobs_chat"]) await env.DB.prepare(`DELETE FROM ${table}`).run();
	await env.DB.prepare("UPDATE jobs_settings SET guide_text = '', coco_works = 0").run();
	await ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel" });
});

describe("asking Coco", () => {
	it("answers from what there is, and remembers the talk", async () => {
		const a = await application();
		await a.complete({ cv: a.cv() });
		await script(answer("Submit this one first.", [a.job.id, uuid()]), answer("Because it is ready.", [a.job.id]), answer("It pays well."));
		// A job that isn't there spoils nothing else.
		expect(await say("What is next?")).toMatchObject({ said: "What is next?", reply: "Submit this one first.", jobs: [{ id: a.job.id }], did: [] });
		expect(await say("Why?")).toMatchObject({ jobs: [{ id: a.job.id, status: "ready" }] });
		await say("What else?");
		const last = (await turns()).at(-1)!;
		expect(last.tools.length).toBeLessThanOrEqual(AI_LIMITS.maxStepTools);
		const seen = told(last);
		expect(seen.before).toMatchObject([{ owner: "What is next?", you: "Submit this one first." }, { owner: "Why?", jobs: [{ id: a.job.id }] }]);
		expect(seen.today[0]).toMatchObject({ type: "submit", job: { id: a.job.id } });
		expect(seen.running).toMatchObject([{ id: a.job.id, status: "ready" }]);
		expect((await ok(t, "GET", "/chat")).chat.map((x: { said: string }) => x.said)).toEqual(["What is next?", "Why?", "What else?"]);
	});

	it("does things, which can be undone from the answer", async () => {
		const [a, b] = [await job(), await job()];
		await script(use("find_jobs", { filter: "active", saying: ["kubernetes", "TypeScript"] }), use("change_jobs", { jobs: [a.id, b.id], status: "skipped", reason: "Too far away" }), answer("I skipped both."));
		const said = await say("Skip those two, they are too far away");
		expect(said.did).toMatchObject([{ actor: "Coco", canUndo: true, jobId: a.id }, { actor: "Coco", canUndo: true, jobId: b.id }]);
		expect(await get(a.id)).toMatchObject({ status: "skipped", statusReason: "Too far away" });
		expect((await undo(said.did[0].id)).status).toBe(200);
		expect((await get(a.id)).status).toBe("found");
		expect((await ok(t, "GET", "/chat")).chat[0].did).toMatchObject([{ canUndo: false }, { canUndo: true }]);
	});

	it("finds jobs by what their postings say, with the place", async () => {
		const [a, b] = [await job({ posting: "Our office is in Germany. C++ (or Rust) needed. Good knowledge of German." }), await job({ posting: "Our office is in Germany." })];
		await script(use("find_jobs", { saying: ["German", "Deutsch", "C++ (or"] }), answer("One."));
		await say("Which need German?");
		const found = JSON.parse(await lastSaid()).jobs.filter((j: { id: string }) => [a.id, b.id].includes(j.id));
		expect(found).toMatchObject([{ id: a.id, says: [expect.stringContaining("knowledge of German")] }]);
	});

	it("takes back what it did when it is told to", async () => {
		const a = await job();
		await script(use("change_jobs", { jobs: [a.id], priority: 5 }), answer("Moved up."));
		const { did } = await say("Do this one first");
		expect((await get(a.id)).priority).toBe(5);
		await script(use("undo", { ids: [did[0].id] }), answer("Taken back."));
		await say("No, take that back");
		expect((await get(a.id)).priority).toBeNull();
	});

	it("marks as submitted what the owner says they sent, and says no to what can't be", async () => {
		const a = await job();
		await script(use("change_jobs", { jobs: [a.id], status: "submitted", sentOn: "2026-12-20" }), answer("Noted."));
		const { did } = await say("I applied to that one on the 20th");
		expect(did).toMatchObject([{ canUndo: false }]);
		const now = await get(a.id);
		expect(new Date(now.submittedAt).toISOString().slice(0, 10)).toBe("2026-12-20");
		await script(use("change_jobs", { jobs: [a.id, uuid()], priority: 1 }), answer("That one was sent."));
		await say("Put it last");
		expect(await lastSaid()).toMatch(/Not done: .*Not done: No such job/);
	});

	it("has applications written anew with the owner's wish", async () => {
		const [a, b] = [await application(), await application()];
		await a.complete({ cv: a.cv() });
		await script(use("write_anew", { jobs: [a.job.id, b.job.id], what: "A shorter letter" }), answer("It takes a few minutes."));
		const { did } = await say("Shorter letters please");
		expect(did.map((d: { summary: string }) => d.summary).join()).toContain("written anew");
		expect(await lastSaid()).toContain("isn't written yet");
		expect((await get(a.job.id)).status).toBe("preparing");
		expect((await get(a.job.id)).notes).toMatchObject([{ addedBy: "Coco", text: "You asked: A shorter letter", waiting: false }]);
		expect((await a.claim()).job.notes[0].text).toBe("You asked: A shorter letter");
	});

	it("keeps and takes back rules, and keeps facts", async () => {
		const x = await entry({ type: "project", data: { title: "Side project" } });
		await script(use("change_rules", { add: "Never mention salaries." }), use("change_rules", { add: "Only remote." }), use("keep_fact", { text: "It has 300 users", entry: x.id }), answer("Kept."));
		await say("Never mention salaries, only remote, and my side project has 300 users");
		expect(await rules()).toBe("Never mention salaries.\nOnly remote.");
		expect((await ok(t, "GET", `/profile/entries/${x.id}`)).material).toMatchObject([{ text: "It has 300 users", addedBy: "Coco" }]);
		await script(use("change_rules", { remove: "Never mention salaries." }), answer("Gone."));
		await say("Salaries are fine");
		expect(await rules()).toBe("Only remote.");
	});

	it("answers what Today asks", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), questions: [{ question: "How many users?", why: "Scale" }] });
		const item = (await ok(t, "GET", "/today")).todo.find((i: { type: string }) => i.type === "answer");
		expect(item).toBeDefined();
		await script(use("on_today", { items: [item.id], action: "answer", text: "About 300" }), answer("Answered."));
		const { did } = await say("300 users");
		expect(did).toMatchObject([{ canUndo: true }]);
		expect((await ok(t, "GET", "/today")).todo.filter((i: { type: string }) => i.type === "answer")).toEqual([]);
	});

	it("adds a search", async () => {
		await script(use("save_search", { title: "Berlin", kinds: ["IT"], countries: ["Germany"] }), answer("Added."));
		expect((await say("Also look in Germany")).did).toMatchObject([{ summary: "Added the search Berlin" }]);
		expect((await ok(t, "GET", "/search")).searches.at(-1)).toMatchObject({ title: "Berlin", enabled: true });
	});

	it("says so when the AI can't be asked, and keeps what was done", async () => {
		const a = await job();
		await script(use("change_jobs", { jobs: [a.id], priority: 4 }), { error: "ai_used_up" });
		const said = await say("Move it up");
		expect(said.reply).toContain("reached its limit");
		expect(said.did).toHaveLength(1);
	});

	it("answers the same message once, and goes on where it was cut off", async () => {
		const id = uuid();
		await script(answer("Hello."));
		await say("Hi", id);
		expect((await call(t, "POST", "/chat", { id, text: "Hi" })).status).toBe(200);
		expect(await turns()).toHaveLength(1);

		const a = await job();
		await script(use("change_jobs", { jobs: [a.id], priority: 5 }), answer("Done."));
		await say("Move it up");
		await env.DB.prepare("UPDATE jobs_chat SET reply = NULL WHERE said = 'Move it up'").run();
		await script(answer("It is up."));
		await answerLeftBehind(e, Date.now());
		expect((await ok(t, "GET", "/chat")).chat.at(-1).reply, "somebody is at it").toBeNull();
		await answerLeftBehind(e, Date.now() + 61_000);
		expect((await ok(t, "GET", "/chat")).chat.at(-1)).toMatchObject({ reply: "It is up.", did: [{ jobId: a.id }] });
		expect(told((await turns()).at(-1)!).done).toHaveLength(1);

		await env.DB.prepare("UPDATE jobs_chat SET reply = NULL WHERE said = 'Move it up'").run();
		await answerLeftBehind(e, Date.now() + 20 * 60_000);
		expect((await ok(t, "GET", "/chat")).chat.at(-1).reply).toContain("interrupted");
	});

	it("is the owner's alone", async () => {
		const { key } = await agent();
		expect((await call(key, "GET", "/chat")).status).toBe(403);
		expect((await call(key, "POST", "/chat", { text: "Hi" })).status).toBe(403);
	});
});
