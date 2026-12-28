// Coco Jobs without an assistant: a job tracker that says nothing of what only assistants do, and forgets nothing.
import { env, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type { AppEnv } from "../src/lib";
import { runTasks } from "../src/cron";
import { act, agent, application, BASE, call, entry, job, lastActivity, ok, researched, signIn, undo, unique, uuid } from "./helpers";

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
const alone = () => env.DB.prepare("UPDATE jobs_agents SET revoked_at = 1 WHERE revoked_at IS NULL").run();

beforeEach(async () => {
	for (const table of ["jobs_work", "jobs_items", "jobs_cvs", "jobs_names", "jobs_notes"]) await env.DB.prepare(`DELETE FROM ${table}`).run();
	await ai("/reset", {});
});

describe("without an assistant", () => {
	it("no page speaks of agents, whatever they did before", async () => {
		const cookie = await login();
		const e = await entry();
		const judged = await job();
		await env.DB.prepare("UPDATE jobs_jobs SET verdict = 'apply', verdict_line = 'Fits you', priority = 5 WHERE id = ?").bind(judged.id).run();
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

describe("what is kept on a job", () => {
	const t = signIn();
	const DAY = 86_400_000;
	const get = (id: string) => ok(t, "GET", `/jobs/${id}`);
	const today = () => ok(t, "GET", "/today");
	const iso = (days: number) => new Date(Date.now() + days * DAY).toISOString().slice(0, 10);
	const back = async () => expect((await undo((await lastActivity()).id)).status).toBe(200);
	const e = env as unknown as AppEnv;

	it("the day of applying and of following up are the person's to choose", async () => {
		await alone();
		const [a, b] = [await job(), await job()];
		const sent = Date.now() - 10 * DAY;
		await ok(t, "POST", `/jobs/${a.id}/submitted`, { submittedAt: sent, followUpAt: null });
		expect(await get(a.id)).toMatchObject({ status: "submitted", submittedAt: sent, followUpAt: null });
		const later = Date.now() + 3 * DAY;
		expect(await ok(t, "PUT", `/jobs/${a.id}`, { submittedAt: sent + DAY, followUpAt: later })).toMatchObject({ submittedAt: sent + DAY, followUpAt: later });
		await back();
		expect(await get(a.id)).toMatchObject({ submittedAt: sent, followUpAt: null });
		const no = async (id: string, body: object, status: number) => expect((await call(t, "PUT", `/jobs/${id}`, body)).status, JSON.stringify(body)).toBe(status);
		await no(b.id, { submittedAt: sent }, 409);
		await no(b.id, { followUpAt: later }, 409);
		await no(a.id, { submittedAt: null }, 400);
		await no(a.id, { submittedAt: Date.now() + 5 * DAY }, 400);
		const { key } = await agent();
		expect((await call(key, "PUT", `/jobs/${a.id}`, { followUpAt: later })).status).toBe(400);
	});

	it("a follow-up is put off, chosen anew, and over with an answer", async () => {
		await alone();
		const j = await job();
		const asks = async () => (await today()).todo.filter((i: { type: string; job: { id: string } }) => i.type === "followup" && i.job.id === j.id);
		await ok(t, "POST", `/jobs/${j.id}/submitted`, { followUpAt: Date.now() - 1 });
		await runTasks(e, Date.now());
		const [item] = await asks();
		expect((await act(item.id, "later")).status).toBe(200);
		expect(await asks()).toEqual([]);
		expect((await get(j.id)).followUpAt).toBeGreaterThan(Date.now() + 6 * DAY);
		await runTasks(e, Date.now() + 8 * DAY);
		expect(await asks()).toHaveLength(1);
		await ok(t, "PUT", `/jobs/${j.id}`, { followUpAt: Date.now() + DAY });
		expect(await asks()).toEqual([]);
		await runTasks(e, Date.now() + 2 * DAY);
		expect(await asks()).toHaveLength(1);
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "interview" });
		expect(await asks()).toEqual([]);
		// Taking that back asks again.
		await back();
		await runTasks(e, Date.now() + 1000);
		expect(await asks()).toHaveLength(1);
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "interview" });
		await ok(t, "PUT", `/jobs/${j.id}`, { followUpAt: Date.now() - 1 });
		await runTasks(e, Date.now());
		expect(await asks()).toHaveLength(1);
	});

	it("deadlines and offers are on Today while they are due", async () => {
		await env.DB.prepare("UPDATE jobs_jobs SET deadline = NULL").run();
		await env.DB.prepare("UPDATE jobs_jobs SET status = 'closed' WHERE status = 'offer'").run();
		await alone();
		const [near, far, past, offer] = [await job({ deadline: iso(2) }), await job({ deadline: iso(5) }), await job({ deadline: iso(-1) }), await job()];
		await ok(t, "POST", "/jobs/status", { ids: [offer.id], status: "offer" });
		const due = async () => (await today()).top.map((i: { type: string; title: string; job: { id: string } }) => [i.type, i.title, i.job.id]);
		const offered = ["offer", "Answer the offer", offer.id];
		const passed = ["deadline", "The deadline has passed", past.id];
		expect(await due()).toEqual([offered, passed, ["deadline", "Apply in the next 2 days", near.id]]);
		expect((await get(near.id)).items).toMatchObject([{ id: `deadline:${near.id}`, data: { deadline: iso(2), url: near.url } }]);
		expect((await get(far.id)).items).toEqual([]);
		await ok(t, "POST", `/jobs/${near.id}/submitted`, {});
		expect(await due()).toEqual([offered, passed]);
		// With an assistant the deadlines are its to keep.
		await agent();
		expect(await due()).toEqual([offered]);
		await alone();

		expect((await act(`deadline:${past.id}`, "accept")).status).toBe(400);
		expect((await act(`offer:${far.id}`, "accept")).status).toBe(409);
		for (let i = 0; i < 2; i++) expect((await act(`deadline:${past.id}`, "dismiss")).status).toBe(200);
		expect((await act(`offer:${offer.id}`, "decline")).status).toBe(200);
		expect(await get(offer.id)).toMatchObject({ status: "closed", statusReason: "You declined the offer" });
		expect(await due()).toEqual([]);
		await back();
		expect(await due()).toEqual([offered]);
	});

	it("a phone hears of all days to come, and an added job can be taken back", async () => {
		await alone();
		const mine = async () => (await ok(t, "GET", "/reminders")).jobs;
		const before = (await mine()).length;
		const [far, sent] = [await job({ deadline: iso(20) }), await job({ deadline: iso(20) })];
		expect((await undo((await lastActivity()).id)).status).toBe(200);
		expect((await call(t, "GET", `/jobs/${sent.id}`)).status).toBe(404);
		await back();
		await ok(t, "POST", `/jobs/${sent.id}/submitted`, { followUpAt: 1_900_000_000_000 });
		await job();
		const all = await mine();
		expect(all).toHaveLength(before + 2);
		expect(all.slice(-2)).toMatchObject([{ id: far.id, deadline: iso(20), followUpAt: null }, { id: sent.id, deadline: null, followUpAt: 1_900_000_000_000 }]);
		await agent();
		expect((await mine()).map((x: { id: string }) => x.id)).not.toContain(far.id);
	});

	it("people are the person's own, beside those research found", async () => {
		await alone();
		const j = await job();
		await researched(j.id, 1, 1);
		const id = uuid();
		const sam = { id, name: "Sam", role: "Head gardener", link: "sam@example.com", facts: "" };
		for (const status of [201, 200]) expect((await call(t, "POST", `/jobs/${j.id}/people`, sam)).status).toBe(status);
		expect((await get(j.id)).contacts).toMatchObject([{ ...sam, own: true }, { name: "A. Example", own: false }]);
		expect(await ok(t, "PUT", `/people/${id}`, { facts: "Likes roses" })).toEqual({ ...sam, facts: "Likes roses" });
		await ok(t, "DELETE", `/people/${id}`);
		expect((await get(j.id)).contacts).toHaveLength(1);
		await back();
		expect((await get(j.id)).contacts[0]).toMatchObject({ name: "Sam", facts: "Likes roses" });
		expect((await call(t, "POST", `/jobs/${j.id}/people`, { name: " " })).status).toBe(400);
		expect((await call(t, "PUT", `/people/${uuid()}`, { name: "x" })).status).toBe(404);
	});

	it("a deleted job is nowhere, its address is free, and undo brings it back as it was", async () => {
		await alone();
		const j = await job({ deadline: iso(1) });
		const followUpAt = Date.now() + 2 * DAY;
		await ok(t, "POST", `/jobs/${j.id}/submitted`, { followUpAt });
		await ok(t, "POST", `/jobs/${j.id}/notes`, { text: "Ask about the garden" });
		await env.DB.prepare("INSERT INTO jobs_items (id, key, type, section, job_id, data, state, created_at) VALUES (?, ?, 'confirmed', 'update', ?, '{\"text\":\"x\"}', 'open', 1)").bind(uuid(), uuid(), j.id).run();
		const listed = async () => (await ok(t, "GET", `/jobs?filter=all&q=${j.company.split(" ")[1]}`)).jobs.map((x: { id: string }) => x.id);
		expect(await listed()).toEqual([j.id]);
		expect((await call(t, "POST", "/jobs/delete", { ids: [j.id, uuid()] })).status).toBe(404);
		expect(await listed()).toEqual([j.id]);
		await ok(t, "POST", "/jobs/delete", { ids: [j.id] });
		const deletedBy = (await lastActivity()).id;
		expect(await listed()).toEqual([]);
		for (const [method, path, body] of [["GET", `/jobs/${j.id}`], ["PUT", `/jobs/${j.id}`, { title: "x" }], ["POST", `/jobs/${j.id}/notes`, { text: "x" }], ["POST", "/jobs/delete", { ids: [j.id] }]] as const) expect((await call(t, method, path, body)).status, path).toBe(404);
		expect((await today()).updates).toEqual([]);

		const anew = await job({ url: j.url });
		expect(anew.id).not.toBe(j.id);
		expect(await undo(deletedBy)).toMatchObject({ status: 409, data: { error: expect.stringContaining("added again") } });
		await ok(t, "POST", "/jobs/delete", { ids: [anew.id] });
		expect((await undo(deletedBy)).status).toBe(200);
		expect(await get(j.id)).toMatchObject({ status: "submitted", followUpAt, url: j.url, deadline: iso(1), notes: [{ text: "Ask about the garden" }] });
		expect((await ok(t, "POST", "/jobs", { url: j.url })).duplicate).toBe(true);
		// The undo is undone: it is gone again.
		await back();
		expect(await listed()).toEqual([]);
	});

	it("deleting ends the work that waits for a job", async () => {
		await agent();
		const j = await job();
		await ok(t, "POST", "/jobs/delete", { ids: [j.id] });
		expect(await env.DB.prepare("SELECT status FROM jobs_work WHERE job_id = ?").bind(j.id).first("status")).toBe("cancelled");
		await back();
		expect(await get(j.id)).toMatchObject({ status: "found" });
		expect(await env.DB.prepare("SELECT COUNT(*) AS n FROM jobs_work WHERE job_id = ? AND status = 'waiting'").bind(j.id).first("n")).toBe(1);
	});

	it("the web page does all of it", async () => {
		await alone();
		const cookie = `${await login()}; zone=Asia/Yerevan`;
		const j = await job({ deadline: iso(1) });
		const path = `/jobs/${j.id}`;
		expect(words(await html(cookie, "/"))).toMatch(/Apply (by tomorrow|today)/);
		expect((await send(`${path}/people/new`, { id: uuid(), name: "Sam", role: "", link: "+1 555", facts: "" }, cookie)).status).toBe(303);
		const person = (await get(j.id)).contacts[0];
		expect(await html(cookie, path)).toContain(`${path}/people/${person.id}`);
		expect(await html(cookie, `${path}/people/${person.id}`)).toContain("Remove this person");
		expect((await send(`${path}/people/${person.id}`, { name: "Sam", role: "Boss", link: "", facts: "" }, cookie)).status).toBe(303);
		expect((await get(j.id)).contacts).toMatchObject([{ role: "Boss" }]);
		await send(`${path}/submitted`, {}, cookie);
		const { submittedAt } = await get(j.id);
		const edit = await html(cookie, `${path}/edit`);
		expect(edit).toContain('name="followUpAt"');
		const facts = { title: j.title, company: j.company, location: "", salary: "", deadline: iso(1), url: j.url, posting: "x" };
		const shown = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Yerevan" }).format(submittedAt);
		expect((await send(`${path}/edit`, { ...facts, submittedAt: shown, followUpAt: "2030-05-06" }, cookie)).status).toBe(303);
		expect(await get(j.id)).toMatchObject({ submittedAt, followUpAt: Date.parse("2030-05-06T05:00Z") });
		await send(`${path}/edit`, { ...facts, submittedAt: "2026-01-02", followUpAt: "" }, cookie);
		expect(await get(j.id)).toMatchObject({ submittedAt: Date.parse("2026-01-02T08:00Z"), followUpAt: null });
		expect((await send(`${path}/people/${person.id}/delete`, {}, cookie)).status).toBe(303);
		expect((await send(`${path}/delete`, {}, cookie)).headers.get("location")).toMatch(/^\/jobs(\?|$)/);
		expect((await call(t, "GET", path)).status).toBe(404);
	});
});
