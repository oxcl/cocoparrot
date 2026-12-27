// Coco Jobs without an assistant: a job tracker that says nothing of what only assistants do, and forgets nothing.
import { env, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { agent, application, BASE, entry, job, ok, signIn, unique, uuid } from "./helpers";

const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai.test${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const FORM = { origin: BASE, "content-type": "application/x-www-form-urlencoded" };
const send = (path: string, form: Record<string, string>, cookie = "") => SELF.fetch(`${BASE}${path}`, { method: "POST", headers: { ...FORM, cookie }, body: new URLSearchParams(form).toString(), redirect: "manual" });
const login = async () => (await send("/login", { username: "owner", password: "password" })).headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
const html = async (cookie: string, path: string) => {
	const res = await SELF.fetch(`${BASE}${path}`, { headers: { cookie } });
	expect(res.status, path).toBe(200);
	return res.text();
};
/** What a person reads on a page. */
const words = (page: string) => page.replace(/<(script|style)[\s\S]*?<\/\1>/g, " ").replace(/<[^>]+>/g, " ").replace(/\s+/g, " ");
/** None of this means anything to somebody who has no assistant. */
const AGENTS = /\bagents?\b|\bjudge|\bverdict|\bpriority|\bruns?\b|Talk to Coco|Control\b/i;
const alone = () => env.DB.prepare("UPDATE agents SET revoked_at = 1 WHERE revoked_at IS NULL").run();

beforeEach(async () => {
	for (const table of ["work", "items", "cvs", "names", "notes"]) await env.DB.prepare(`DELETE FROM ${table}`).run();
	await ai("/reset", {});
});

describe("without an assistant", () => {
	it("no page speaks of agents, whatever they did before", async () => {
		const cookie = await login();
		const e = await entry();
		const judged = await job();
		await env.DB.prepare("UPDATE jobs SET verdict = 'apply', verdict_line = 'Fits you', priority = 5 WHERE id = ?").bind(judged.id).run();
		await agent();
		expect(words(await html(cookie, `/jobs/${judged.id}`))).toMatch(/Verdict/);
		await alone();
		const pages = ["/", "/jobs", "/jobs?filter=submitted", "/jobs?filter=closed", "/jobs/new", `/jobs/${judged.id}`, `/jobs/${judged.id}/edit`, `/jobs/${judged.id}/status`, "/profile", "/profile/basics", `/profile/entries/${e.id}`, `/profile/entries/${e.id}/edit`, "/control", "/control/settings"];
		for (const path of pages) expect(words(await html(cookie, path)), path).not.toMatch(AGENTS);
		expect(words(await html(cookie, "/control/agents"))).toContain("Connect an assistant");
		await agent();
		expect(words(await html(cookie, "/"))).toContain("Control");
		expect(words(await html(cookie, `/jobs/${judged.id}`))).toContain("Fits you");
	});

	it("a title is enough, and applying is one press", async () => {
		await alone();
		const cookie = await login();
		const title = `Gardener ${unique()}`;
		const res = await send("/jobs/new", { id: uuid(), title }, cookie);
		expect(res.status).toBe(303);
		const path = res.headers.get("location")!;
		expect(await html(cookie, path)).toContain("I applied");
		expect((await send(`${path}/submitted`, {}, cookie)).status).toBe(303);
		expect(words(await html(cookie, path))).toMatch(/Applied/);
		expect(await ok(signIn(), "GET", path)).toMatchObject({ title, status: "submitted" });
		expect(words(await html(cookie, "/jobs?filter=submitted"))).toContain(title);
	});

	it("what only means something to an assistant waits unseen, and is there again with the next one", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		const asked = async () => (await ok(signIn(), "GET", "/today")).todo.map((i: { type: string }) => i.type);
		expect(await asked()).toContain("rewrite");
		await alone();
		expect(await asked()).not.toContain("rewrite");
		expect((await a.get()).items).toEqual([]);
		await agent();
		expect(await asked()).toContain("rewrite");
	});

	it("a note is a note: no AI reads it, also not later", async () => {
		await alone();
		const j = await job();
		const note = await ok(signIn(), "POST", `/jobs/${j.id}/notes`, { text: "Ask about the garden" });
		expect(note.waiting).toBe(false);
		await agent();
		expect((await ok(signIn(), "GET", `/jobs/${j.id}`)).notes).toMatchObject([{ text: "Ask about the garden", addedBy: "owner", waiting: false }]);
		expect(await (await ai("/steps")).json()).toEqual([]);
	});
});
