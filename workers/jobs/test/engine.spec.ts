import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { everyMinute } from "../src/cron";
import type { AppEnv } from "../src/lib";
import { giveBack, KINDS, takeOne } from "../src/work/claims";
import { workOn } from "../src/work/engine";
import { application, call, capturePushes, job, lastActivity, LETTER, ok, phone, signIn, undo, workFor } from "./helpers";

const e = env as unknown as AppEnv;
const t = signIn();
const get = (id: string) => ok(t, "GET", `/jobs/${id}`);
const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai.test${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const script = (...turns: object[]) => ai("/script", turns);
const use = (name: string, args: object = {}) => ({ toolCalls: [{ name, arguments: args }] });
type Turn = { feature: string; tools: { name: string }[]; messages: { role: string; content: string }[] };
const turns = async () => (await (await ai("/steps")).json()) as Turn[];
const VERDICT = { verdict: "apply", line: "Fits", priority: 4, reasons: ["TypeScript"] };
const coco = async () => (await ok(t, "GET", "/today")).coco;

beforeEach(async () => {
	await ai("/reset", {});
	for (const table of ["jobs_work", "jobs_items", "jobs_cvs", "jobs_names", "jobs_notes"]) await env.DB.prepare(`DELETE FROM ${table}`).run();
	await env.DB.prepare("UPDATE jobs_settings SET coco_works = 1, rests_until = NULL, told_at = NULL").run();
	await ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel" });
});

describe("Coco works", () => {
	it("takes a job from found to an application, in one go", async () => {
		const a = await application();
		await env.DB.prepare("DELETE FROM jobs_work").run();
		const j = await job();
		await ai("/reset", {});
		await script(use("hand_in", VERDICT), use("hand_in", KINDS.research.example), use("hand_in", { cv: a.cv(), letter: LETTER }));
		await everyMinute(e, 60_000);
		// Nothing was left to write in the owner's words, so it is ready.
		expect(await get(j.id)).toMatchObject({ status: "ready", verdict: "apply", priority: 4, cv: { letter: expect.stringContaining("I built it") } });
		expect(await coco()).toEqual({ doing: [], left: 0, rests: null });

		const [judged, researched_, wrote] = await turns();
		expect([judged, researched_, wrote].map((s) => s.feature)).toEqual(["work", "work", "work"]);
		expect(judged.tools.map((x) => x.name)).toEqual(["search_web", "read_page", "list_jobs", "read_job", "posting_closed", "give_back", "hand_in"]);
		expect(wrote.tools.map((x) => x.name)).not.toContain("list_jobs");
		expect(JSON.parse(judged.messages[1].content)).toMatchObject({ job: { id: j.id }, search: expect.anything(), postingNow: expect.stringContaining(j.url) });
		// Endpoints are tools to a model.
		expect(judged.messages[0].content).toContain("`list_jobs`");
		expect(judged.messages[0].content).not.toContain("GET /");
	});

	it("is told what isn't right, and puts it right", async () => {
		const j = await job();
		await script(use("hand_in", { ...VERDICT, reasons: [] }), use("hand_in", { ...VERDICT, verdict: "skip" }));
		await workOn(e);
		expect((await get(j.id)).status).toBe("skipped");
		expect((await turns())[1].messages.at(-1)!.content).toContain("reasons is empty");
		expect((await workFor("judge", j.id)).attempts).toBe(0);
	});

	it("closes a job whose posting is gone, before anything is written", async () => {
		const j = await job({ url: "https://jobs.example.com/gone-1" });
		await workOn(e);
		expect(await get(j.id)).toMatchObject({ status: "closed", statusReason: "The posting is gone" });
		expect(await turns()).toEqual([]);
		// The owner may know better.
		expect((await undo((await lastActivity()).id)).status).toBe(200);
	});

	it("closes a job whose page says so, in words that are really there", async () => {
		const j = await job();
		await script(use("posting_closed", { says: "No longer open" }), use("posting_closed", { says: `the  text of ${j.url}` }));
		await workOn(e);
		expect(await get(j.id)).toMatchObject({ status: "closed", statusReason: expect.stringContaining("The posting says") });
		expect((await turns())[1].messages.at(-1)!.content).toContain("exactly so");
	});

	it("waits when the AI is used up, says so, and loses no attempt", async () => {
		const j = await job();
		await script({ error: "ai_used_up", status: 429 });
		await workOn(e);
		expect(await workFor("judge", j.id)).toMatchObject({ status: "waiting", attempts: 0 });
		expect(await coco()).toMatchObject({ doing: [], left: 1, rests: { why: "ai_used_up", until: expect.any(Number) } });
		const asked = (await turns()).length;
		await workOn(e);
		expect(await turns()).toHaveLength(asked);
		await env.DB.prepare("UPDATE jobs_settings SET rests_until = 1").run();
		await script(use("hand_in", { ...VERDICT, verdict: "skip" }));
		await workOn(e);
		expect((await get(j.id)).status).toBe("skipped");
	});

	it("gives back what can't be done, three times at most", async () => {
		const j = await job();
		await script(...Array.from({ length: 3 }, () => use("give_back", { problem: "The posting is empty" })));
		await workOn(e);
		expect(await workFor("judge", j.id)).toMatchObject({ status: "failed", attempts: 3 });
		expect((await ok(t, "GET", "/today")).updates).toMatchObject([{ type: "failed", data: { text: expect.stringContaining("The posting is empty") } }]);
	});

	it("does no more than three at once, and nothing when it is off", async () => {
		for (let i = 0; i < 5; i++) await job();
		const taken = await Promise.all(Array.from({ length: 5 }, () => takeOne(e)));
		expect(new Set(taken.flatMap((w) => w?.id ?? [])).size).toBe(3);
		expect(await coco()).toMatchObject({ doing: Array(3).fill(expect.stringContaining("Judging Engineer, Company")), left: 2 });
		await env.DB.prepare("UPDATE jobs_work SET status = 'waiting', claim = NULL").run();
		await ok(t, "PUT", "/settings", { cocoWorks: false });
		expect(await takeOne(e)).toBeNull();
		expect(await coco()).toBeNull();
	});

	it("doesn't look through what waits again until something happened", async () => {
		await job({}).then((j) => ok(t, "POST", "/jobs/status", { ids: [j.id], status: "skipped", reason: "No" }));
		const idle = () => env.DB.prepare("SELECT idle_as_of = (SELECT MAX(id) FROM jobs_activity) AS idle FROM jobs_settings").first<number>("idle");
		expect(await takeOne(e)).toBeNull();
		expect(await idle()).toBe(1);
		const j = await job();
		expect(await idle()).toBe(0);
		const w = (await takeOne(e))!;
		expect(w.job_id).toBe(j.id);
		// Another run finds nothing; then this piece is given back, which is no activity.
		expect(await takeOne(e)).toBeNull();
		expect(await idle()).toBe(1);
		await env.DB.batch(giveBack(e, w));
		expect((await takeOne(e))?.job_id).toBe(j.id);
	});

	it("drops what the owner decided meanwhile", async () => {
		const j = await job();
		await script({ ...use("hand_in", VERDICT), delayMs: 300 });
		const working = workOn(e);
		await new Promise((r) => setTimeout(r, 150));
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "skipped", reason: "No" });
		await working;
		expect(await get(j.id)).toMatchObject({ status: "skipped", statusReason: "No" });
	});

	it("tells of the first new application, not of each, and always of one that was written anew", async () => {
		await capturePushes(async (pushes) => {
			await phone();
			const said = () => pushes.splice(0).map((p) => p.data.notice);
			const [a, b] = [await application(), await application()];
			const asks = (x: typeof a) => ({ cv: x.cv(), questions: [{ question: "How many users?", why: "Scale" }] });
			said();
			await a.complete(asks(a));
			await b.complete(asks(b));
			expect(said()).toEqual(["write"]);
			await call(t, "POST", `/today/${(await b.item("answer")).id}/answer`, { text: "Ten" });
			await b.complete({ cv: b.cv(), questions: [{ question: "How many countries?", why: "Scale" }] });
			expect(said()).toEqual(["write"]);
		});
	});

	it("reads no page again for an application that is written anew", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), questions: [{ question: "How many users?", why: "Scale" }] });
		await call(t, "POST", `/today/${(await a.item("answer")).id}/answer`, { text: "Ten" });
		await ai("/reset", {});
		await script(use("hand_in", { cv: a.cv(), letter: LETTER }));
		await workOn(e);
		expect((await turns())[0].tools.map((x) => x.name)).not.toContain("posting_closed");
		expect((await a.get()).status).toBe("ready");
	});
});
