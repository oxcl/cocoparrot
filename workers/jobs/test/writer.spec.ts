import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type { AppEnv } from "../src/lib";
import { AT_ONCE } from "../src/work/lifecycle";
import { writeNext } from "../src/work/writer";
import { act, application, capturePushes, ok, phone, signIn, workFor } from "./helpers";

const e = env as unknown as AppEnv;
const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai.test${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
/** What the model does next, a turn each. */
const script = (...turns: object[]) => ai("/script", turns);
const LETTER = { text: "Dear team,\n\nI like what you do.\n\nKind regards,", sources: [] };
const handIn = (result: object) => ({ toolCalls: [{ name: "hand_in", arguments: { letter: LETTER, ...result } }] });
/** What the AI was asked, without the proofreading of every bullet the owner writes. */
const steps = async () => ((await (await ai("/steps")).json()) as { feature: string; messages: { role: string; content: string }[] }[]).filter((s) => !s.messages[0].content.startsWith("You proofread"));

/** The short ids of what is in the brief, by the texts around them. */
async function refs(a: Awaited<ReturnType<typeof application>>) {
	const brief = JSON.parse((await steps()).at(-1)!.messages[1].content);
	const entry = brief.profile.entries.find((x: { bullets: { text: string }[] }) => x.bullets.some((b) => b.text === a.bullet.text));
	return { brief, entry: entry.id as string, bullet: entry.bullets[0].id as string, material: entry.material[0].id as string };
}

/** The writer as if it had never run. */
const fresh = () => env.DB.prepare("UPDATE writer SET failures = 0, paused_until = 0, idle_as_of = NULL").run();

/** Runs once with a model that is out of order, to see the brief, and puts the work back. */
async function peek(a: Awaited<ReturnType<typeof application>>) {
	await fresh();
	await script({ error: "ai_unavailable" });
	await writeNext(e);
	await fresh();
	return refs(a);
}

const MINUTE = 60_000;
/** The database, counting the statements that are run. */
function counting() {
	const seen: string[] = [];
	const DB = new Proxy(env.DB, {
		get(db, name) {
			if (name === "prepare") return (sql: string) => (seen.push(sql), db.prepare(sql));
			const value = Reflect.get(db, name);
			return typeof value === "function" ? value.bind(db) : value;
		},
	});
	return { env: { ...e, DB } as AppEnv, seen };
}

/** An application of a job worth writing for. */
async function wanted() {
	const a = await application();
	await env.DB.prepare("UPDATE jobs SET priority = 4 WHERE id = ?").bind(a.job.id).run();
	return a;
}

beforeEach(async () => {
	await ai("/reset", {});
	for (const table of ["work", "items", "cvs", "names"]) await env.DB.prepare(`DELETE FROM ${table}`).run();
	await fresh();
});

describe("Coco's writer", () => {
	it("doesn't give up over what can be put right", async () => {
		const a = await wanted();
		const r = await peek(a);
		const giveUp = { toolCalls: [{ name: "give_up", arguments: { problem: "It doesn't fit" } }] };
		await script(handIn({ cv: { entries: [] } }), giveUp, handIn({ cv: { entries: [{ id: r.entry, bullets: [r.bullet] }] } }));
		await writeNext(e);
		expect((await a.get()).cv.letter).toContain("I like what you do.");
	});

	it("writes a cover letter each time, and only with what the owner said", async () => {
		const a = await wanted();
		const r = await peek(a);
		const cv = { entries: [{ id: r.entry, bullets: [r.bullet] }] };
		const good = { text: `Dear ${a.job.company} team,\n\nYour maps are what I'd like to work on.\n\nKind regards,`, sources: [r.material] };
		await script(handIn({ cv, letter: undefined }), handIn({ cv, letter: { text: "Dear team,\n\nI ran Kubernetes for years.", sources: [] } }), handIn({ cv, letter: good }));
		await writeNext(e);
		const told = JSON.stringify((await steps()).at(-1)!.messages);
		expect(told).toContain("letter is missing");
		expect(told).toContain("the letter names Kubernetes");
		expect((await a.get()).cv.letter).toContain(good.text);
	});

	it("writes an application with short ids, and what it drafts waits for the owner's words", async () => {
		const a = await wanted();
		await ok(signIn(), "PUT", "/profile/basics", { name: "Mika Beispiel", phone: "+49 30 000000", email: "mika@example.com", visa: "Citizen" });
		const r = await peek(a);
		expect(JSON.stringify(r.brief)).not.toMatch(/mika@example|Mika Beispiel|000000|[0-9a-f]{8}-[0-9a-f]{4}-/);
		expect(r.brief.profile.basics).toMatchObject({ visa: "Citizen", filledIn: expect.arrayContaining(["name", "phone", "visa"]) });
		expect(await a.get()).toMatchObject({ status: "preparing", nextStep: `Coco writes its application. The best jobs come first, and at most ${AT_ONCE} wait for you at a time.` });

		const entries = (...bullets: string[]) => [{ id: r.entry, bullets: [r.bullet, ...bullets] }];
		const draft = { key: "offline", entryId: r.entry, text: "Built the offline cache", sources: [r.material] };
		// It never heard of Jest, but the posting has: that is a question.
		const jest = { ...draft, text: "Wrote its unit tests with Jest" };
		await script(handIn({ cv: { entries: entries("offline") }, drafts: [jest] }));
		// The next try breaks a rule: it is told which, and tries again.
		await script(handIn({ cv: { entries: entries() }, drafts: [draft] }), handIn({ cv: { entries: entries("offline") }, drafts: [draft], questions: [{ question: "How many users?", why: "Scale" }, { question: "Do you need a visa, and when could you start?", why: "Berlin" }] }));
		await writeNext(e);
		const seen = await steps();
		expect(JSON.stringify(seen.at(-1))).toContain("Refused: the draft offline names Jest, which the owner never said.");
		expect(seen.at(-1)).toMatchObject({ feature: "writing", messages: expect.arrayContaining([{ role: "tool", toolCallId: expect.any(String), content: "Refused: The draft offline isn't on the CV. Put its key among the bullets of its entry, or leave it out" }]) });
		const job = await a.get();
		expect(job.cv.entries).toMatchObject([{ id: a.entry.id, bullets: [{ id: a.bullet.id }, { text: "Built the offline cache", author: "ai" }] }]);
		expect(job.items.map((i: { type: string }) => i.type).sort()).toEqual(["answer", "rewrite"]);
		expect(job.activity.find((x: { action: string }) => x.action === "job.write")).toMatchObject({ actor: "Coco" });
		expect(await workFor("write", a.job.id)).toMatchObject({ status: "done", attempts: 0 });
	});

	it("doesn't use a draft of an earlier round that names what the owner never said", async () => {
		const a = await wanted();
		expect((await a.complete({ cv: a.cv("j"), drafts: [a.draft("j", { text: "Wrote its unit tests with Jest" })] })).status).toBe(200);
		await env.DB.prepare("UPDATE work SET status = 'waiting' WHERE job_id = ?").bind(a.job.id).run();
		const r = await peek(a);
		const old = r.brief.profile.entries.find((x: { id: string }) => x.id === r.entry).bullets.find((b: { author: string }) => b.author === "ai").id;
		await script(handIn({ cv: { entries: [{ id: r.entry, bullets: [r.bullet, old] }] } }), handIn({ cv: { entries: [{ id: r.entry, bullets: [r.bullet] }] } }));
		await writeNext(e);
		expect(JSON.stringify((await steps()).at(-1))).toContain(`Refused: the draft ${old} names Jest`);
		expect((await a.get()).cv.entries[0].bullets).toHaveLength(1);
	});

	it("doesn't ask the same again in other words", async () => {
		const a = await wanted();
		expect((await a.complete({ cv: a.cv(), questions: [{ question: "Do you have experience writing unit tests with Jest or Mocha, and API testing with Postman?", why: "W" }] })).status).toBe(200);
		await env.DB.prepare("UPDATE work SET status = 'waiting' WHERE job_id = ?").bind(a.job.id).run();
		const r = await peek(a);
		const ask = (question: string) => ({ question, why: "W" });
		await script(handIn({ cv: { entries: [{ id: r.entry, bullets: [r.bullet] }] }, questions: [ask("Do you have experience with API testing tools such as Postman, and with Jest or Mocha for unit tests?"), ask("Have you run anything on AWS in production?")] }));
		await writeNext(e);
		const questions = (await a.get()).items.filter((i: { type: string }) => i.type === "answer").map((i: { data: { question: string } }) => i.data.question);
		expect(questions).toEqual(expect.arrayContaining([expect.stringContaining("writing unit tests"), expect.stringContaining("AWS")]));
		expect(questions).toHaveLength(2);
	});

	it("has an application ready at once when nothing is open", async () => {
		const a = await wanted();
		await ok(signIn(), "PUT", "/profile/basics", { name: "Mika Beispiel" });
		const r = await peek(a);
		await script(handIn({ cv: { entries: [{ id: r.entry, bullets: [r.bullet] }] } }));
		await writeNext(e);
		expect(await a.get()).toMatchObject({ status: "ready", items: [{ type: "submit" }] });
	});

	it(`stops while ${AT_ONCE} applications wait for the owner, but goes on with one whose questions are answered`, async () => {
		const all = [];
		for (let i = 0; i <= AT_ONCE; i++) all.push(await wanted());
		const waiting = async () => (await env.DB.prepare("SELECT COUNT(*) AS n FROM work WHERE kind = 'write' AND status = 'waiting'").first<number>("n"))!;
		// Every brief shortens its own ids, so the model has to be asked twice: once to see them.
		const writeOne = async () => {
			await script({ error: "ai_unavailable" });
			await writeNext(e);
			await env.DB.prepare("UPDATE writer SET paused_until = 0").run();
			const brief = JSON.parse((await steps()).at(-1)!.messages[1].content);
			const entry = brief.profile.entries.find((x: { bullets: object[] }) => x.bullets.length);
			await script(handIn({ cv: { entries: [{ id: entry.id, bullets: [entry.bullets[0].id] }] }, questions: [{ question: `Q ${(await steps()).length}?`, why: "W" }] }));
			await writeNext(e);
		};
		for (let i = 0; i < AT_ONCE; i++) await writeOne();
		expect(await waiting()).toBe(1);
		const before = (await steps()).length;
		await writeNext(e);
		expect((await steps()).length).toBe(before);
		// From now on it knows that without looking through the work, until something happens.
		const idle = counting();
		await writeNext(idle.env);
		expect(idle.seen).toHaveLength(2);
		expect(idle.seen.join()).not.toMatch(/JOIN cvs|COUNT/);

		const asked = (await env.DB.prepare("SELECT id, job_id FROM items WHERE type = 'answer' AND state = 'open'").first<{ id: string; job_id: string }>())!;
		expect((await act(asked.id, "answer", { text: "Ten" })).status).toBe(200);
		expect(await waiting()).toBe(2);
		await writeOne();
		expect((await workFor("write", asked.job_id)).status).toBe("done");
		expect(await waiting()).toBe(1);
	});

	it("an AI that can't be reached is no failed attempt, and is told once; a model that finds no result is one", () => capturePushes(async (pushes) => {
		await phone();
		const a = await wanted();
		await script({ error: "ai_unavailable" }, { error: "ai_unavailable" });
		await writeNext(e);
		await writeNext(e, Date.now() + 2 * MINUTE);
		expect(await steps()).toHaveLength(2);
		expect(await workFor("write", a.job.id)).toMatchObject({ status: "waiting", attempts: 0 });
		expect(pushes.filter((p) => p.data.message?.includes("can't be reached"))).toHaveLength(1);
		await script({ toolCalls: [{ name: "give_up", arguments: { problem: "The posting is empty" } }] });
		await writeNext(e, Date.now() + 3 * MINUTE);
		expect(await workFor("write", a.job.id)).toMatchObject({ status: "waiting", attempts: 1 });
		expect((await a.get()).activity[0].summary).toContain("It gave up: The posting is empty");
	}));

	it("waits longer after every time in a row that the AI can't be reached, and starts over once it answers", async () => {
		const a = await wanted();
		const until = async () => (await env.DB.prepare("SELECT paused_until FROM writer").first<number>("paused_until"))!;
		const wait = async () => Math.round(((await until()) - Date.now()) / MINUTE);
		const minutes = [];
		for (let i = 0; i < 10; i++) {
			await script({ error: "ai_unavailable" });
			// A moment before the wait is over nothing is asked of the AI.
			await writeNext(e, (await until()) - 1);
			expect(await steps()).toHaveLength(i);
			await writeNext(e, await until());
			expect(await steps()).toHaveLength(i + 1);
			minutes.push(await wait());
		}
		expect(minutes).toEqual([1, 2, 4, 8, 16, 32, 64, 128, 240, 240]);
		expect(await workFor("write", a.job.id)).toMatchObject({ status: "waiting", attempts: 0 });

		await script({ toolCalls: [{ name: "give_up", arguments: { problem: "No" } }] });
		await writeNext(e, Date.now() + 241 * MINUTE);
		await script({ error: "ai_unavailable" });
		await writeNext(e, Date.now() + 241 * MINUTE);
		expect(await wait()).toBe(1);
	});

	it("takes the best job first, and notices what changes after it found nothing", async () => {
		const [low, high] = [await application(), await application()];
		await writeNext(e);
		expect(await steps()).toHaveLength(0);
		await ok(signIn(), "PUT", `/jobs/${low.job.id}/priority`, { priority: 4 });
		await ok(signIn(), "PUT", `/jobs/${high.job.id}/priority`, { priority: 5 });
		await script({ delayMs: 300, error: "ai_unavailable" });
		const run = writeNext(e);
		await new Promise((r) => setTimeout(r, 100));
		expect(await workFor("write", high.job.id)).toMatchObject({ status: "claimed" });
		expect(await workFor("write", low.job.id)).toMatchObject({ status: "waiting" });
		await run;
	});

	it("writes for jobs of high and top priority only", async () => {
		const a = await application();
		await writeNext(e);
		expect(await steps()).toHaveLength(0);
		expect((await a.get()).nextStep).toBe("Coco writes applications for jobs of high and top priority. Raise its priority to have one written.");
	});

	it("leaves a job alone that moved on meanwhile, and does nothing without Coco AI", async () => {
		const a = await wanted();
		await script({ delayMs: 300, ...handIn({ cv: { entries: [] } }) });
		const run = writeNext(e);
		await new Promise((r) => setTimeout(r, 100));
		await ok(signIn(), "POST", "/jobs/status", { ids: [a.job.id], status: "skipped" });
		await run;
		expect(await a.get()).toMatchObject({ status: "skipped", cv: null });
		const b = await wanted();
		await writeNext({ ...e, AI: undefined });
		expect(await workFor("write", b.job.id)).toMatchObject({ status: "waiting", attempts: 0 });
	});
});
