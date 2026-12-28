import { env, SELF } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { SYSTEM } from "../src/caller";
import { commit, Conflict } from "../src/db";
import { jobRow, urlKey } from "../src/jobs/facts";
import { apply, plan, STATUSES, type Status } from "../src/jobs/status";
import type { AppEnv } from "../src/lib";
import { agent, BASE, call, job, lastActivity, ok, posting, researched, signIn, undo, unique, uuid, workFor } from "./helpers";

const t = signIn();
const status = (ids: string[], to: string, reason?: string, token = t) => call(token, "POST", "/jobs/status", { ids, status: to, reason });
const set = async (id: string, to: string, reason?: string) => expect((await status([id], to, reason)).data).toEqual({ changed: 1 });
const get = (id: string) => ok(t, "GET", `/jobs/${id}`);
const count = (sql: string, ...binds: unknown[]) => env.DB.prepare(`SELECT COUNT(*) AS n FROM ${sql}`).bind(...binds).first<number>("n");
const openWork = async (id: string) =>
	(await env.DB.prepare("SELECT kind FROM jobs_work WHERE status IN ('waiting', 'claimed', 'failed') AND (job_id = ?1 OR company_id = (SELECT company_id FROM jobs_jobs WHERE id = ?1)) ORDER BY kind").bind(id).all<{ kind: string }>()).results.map((w) => w.kind);
const items = async (id: string, state = "open") => (await env.DB.prepare("SELECT type FROM jobs_items WHERE job_id = ? AND state = ? ORDER BY type").bind(id, state).all<{ type: string }>()).results.map((i) => i.type);
/** A CV with one bullet of this author. */
async function withCv(id: string, author = "owner") {
	const [entry, bullet] = [uuid(), uuid()];
	await env.DB.batch([
		env.DB.prepare("INSERT INTO jobs_entries (id, type, on_cv, data, created_at, updated_at) VALUES (?, 'project', 1, '{\"title\":\"Maps\"}', 1, 1)").bind(entry),
		env.DB.prepare("INSERT INTO jobs_bullets (id, entry_id, text, author, created_at, updated_at) VALUES (?, ?, 'Built it', ?, 1, 1)").bind(bullet, entry, author),
		env.DB.prepare("INSERT INTO jobs_cvs (job_id, entries, updated_at) VALUES (?, ?, 1)").bind(id, JSON.stringify([{ id: entry, bullets: [bullet] }])),
		env.DB.prepare("UPDATE jobs_work SET status = 'done' WHERE job_id = ? AND kind = 'write'").bind(id),
	]);
	return { entry, bullet };
}

describe("addresses", () => {
	it("are the same without tracking, a trailing slash and the case of the host", () => {
		const key = urlKey("https://jobs.example.com/a?id=1");
		for (const same of ["https://JOBS.example.com/a?id=1", "https://jobs.example.com/a/?id=1", "https://jobs.example.com/a?utm_source=x&id=1&gclid=1&fbclid=2&UTM_medium=y"]) expect(urlKey(same), same).toBe(key);
		for (const other of ["https://jobs.example.com/A?id=1", "https://jobs.example.com/a?id=2", "https://example.com/a?id=1", "https://jobs.example.com/a?id=1#b"]) expect(urlKey(other), other).not.toBe(key);
		expect(urlKey("https://example.com/")).toBe(urlKey("https://example.com?utm_id=3"));
	});
});

describe("saving a job", () => {
	it("keeps what an agent sends, says unknown for the rest, and starts Judge", async () => {
		const a = await agent(["manage"]);
		const { run } = await ok(a.key, "POST", "/runs", { key: "one", purpose: "Morning round" });
		const sent = posting({ postedOn: "2026-12-20", deadline: "unknown", runId: run.id });
		const r = await call(a.key, "POST", "/jobs", sent);
		expect(r.status).toBe(201);
		expect(r.data.duplicate).toBe(false);
		const { runId: _, deadline: __, ...facts } = sent as Record<string, unknown>;
		expect(await get(r.data.job.id)).toMatchObject({ ...facts, deadline: null, salary: "unknown", language: "unknown", visa: "unknown", status: "found", verdict: null, needsDetails: false, foundBy: a.name, run: { id: run.id, purpose: "Morning round" }, nextStep: "An agent judges it next." });
		expect(await lastActivity()).toMatchObject({ action: "job.add", kind: "found", runId: run.id, canUndo: false, summary: `Found Engineer, ${sent.company}` });
		expect(await openWork(r.data.job.id)).toEqual(["judge"]);
		// What it may not open isn't told to the agent.
		expect(r.data.job).not.toHaveProperty("activity");
		expect(r.data.job).not.toHaveProperty("items");
	});

	it("answers an agent that only adds jobs what the list says, not the whole job", async () => {
		const { key } = await agent(["search"]);
		const { job: mine } = await ok(key, "POST", "/jobs", posting());
		expect(Object.keys(mine).sort()).toEqual(["company", "createdAt", "id", "interviewed", "location", "needsDetails", "postedOn", "priority", "salary", "status", "statusReason", "submittedAt", "title", "url", "verdict", "verdictLine"]);
	});

	it("tells an agent everything that is missing or wrong", async () => {
		const { key } = await agent(["search"]);
		const error = async (body: object) => {
			const r = await call(key, "POST", "/jobs", body);
			expect(r.status).toBe(400);
			return r.data.error;
		};
		expect(await error({ url: "https://example.com/1", title: "x", source: "" })).toMatch(/^Missing: company, location, posting, source\./);
		expect(await error(posting({ company: "Unknown" }))).toContain(`company can't be "unknown"`);
		expect(await error(posting({ postedOn: "yesterday" }))).toContain("must be a date like 2026-09-30");
		expect(await error(posting({ url: "example.com" }))).toContain("must be a web address");
		expect(await error(posting({ id: uuid() }))).toContain("Leave id out");
		expect(await error(posting({ wage: 1 }))).toContain('has no field "wage"');
	});

	it("drops the same address, also when it is sent many times at once", async () => {
		const { key } = await agent(["search"]);
		const sent = posting();
		const all = await Promise.all(Array.from({ length: 5 }, (_, i) => call(key, "POST", "/jobs", { ...sent, title: `Engineer ${i}`, url: `${sent.url}/?utm_campaign=${i}` })));
		expect(all.map((r) => r.status).sort()).toEqual([200, 200, 200, 200, 201]);
		expect(new Set(all.map((r) => r.data.job.id)).size).toBe(1);
		expect(all.filter((r) => r.data.duplicate)).toHaveLength(4);
		const { id } = all[0].data.job;
		expect(await count("jobs_work WHERE job_id = ?", id)).toBe(1);
		expect(await count("jobs_activity WHERE job_id = ?", id)).toBe(1);
	});

	it("without an address drops the same company, title and posting", async () => {
		const { url: _, ...text } = posting();
		const add = (over: object = {}) => call(t, "POST", "/jobs", { ...text, ...over });
		const both = await Promise.all([add(), add()]);
		expect(both.map((r) => r.status).sort()).toEqual([200, 201]);
		expect((await add({ company: ` ${text.company.toUpperCase()}` })).data.duplicate).toBe(true);
		for (const other of [{ title: "Lead" }, { company: `Else ${unique()}` }, { posting: unique() }]) expect((await add(other)).status).toBe(201);
	});

	it("takes a bare link or a bare posting from the owner, once", async () => {
		const url = `https://example.com/${unique()}`;
		const link = await call(t, "POST", "/jobs", { url });
		expect(link.data.job).toMatchObject({ title: "", company: "", posting: "", needsDetails: true, url });
		expect((await lastActivity()).summary).toBe("Added a job at example.com");
		const words = `A posting ${unique()}`;
		const first = await call(t, "POST", "/jobs", { url: null, posting: words });
		expect(first.data.job).toMatchObject({ url: null, posting: words, needsDetails: true });
		expect((await call(t, "POST", "/jobs", { posting: words })).data).toMatchObject({ duplicate: true, job: { id: first.data.job.id } });
		expect((await call(t, "POST", "/jobs", {})).data.error).toBe("Give the title of the job, its company, its link or the text of its ad");
	});

	it("answers a retry of the owner's app without calling it a duplicate", async () => {
		const [id, url] = [uuid(), `https://example.com/${unique()}`];
		expect(await call(t, "POST", "/jobs", { id, url })).toMatchObject({ status: 201, data: { duplicate: false, job: { id } } });
		expect(await call(t, "POST", "/jobs", { id, url })).toMatchObject({ status: 200, data: { duplicate: false, job: { id } } });
		expect(await call(t, "POST", "/jobs", { id: uuid(), url })).toMatchObject({ status: 200, data: { duplicate: true, job: { id } } });
	});
});

describe("the list", () => {
	it("tells what runs from what was only collected, the nearest to an end first", async () => {
		const word = `Gyumri${unique()}`;
		const [found, waits, begun, sent, talking, no] = [await job({ location: word }), await job({ location: word }), await job({ location: word }), await job({ location: word }), await job({ location: word }), await job({ location: word })];
		for (const j of [waits, begun]) await set(j.id, "preparing");
		await withCv(begun.id);
		for (const j of [sent, talking, no]) await set(j.id, "submitted");
		await set(talking.id, "interview");
		await set(no.id, "rejected");
		const list = async (filter: string) => (await ok(t, "GET", `/jobs?filter=${filter}&q=${word}`)).jobs.map((j: { id: string }) => j.id);
		expect(await list("running")).toEqual([talking.id, begun.id, sent.id]);
		expect((await list("collected")).sort()).toEqual([found.id, waits.id].sort());
		expect((await ok(t, "GET", `/jobs?q=${word}`)).counts).toEqual({ running: 3, collected: 2, active: 3, submitted: 2, skipped: 0, closed: 1, all: 6 });
	});

	it("pages without overlap, finds folded words and counts every tab", async () => {
		const word = `Zürich${unique()}`;
		const ids: string[] = [];
		for (let i = 0; i < 53; i++) ids.push((await job({ location: word })).id);
		await set(ids[0], "skipped");
		await set(ids[1], "submitted");
		await set(ids[2], "rejected");
		const q = encodeURIComponent(word.replace("ü", "u").toUpperCase());
		const first = await ok(t, "GET", `/jobs?q=${q}`);
		expect(first.counts).toEqual({ running: 1, collected: 50, active: 50, submitted: 1, skipped: 1, closed: 1, all: 53 });
		expect(first.next).toBeNull();
		expect(first.jobs.map((j: { id: string }) => j.id).sort()).toEqual(ids.slice(3).sort());
		expect((await ok(t, "GET", `/jobs?filter=closed&q=${q}`)).jobs.map((j: { id: string }) => j.id)).toEqual([ids[2]]);
		const page = await ok(t, "GET", "/jobs");
		expect(page.jobs).toHaveLength(50);
		const seen: string[] = page.jobs.map((j: { id: string }) => j.id);
		for (let next = page.next; next; ) {
			const more = await ok(t, "GET", `/jobs?cursor=${next}`);
			seen.push(...more.jobs.map((j: { id: string }) => j.id));
			next = more.next;
		}
		expect(new Set(seen).size).toBe(seen.length);
		expect(seen).toHaveLength(page.counts.active);
		for (const bad of ["filter=everything", "cursor=x"]) expect((await call(t, "GET", `/jobs?${bad}`)).status).toBe(400);
	}, 60_000);
});

describe("editing", () => {
	it("refuses another job's address and tells which job", async () => {
		const [a, b] = [await job(), await job()];
		const r = await call(t, "PUT", `/jobs/${a.id}`, { url: `${b.url}/?utm_source=x` });
		expect(r.status).toBe(409);
		expect(r.data.error).toContain(b.id);
		const old = a.url;
		await ok(t, "PUT", `/jobs/${a.id}`, { url: `${a.url}/new` });
		const { id } = await lastActivity();
		// Taken in the meantime: the undo can't have it back.
		await job({ url: old });
		expect((await undo(id)).status).toBe(409);
	});

	it("changes nothing and writes nothing when all is as before", async () => {
		const j = await job();
		const { id } = await lastActivity();
		await ok(t, "PUT", `/jobs/${j.id}`, { title: j.title, company: j.company, posting: j.posting, url: j.url });
		expect((await lastActivity()).id).toBe(id);
	});

	it("keeps the company while it is researched, and what an application rests on", async () => {
		const { job: j } = await ok(t, "POST", "/jobs", { url: `https://example.com/${unique()}` });
		await ok(t, "PUT", `/jobs/${j.id}`, { company: `C ${unique()}`, title: "T", posting: "P" });
		const { id } = await lastActivity();
		expect((await get(j.id)).needsDetails).toBe(false);
		await set(j.id, "shortlisted");
		expect((await call(t, "PUT", `/jobs/${j.id}`, { company: "Other" })).data.error).toContain("being researched");
		expect((await undo(id)).status).toBe(409);
		await set(j.id, "preparing");
		expect((await undo(id)).data.error).toContain("needs its company");
		await set(j.id, "found");
		expect((await undo(id)).status).toBe(200);
		expect((await get(j.id)).needsDetails).toBe(true);
	});
});

describe("X-Activity", () => {
	const put = (path: string, body: object, token = t) => SELF.fetch(`${BASE}/api${path}`, { method: path.endsWith("status") ? "POST" : "PUT", headers: { "content-type": "application/json", authorization: `Bearer ${token}` }, body: JSON.stringify(body) });

	it("names what the owner can undo, and only that", async () => {
		const [a, b] = [await job(), await job()];
		const edit = await put(`/jobs/${a.id}`, { title: "Lead" });
		expect(edit.headers.get("x-activity")).toBe(String((await lastActivity()).id));
		expect((await put(`/jobs/${a.id}`, { title: "Lead" })).headers.has("x-activity")).toBe(false);
		const both = (await put("/jobs/status", { ids: [a.id, b.id], status: "skipped" })).headers.get("x-activity")!.split(",").map(Number);
		expect(both).toHaveLength(2);
		expect(both[1]).toBeGreaterThan(both[0]);
		for (const id of both) expect((await undo(id)).status).toBe(200);
		expect((await put("/jobs/status", { ids: [a.id], status: "submitted" })).headers.has("x-activity")).toBe(false);
		expect((await put(`/jobs/${b.id}`, { title: "Head" }, (await agent(["manage"])).key)).headers.has("x-activity")).toBe(false);
	});
});

describe("statuses", () => {
	beforeAll(() => ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel" }));

	it("found: Judge work; a job that has its verdict goes on", async () => {
		const j = await job();
		await set(j.id, "skipped", "Too far");
		expect(await openWork(j.id)).toEqual([]);
		expect(await get(j.id)).toMatchObject({ status: "skipped", statusReason: "Too far" });
		expect(await lastActivity()).toMatchObject({ kind: "skipped", summary: `Skipped Engineer, ${j.company}: Too far` });
		await set(j.id, "found");
		expect(await openWork(j.id)).toEqual(["judge"]);
		await env.DB.prepare("UPDATE jobs_jobs SET verdict = 'skip' WHERE id = ?").bind(j.id).run();
		await set(j.id, "skipped");
		await set(j.id, "found");
		expect([(await get(j.id)).status, await openWork(j.id)]).toEqual(["shortlisted", ["research"]]);
	});

	it("shortlisted: research, or straight on when there is some from the last 30 days", async () => {
		const [fresh, old, none] = [await job(), await job(), await job()];
		await researched(fresh.id, 29);
		await researched(old.id, 31);
		expect((await status([fresh.id, old.id, none.id], "shortlisted")).data).toEqual({ changed: 3 });
		expect([(await get(fresh.id)).status, await openWork(fresh.id)]).toEqual(["preparing", ["write"]]);
		for (const j of [old, none]) expect([(await get(j.id)).status, await openWork(j.id)]).toEqual(["shortlisted", ["research"]]);
		// Approving again changes nothing.
		expect((await status([fresh.id, old.id, none.id], "shortlisted")).data).toEqual({ changed: 0 });
	});

	it("research stays while another job of the company waits for it", async () => {
		const a = await job();
		const b = await job({ company: a.company });
		await status([a.id, b.id], "shortlisted");
		expect(await openWork(a.id)).toEqual(["research"]);
		await set(a.id, "closed");
		expect(await openWork(b.id)).toEqual(["research"]);
		await set(b.id, "closed");
		expect(await openWork(b.id)).toEqual([]);
	});

	it("nothing can be prepared for a job nobody knows", async () => {
		const { job: j } = await ok(t, "POST", "/jobs", { url: `https://example.com/${unique()}` });
		for (const to of ["shortlisted", "preparing", "ready"]) expect((await status([j.id], to)).data.error).toContain("isn't known yet");
		await set(j.id, "skipped");
	});

	it("ready: says what is missing, then asks to submit", async () => {
		await ok(t, "PUT", "/profile/basics", { name: "" });
		const j = await job();
		await set(j.id, "preparing");
		expect(await status([j.id], "ready")).toMatchObject({ status: 409, data: { error: `Engineer, ${j.company} can't be ready yet: it has no CV; its Write work isn't done` } });
		const { bullet } = await withCv(j.id, "ai");
		expect((await status([j.id], "ready")).data.error).toContain("bullets the owner hasn't rewritten");
		await env.DB.prepare("UPDATE jobs_bullets SET author = 'owner' WHERE id = ?").bind(bullet).run();
		await env.DB.prepare("INSERT INTO jobs_answers (id, job_id, position, question, text, author, updated_at) VALUES (?, ?, 0, 'Q', 'A', 'ai', 1)").bind(uuid(), j.id).run();
		expect((await status([j.id], "ready")).data.error).toContain("form answers");
		await env.DB.prepare("UPDATE jobs_answers SET author = 'owner' WHERE job_id = ?").bind(j.id).run();
		expect((await status([j.id], "ready")).data.error).toContain("the PDF of its CV can't be made. The basics have no name");
		await env.DB.prepare("UPDATE jobs_basics SET name = 'Mika Beispiel'").run();
		await env.DB.prepare("UPDATE jobs_cvs SET pdf_as_of = NULL").run();
		await set(j.id, "ready");
		expect(await items(j.id)).toEqual(["submit"]);
		const full = await get(j.id);
		expect(full).toMatchObject({ cv: { intro: null, entries: [{ heading: "Maps", bullets: [{ text: "Built it", author: "owner" }] }], pdf: { hash: expect.stringMatching(/^[0-9a-f]{64}$/), size: expect.any(Number) } }, answers: [{ question: "Q", text: "A", author: "owner", draft: null }] });
		expect(full.items).toMatchObject([{ type: "submit", section: "todo", job: { id: j.id, company: j.company } }]);
		// An entry that is taken off CVs is off this one, until it is sent.
		const { id: entryId } = full.cv.entries[0];
		await ok(t, "PUT", `/profile/entries/${entryId}`, { onCv: false });
		expect((await get(j.id)).cv.entries).toEqual([]);
		await ok(t, "PUT", `/profile/entries/${entryId}`, { onCv: true });
		// One that isn't complete keeps all of them from changing.
		const other = await job();
		expect((await status([j.id, other.id], "ready")).status).toBe(409);
	});

	it("submitted: a message per contact, a follow-up in 7 days, and no undo", async () => {
		const j = await job();
		await researched(j.id, 1, 2);
		await set(j.id, "preparing");
		await withCv(j.id);
		await set(j.id, "ready");
		expect((await call(t, "POST", `/jobs/${j.id}/submitted`, {})).data).toEqual({ ok: true });
		expect((await call(t, "POST", `/jobs/${j.id}/submitted`, {})).data).toEqual({ ok: true });
		const sent = await get(j.id);
		expect(sent.submittedAt).toBeGreaterThan(Date.now() - 60_000);
		expect(sent.followUpAt - sent.submittedAt).toBe(7 * 86_400_000);
		expect([await items(j.id), await items(j.id, "done")]).toEqual([["message", "message"], ["submit"]]);
		expect(sent.activity[0]).toMatchObject({ summary: `Submitted Engineer, ${j.company}`, canUndo: false });
		expect((await undo(sent.activity[0].id)).status).toBe(409);

		await set(j.id, "interview");
		expect(await get(j.id)).toMatchObject({ submittedAt: sent.submittedAt, followUpAt: null });
		expect(await items(j.id)).toEqual(["prepare"]);
		// Undoing that puts the day it was sent back, and the timer.
		expect((await undo((await lastActivity()).id)).status).toBe(200);
		expect(await get(j.id)).toMatchObject({ status: "submitted", submittedAt: sent.submittedAt, followUpAt: sent.followUpAt });
		expect(await items(j.id)).toEqual(["message", "message"]);

		await set(j.id, "ready");
		expect(await get(j.id)).toMatchObject({ submittedAt: null, followUpAt: null });
		expect(await items(j.id)).toEqual(["submit"]);
	});

	it("interview and rejected make an update when an agent says so", async () => {
		const { key } = await agent(["manage"]);
		const [mine, theirs] = [await job(), await job()];
		await status([mine.id, theirs.id], "submitted");
		await set(mine.id, "interview");
		expect(await items(mine.id)).toEqual(["prepare"]);
		expect((await status([theirs.id], "interview", "Monday at 10", key)).status).toBe(200);
		expect(await items(theirs.id)).toEqual(["interview", "prepare"]);
		expect((await get(theirs.id)).items.find((i: { type: string }) => i.type === "interview").data.text).toBe("Monday at 10");
		expect((await status([theirs.id], "rejected", undefined, key)).status).toBe(200);
		expect(await items(theirs.id)).toEqual(["rejected"]);
		await status([mine.id], "rejected");
		expect(await items(mine.id)).toEqual([]);
	});

	it("can go from anywhere to anywhere the owner wants, and leaves no work or to-do of another stage", async () => {
		const belongs: Record<string, string[]> = { found: ["judge"], shortlisted: ["research"], preparing: ["write"] };
		const j = await job();
		await withCv(j.id);
		for (const from of STATUSES) {
			for (const to of STATUSES.filter((s) => s !== from)) {
				for (const s of [from, to]) {
					await env.DB.prepare("UPDATE jobs_work SET status = 'done' WHERE job_id = ? AND kind = 'write' AND status = 'waiting'").bind(j.id).run();
					expect((await status([j.id], s)).status, `${from} to ${to}`).toBe(200);
				}
				expect((await get(j.id)).status).toBe(to);
				expect(await openWork(j.id), `${from} to ${to}`).toEqual(belongs[to] ?? []);
				expect(await items(j.id), `${from} to ${to}`).toEqual({ ready: ["submit"], interview: ["prepare"] }[to as string] ?? []);
			}
		}
	}, 60_000);

	it("only one of two at the same time takes effect", async () => {
		for (let i = 0; i < 5; i++) {
			const j = await job();
			const both = await Promise.all([status([j.id], "skipped"), status([j.id], "closed")]);
			const { activity } = await ok(t, "GET", `/activity?job=${j.id}`);
			// Either they met and one was refused, or one came after the other and both are in the history.
			expect(activity.filter((a: { action: string }) => a.action === "job.status")).toHaveLength(both.filter((r) => r.status === 200).length);
		}
	});

	it("writes nothing when a job, or the research about its company, changed since it was looked at", async () => {
		const e = env as unknown as AppEnv;
		const [a, b, c] = [await job(), await job(), await job()];
		const planned = async (id: string, to: Status) => {
			const at = Date.now();
			return apply(e, SYSTEM, await plan(e, SYSTEM, [await jobRow(e, id)], to, {}, at), at);
		};
		const together = [...(await planned(a.id, "closed")), ...(await planned(b.id, "closed"))];
		await set(b.id, "skipped");
		await expect(commit(e, together)).rejects.toBeInstanceOf(Conflict);
		expect((await get(a.id)).status).toBe("found");
		const approve = await planned(c.id, "shortlisted");
		await researched(c.id);
		await expect(commit(e, approve)).rejects.toBeInstanceOf(Conflict);
		expect((await get(c.id)).status).toBe("found");
	});

	it("many at once change together or not at all", async () => {
		const jobs = await Promise.all(Array.from({ length: 100 }, () => job()));
		const ids = jobs.map((j) => j.id);
		expect((await status([...ids.slice(1), uuid()], "skipped")).status).toBe(404);
		expect((await get(ids[1])).status).toBe("found");
		expect((await status(ids, "skipped", "Not now")).data).toEqual({ changed: 100 });
		expect(await count("jobs_work WHERE status = 'waiting' AND job_id IN (SELECT value FROM json_each(?))", JSON.stringify(ids))).toBe(0);
		expect((await status([...ids, uuid()], "found")).data.error).toContain("at most 100");
		expect((await status([], "found")).status).toBe(400);
	}, 60_000);
});

describe("undoing a status", () => {
	it("goes back through the same rules", async () => {
		const j = await job();
		await set(j.id, "skipped", "No");
		const { id } = await lastActivity();
		expect((await undo(id)).data.activity).toMatchObject({ action: "job.undo", before: { status: "skipped", statusReason: "No" }, after: { status: "found", statusReason: "" } });
		expect(await openWork(j.id)).toEqual(["judge"]);
		const redone = await undo((await lastActivity()).id);
		expect(redone.data.activity.action).toBe("job.redo");
		expect(await get(j.id)).toMatchObject({ status: "skipped", statusReason: "No" });
		expect(await openWork(j.id)).toEqual([]);
	});

	it("is refused when the status changed since, or nothing would come of it", async () => {
		const j = await job();
		await set(j.id, "shortlisted");
		const approved = await lastActivity();
		await set(j.id, "preparing");
		const moved = await lastActivity();
		expect((await undo(approved.id)).data.error).toContain("changed since then");
		await researched(j.id);
		expect((await undo(moved.id)).data.error).toContain("has been researched");
		expect((await get(j.id)).status).toBe("preparing");
	});
});

describe("an agent with manage", () => {
	it("never marks anything submitted, by no way", async () => {
		const { key } = await agent();
		const [a, b] = [await job(), await job()];
		expect(await status([a.id], "submitted", undefined, key)).toEqual({ status: 403, data: { error: "Only the owner can mark a job submitted" } });
		expect((await status([a.id, b.id], "submitted", "really", key)).status).toBe(403);
		expect((await call(key, "POST", `/jobs/${a.id}/submitted`, {})).status).toBe(403);
		expect((await call(key, "PUT", `/jobs/${a.id}`, { status: "submitted" })).status).toBe(400);
		expect((await call(key, "PUT", `/jobs/${a.id}`, { submittedAt: 1 })).status).toBe(400);
		expect((await call(key, "POST", "/jobs", posting({ status: "submitted" }))).status).toBe(400);
		// Nor through undoing what the owner did afterwards.
		await set(a.id, "submitted");
		await set(a.id, "closed");
		expect((await undo((await lastActivity()).id)).status).toBe(200);
		await set(a.id, "closed");
		expect((await call(key, "POST", `/activity/${(await lastActivity()).id}/undo`)).status).toBe(403);
		expect((await get(b.id)).status).toBe("found");
	});

	it("can't take an application back, only report what came of it", async () => {
		const { key } = await agent();
		const j = await job();
		await set(j.id, "submitted");
		for (const to of ["found", "skipped", "shortlisted", "preparing", "ready"]) expect((await status([j.id], to, "x", key)).status, to).toBe(403);
		for (const to of ["interview", "offer", "rejected", "closed"]) expect((await status([j.id], to, undefined, key)).status, to).toBe(200);
		// Still not, now that it is closed.
		expect((await status([j.id], "found", undefined, key)).status).toBe(403);
	});

	it("gives a reason for every skip", async () => {
		const { key } = await agent(["manage"]);
		const j = await job();
		expect((await status([j.id], "skipped", " ", key)).data.error).toBe("reason is missing: say why the job is skipped");
		expect((await status([j.id], "skipped", "On site only", key)).status).toBe(200);
	});
});

describe("notes", () => {
	it("are added by any agent, once, and changed only by who wrote them", async () => {
		const [a, b] = [await agent(["search"]), await agent(["manage"])];
		const j = await job();
		const add = (token: string, text = "Asks for a car") => call(token, "POST", `/jobs/${j.id}/notes`, { text });
		const many = await Promise.all([add(a.key), add(a.key), add(a.key)]);
		expect(many.map((r) => r.status).sort()).toEqual([200, 200, 201]);
		expect(many[1].data).toEqual(many[0].data);
		const mine = await add(b.key, "By me");
		const owners = await ok(t, "POST", `/jobs/${j.id}/notes`, { id: uuid(), text: "By the owner" });
		expect((await get(j.id)).notes.map((n: { addedBy: string }) => n.addedBy)).toEqual([a.name, b.name, "owner"]);
		for (const id of [many[0].data.id, owners.id]) {
			expect((await call(b.key, "PUT", `/notes/${id}`, { text: "x" })).status).toBe(403);
			expect((await call(b.key, "DELETE", `/notes/${id}`)).status).toBe(403);
		}
		expect((await ok(b.key, "PUT", `/notes/${mine.data.id}`, { text: "Better" })).text).toBe("Better");
		await ok(b.key, "DELETE", `/notes/${mine.data.id}`);
		expect((await call(b.key, "DELETE", `/notes/${mine.data.id}`)).status).toBe(404);
		expect((await call(a.key, "POST", `/jobs/${uuid()}/notes`, { text: "x" })).data.error).toBe("No such job");
		expect((await workFor("judge", j.id)).status).toBe("waiting");
	});
});
