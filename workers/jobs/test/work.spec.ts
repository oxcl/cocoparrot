import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type { Right } from "../src/caller";
import { runTasks } from "../src/cron";
import { commit, Conflict } from "../src/db";
import type { AppEnv } from "../src/lib";
import { KINDS } from "../src/work/claims";
import { SELECT_WORK, type WorkRow } from "../src/work/lifecycle";
import { agent, call, capturePushes, entry, job, JOB, lastActivity, material, ok, phone, posting, send, signIn, undo, unique, uuid, workFor } from "./helpers";

const t = signIn();
const get = (id: string) => ok(t, "GET", `/jobs/${id}`);
const claim = (key: string, id: string) => call(key, "POST", `/work/${id}/claim`);
const complete = (key: string, id: string, body: object) => call(key, "POST", `/work/${id}/complete`, body);
const release = (key: string, id: string, body: object) => call(key, "POST", `/work/${id}/release`, body);
/** The claim runs out: two hours pass. */
const runOut = (id: string) => env.DB.prepare("UPDATE work SET expires_at = 1 WHERE id = ? AND status = 'claimed'").bind(id).run();
const APPLY = { verdict: "apply", line: "Fits", priority: 4, reasons: ["TypeScript"] };
const RESEARCH = KINDS.research.example;

/** Claims the open work of a kind for a job. */
async function taken(kind: Right, jobId: string, key?: string) {
	const by = key ?? (await agent([kind])).key;
	const { id } = await workFor(kind, jobId);
	const r = await claim(by, id);
	expect(r.status, JSON.stringify(r.data)).toBe(200);
	return { key: by, id, claim: r.data.claim as string, data: r.data };
}

describe("the list of work", () => {
	it("has only what the key may do, the freshest job first", async () => {
		const [old, fresh] = [await job({ postedOn: "2099-01-01" }), await job({ postedOn: "2099-01-02" })];
		const { key } = await agent(["judge"]);
		const { work } = await ok(key, "GET", "/work");
		expect(work.slice(0, 2).map((w: { job: { id: string } }) => w.job.id)).toEqual([fresh.id, old.id]);
		expect(work[0]).toEqual({ id: (await workFor("judge", fresh.id)).id, kind: "judge", job: { id: fresh.id, title: "Engineer", company: fresh.company }, company: fresh.company, createdAt: expect.any(Number), attempts: 0 });
		expect((await ok((await agent(["research"])).key, "GET", "/work")).work.every((w: { kind: string }) => w.kind === "research")).toBe(true);
		const { id } = await workFor("judge", old.id);
		expect((await claim((await agent(["research", "manage"])).key, id)).data.error).toContain("needs the right judge");
		await ok(key, "POST", `/work/${id}/claim`);
		expect((await ok(key, "GET", "/work")).work.some((w: { id: string }) => w.id === id)).toBe(false);
	});

	it("isn't done by the owner", async () => {
		const { id } = await workFor("judge", (await job()).id);
		expect((await claim(t, id)).status).toBe(403);
		expect((await call(t, "POST", "/runs", { key: "x", purpose: "y" })).status).toBe(403);
	});
});

describe("claiming", () => {
	it("gives the work to one of two agents asking at once", async () => {
		const [a, b] = [await agent(["judge"]), await agent(["judge"])];
		for (let i = 0; i < 5; i++) {
			const { id } = await workFor("judge", (await job()).id);
			const both = await Promise.all([claim(a.key, id), claim(b.key, id)]);
			expect(both.map((r) => r.status).sort()).toEqual([200, 409]);
			expect(both.find((r) => r.status === 409)!.data.error).toContain("Another agent is on this work until");
		}
	});

	it("answers the same claim to the agent that holds it, however often it asks", async () => {
		const { key } = await agent(["judge"]);
		const { id } = await workFor("judge", (await job()).id);
		const all = await Promise.all([claim(key, id), claim(key, id), claim(key, id)]);
		expect(all.map((r) => r.status)).toEqual([200, 200, 200]);
		expect(new Set(all.map((r) => `${r.data.claim} ${r.data.expiresAt}`)).size).toBe(1);
		expect(all[0].data.expiresAt).toBeGreaterThan(Date.now() + 119 * 60_000);
	});

	it("says what became of work that can't be claimed", async () => {
		const { key } = await agent(["judge"]);
		const j = await job();
		const { id } = await workFor("judge", j.id);
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "closed" });
		expect((await claim(key, id)).data.error).toContain("isn't needed any more");
		expect((await claim(key, uuid())).status).toBe(404);
		const done = await taken("judge", (await job()).id);
		await complete(done.key, done.id, { claim: done.claim, ...APPLY });
		expect((await claim(key, done.id)).data.error).toContain("done already");
	});
});

describe("claims that run out", () => {
	it("go back to waiting; the late result is refused, a new claim works", async () => {
		const j = await job();
		const first = await taken("judge", j.id);
		await runOut(first.id);
		const late = await complete(first.key, first.id, { claim: first.claim, ...APPLY });
		expect(late.status).toBe(409);
		expect(late.data.error).toContain("Claim the work again");
		expect(await workFor("judge", j.id)).toMatchObject({ status: "waiting", attempts: 1 });
		expect((await get(j.id)).status).toBe("found");
		expect((await ok(t, "GET", `/activity?job=${j.id}&filter=errors`)).activity).toMatchObject([{ actor: "system", action: "work.fail" }]);

		const second = await taken("judge", j.id);
		expect(second.claim).not.toBe(first.claim);
		expect((await complete(first.key, first.id, { claim: first.claim, ...APPLY })).status).toBe(409);
		expect((await complete(second.key, second.id, { claim: second.claim, ...APPLY })).status).toBe(200);
		expect((await complete(first.key, first.id, { claim: first.claim, ...APPLY })).status).toBe(409);
	});

	it("are noticed by the cron too, once", async () => {
		const j = await job();
		const { id } = await taken("judge", j.id);
		await runOut(id);
		await Promise.all([runTasks(env as unknown as AppEnv), runTasks(env as unknown as AppEnv)]);
		expect(await workFor("judge", j.id)).toMatchObject({ status: "waiting", attempts: 1 });
		expect((await ok(t, "GET", `/activity?job=${j.id}&filter=errors`)).activity).toHaveLength(1);
	});

	it("fail for good after three attempts, and the owner is told once", async () => {
		await capturePushes(async (pushes) => {
			await phone();
			const { key, name } = await agent(["judge"]);
			const j = await job();
			for (let i = 0; i < 3; i++) {
				expect(pushes.filter((p) => p.data.notice === "failed")).toHaveLength(0);
				const w = await taken("judge", j.id, key);
				if (i === 1) await runOut(w.id);
				else expect((await release(key, w.id, { claim: w.claim, problem: `Broken ${i}` })).data).toEqual({ ok: true });
				await ok(key, "GET", "/work");
			}
			const { id, status, attempts } = await workFor("judge", j.id);
			expect({ status, attempts }).toEqual({ status: "failed", attempts: 3 });
			expect((await claim(key, id)).data.error).toContain("failed 3 times");
			const full = await get(j.id);
			expect(full.items).toMatchObject([{ type: "failed", section: "update", data: { text: `Judge for Engineer, ${j.company} failed 3 times. Broken 2` } }]);
			expect(full.nextStep).toContain("failed");
			expect(full.activity[0]).toMatchObject({ actor: name, kind: "error", jobId: j.id });
			expect(new Set(pushes.filter((p) => p.data.notice === "failed").map((p) => p.data.message)).size).toBe(1);
			// Moving on takes the update back.
			await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "skipped" });
			expect((await get(j.id)).items).toEqual([]);
		});
	});

	it("failed research starts over when another job of the company is approved", async () => {
		const { key } = await agent(["research"]);
		const a = await job();
		await ok(t, "POST", "/jobs/status", { ids: [a.id], status: "shortlisted" });
		for (let i = 0; i < 3; i++) {
			const w = await taken("research", a.id, key);
			await release(key, w.id, { claim: w.claim });
		}
		expect((await workFor("research", a.id)).status).toBe("failed");
		const b = await job({ company: a.company });
		await ok(t, "POST", "/jobs/status", { ids: [b.id], status: "shortlisted" });
		expect(await workFor("research", b.id)).toMatchObject({ status: "waiting", attempts: 0 });
	});
});

describe("releasing", () => {
	it("counts once, however often it is sent", async () => {
		const j = await job();
		const w = await taken("judge", j.id);
		const all = await Promise.all([1, 2, 3].map(() => release(w.key, w.id, { claim: w.claim, problem: "No access" })));
		expect(all.map((r) => r.status)).toEqual([200, 200, 200]);
		expect(await workFor("judge", j.id)).toMatchObject({ status: "waiting", attempts: 1 });
		expect((await release(w.key, w.id, { claim: uuid() })).status).toBe(409);
		expect((await release(w.key, w.id, {})).data.error).toContain("claim is missing");
	});
});

describe("Judge", () => {
	it("gives everything needed, and nothing that is the owner's alone", async () => {
		const secret = `Geheim${unique()}`;
		// Who can be asked, and files, are for no agent. An entry kept off CVs is, but it isn't on one.
		const shown = await entry({ data: { ...JOB, reference: secret } });
		await send(t, `/profile/entries/${shown.id}/documents?name=${secret}.pdf`, new Uint8Array([1]), "application/pdf");
		const off = await entry({ onCv: false });
		const source = await material(off.id);
		// An answer that rests on something that is gone goes with it.
		const gone = await entry();
		const lost = await material(gone.id);
		await ok(t, "DELETE", `/profile/entries/${gone.id}`);
		const j = await job();
		await env.DB.batch([
			env.DB.prepare("INSERT INTO answers (id, job_id, position, question, text, author, sources, updated_at) VALUES (?, ?, 0, 'Why?', ?, 'owner', ?, 1)").bind(uuid(), j.id, secret, JSON.stringify([lost.id])),
			env.DB.prepare("INSERT INTO answers (id, job_id, position, question, text, author, sources, updated_at) VALUES (?, ?, 1, 'When?', 'In May', 'owner', ?, 1)").bind(uuid(), j.id, JSON.stringify([source.id])),
			env.DB.prepare("INSERT INTO cvs (job_id, entries, updated_at) VALUES (?, ?, 1)").bind(j.id, JSON.stringify([{ id: off.id, bullets: [] }, { id: shown.id, bullets: [] }])),
		]);
		await ok(t, "POST", `/jobs/${j.id}/notes`, { text: "Know someone there" });
		const { key } = await agent();

		const w = await taken("judge", j.id, key);
		expect(w.data.job).toMatchObject({ id: j.id, posting: j.posting, missing: [], notes: [{ text: "Know someone there" }] });
		expect(Object.keys(w.data)).toEqual(["work", "claim", "expiresAt", "job", "search", "profile", "companyJobs", "record"]);
		expect(w.data.profile.entries.filter((e: { id: string }) => [shown.id, off.id].includes(e.id))).toHaveLength(2);
		await complete(key, w.id, { claim: w.claim, ...APPLY });
		const r = await taken("research", j.id, key);
		expect(r.data.jobs).toMatchObject([{ id: j.id, posting: j.posting }]);
		await complete(key, r.id, { claim: r.claim, ...RESEARCH });
		const wr = await taken("write", j.id, key);
		expect(wr.data).toMatchObject({ job: { id: j.id }, research: { product: RESEARCH.product }, contacts: [{ name: "A. Example" }, { name: "B. Example" }], ownAnswers: [{ question: "When?", text: "In May", sources: [source.id] }], previousCv: { entries: [{ id: shown.id }] } });
		for (const { data } of [w, r, wr]) {
			expect(JSON.stringify(data)).not.toContain(secret);
			expect(JSON.stringify(data)).not.toContain(gone.id);
		}
		expect(JSON.stringify(await ok(key, "GET", `/jobs/${j.id}`))).not.toContain(secret);
	});

	it("apply goes on to research, skip puts it away: nobody has to approve anything", async () => {
		const seen: Record<string, unknown> = {};
		for (const verdict of ["apply", "skip"]) {
			const j = await job();
			const w = await taken("judge", j.id);
			const r = await complete(w.key, w.id, { claim: w.claim, verdict, line: `Because ${verdict}`, reasons: ["One", "Two"], ...(verdict !== "skip" && { priority: 2 }) });
			const full = await get(j.id);
			expect(r.data).toEqual({ job: { id: j.id, verdict, status: full.status } });
			expect(full).toMatchObject({ verdict, verdictLine: `Because ${verdict}`, priority: verdict === "skip" ? null : 2, reasons: ["One", "Two"] });
			seen[verdict] = [full.status, full.statusReason, full.activity[0].kind, full.activity[0].summary, full.activity[0].canUndo];
			expect((await workFor("judge", j.id)).status).toBe("done");
			seen[`${verdict} name`] = j.company;
		}
		expect(seen.apply).toEqual(["shortlisted", "", "other", `Judged Engineer, ${seen["apply name"]}: apply. Because apply`, true]);
		expect(seen.skip).toEqual(["skipped", "Because skip", "skipped", `Judged Engineer, ${seen["skip name"]}: skip. Because skip`, true]);
	});

	it("sees the other jobs of the company and what came of the applications", async () => {
		const { key } = await agent(["judge"]);
		const move = (id: string, status: string) => ok(t, "POST", "/jobs/status", { ids: [id], status });
		const before = (await taken("judge", (await job()).id, key)).data.record;
		const company = `Again ${unique()}`;
		const [refused, talked, undone, open] = [await job({ company }), await job({ company }), await job({ company }), await job({ company })];
		for (const j of [refused, talked, undone]) await ok(t, "POST", `/jobs/${j.id}/submitted`);
		await move(refused.id, "rejected");
		await move(talked.id, "interview");
		await move(talked.id, "rejected");
		await move(undone.id, "interview");
		expect((await undo((await lastActivity()).id)).status).toBe(200);

		const { data } = await taken("judge", open.id, key);
		expect(data.record).toEqual({ sent: before.sent + 3, waiting: before.waiting + 1, interviewed: before.interviewed + 1, offers: before.offers, rejected: before.rejected + 2 });
		const seen = Object.fromEntries(data.companyJobs.map((j: { id: string; status: string; interviewed: boolean }) => [j.id, [j.status, j.interviewed]]));
		expect(seen).toEqual({ [refused.id]: ["rejected", false], [talked.id]: ["rejected", true], [undone.id]: ["submitted", false] });

		// And by itself: any job, whatever became of it, and everything about one.
		const found = await ok(key, "GET", `/jobs?filter=all&q=${encodeURIComponent(company)}`);
		expect(found.jobs.map((j: { id: string }) => j.id).sort()).toEqual([refused.id, talked.id, undone.id, open.id].sort());
		expect(found.counts).toEqual({ active: 1, submitted: 1, skipped: 0, closed: 2, all: 4 });
		const one = await ok(key, "GET", `/jobs/${talked.id}`);
		expect(one).toMatchObject({ interviewed: true, posting: talked.posting });
		expect(one).not.toHaveProperty("activity");
	});

	it("orders what is active and the work that follows, and moves other jobs", async () => {
		const company = `Order ${unique()}`;
		const { key } = await agent(["judge", "research"]);
		const [low, none, high] = [await job({ company }), await job({ company }), await job({ company: `${company} high`, postedOn: "2020-01-01" })];
		for (const [j, priority] of [[low, 1], [high, 5]] as const) {
			const w = await taken("judge", j.id, key);
			await complete(key, w.id, { claim: w.claim, ...APPLY, priority });
		}
		const order = async () => (await ok(t, "GET", `/jobs?q=${encodeURIComponent(company)}`)).jobs.map((j: { id: string }) => j.id);
		expect(await order()).toEqual([high.id, none.id, low.id]);
		const waits = async (...jobs: string[]) => {
			const ids = await Promise.all(jobs.map(async (id) => (await workFor("research", id)).id));
			return (await ok(key, "GET", "/work")).work.map((w: { id: string }) => w.id).filter((id: string) => ids.includes(id)).map((id: string) => jobs[ids.indexOf(id)]);
		};
		expect(await waits(low.id, high.id)).toEqual([high.id, low.id]);

		expect((await call(key, "PUT", `/jobs/${low.id}/priority`, { priority: 5 })).data).toEqual({ id: low.id, priority: 5 });
		expect(await order()).toEqual([high.id, low.id, none.id]);
		const last = await lastActivity();
		expect(last).toMatchObject({ action: "job.priority", summary: `Priority of Engineer, ${company}: 1 to 5`, canUndo: true });
		expect((await undo(last.id)).status).toBe(200);
		expect((await get(low.id)).priority).toBe(1);
		expect((await call(key, "PUT", `/jobs/${low.id}/priority`, { priority: 9 })).status).toBe(400);
		await ok(t, "POST", "/jobs/status", { ids: [low.id], status: "closed" });
		expect((await call(key, "PUT", `/jobs/${low.id}/priority`, { priority: 2 })).status).toBe(409);
		expect((await call((await agent(["jobs", "research"])).key, "PUT", `/jobs/${high.id}/priority`, { priority: 2 })).status).toBe(403);
	});

	it("refuses a wrong result with what to fix, which costs no attempt", async () => {
		const j = await job();
		const w = await taken("judge", j.id);
		const error = async (body: object) => {
			const r = await complete(w.key, w.id, { claim: w.claim, ...APPLY, ...body });
			expect(r.status).toBe(400);
			return r.data.error;
		};
		expect(await error({ verdict: "yes" })).toBe("verdict must be one of: apply, skip");
		expect(await error({ line: "a\nb" })).toBe("line must be one line");
		expect(await error({ reasons: [] })).toContain("at least one");
		for (const priority of [undefined, null, 0, 6, 2.5, "4"]) expect(await error({ priority })).toContain("priority must be a whole number from 1");
		expect(await error({ score: 5 })).toContain("Its fields are: claim, verdict, line, priority, reasons, details, runId");
		expect(await error({ details: { title: "Lead" } })).toContain("has its title already");
		expect(await error({ details: { url: "https://example.com" } })).toContain('has no field "url"');
		expect(await workFor("judge", j.id)).toMatchObject({ status: "claimed", attempts: 0 });
		expect((await complete(w.key, w.id, { claim: w.claim, ...APPLY, details: { salary: "50,000" } })).status).toBe(200);
		expect((await get(j.id)).salary).toBe("50,000");
	});

	it("answers the first result again when it is sent twice, also at once", async () => {
		const j = await job();
		const w = await taken("judge", j.id);
		const all = await Promise.all([1, 2, 3].map(() => complete(w.key, w.id, { claim: w.claim, ...APPLY })));
		all.push(await complete(w.key, w.id, { claim: w.claim, verdict: "skip", line: "Changed my mind", reasons: ["x"] }));
		for (const r of all) expect(r).toEqual({ status: 200, data: { job: { id: j.id, verdict: "apply", status: "shortlisted" } } });
		expect((await ok(t, "GET", `/activity?job=${j.id}`)).activity).toHaveLength(2);
	});

	it("a judged job that is brought back goes on, also by undoing; that it goes on can't be undone", async () => {
		const judged = async (verdict: string) => {
			const j = await job();
			const w = await taken("judge", j.id);
			await complete(w.key, w.id, { claim: w.claim, ...APPLY, verdict, ...(verdict === "skip" && { priority: undefined }) });
			return { ...j, activity: (await lastActivity()).id };
		};
		const goesOn = async (id: string) => {
			expect(await get(id)).toMatchObject({ status: "shortlisted", statusReason: "", nextStep: "An agent researches the company next." });
			expect((await workFor("research", id)).status).toBe("waiting");
		};
		const [back, undone, fits] = [await judged("skip"), await judged("skip"), await judged("apply")];
		await ok(t, "POST", "/jobs/status", { ids: [back.id], status: "found" });
		expect((await lastActivity()).summary).toContain("Brought back");
		await goesOn(back.id);
		expect((await undo(undone.activity)).status).toBe(200);
		await goesOn(undone.id);
		const r = await undo(fits.activity);
		expect([r.status, r.data.error]).toEqual([409, "This can't be undone: a judged job goes on by itself. Skip it if you don't want it"]);
		await goesOn(fits.id);
	});

	it("doesn't bring back a job the owner decided on meanwhile", async () => {
		const j = await job();
		const w = await taken("judge", j.id);
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "skipped" });
		const r = await complete(w.key, w.id, { claim: w.claim, ...APPLY });
		expect([r.status, r.data.error.includes("isn't needed any more")]).toEqual([409, true]);
		expect(await get(j.id)).toMatchObject({ status: "skipped", verdict: null });
	});

	it("fills in what the owner's bare link doesn't say, or can't go on", async () => {
		const { job: j } = await ok(t, "POST", "/jobs", { url: `https://example.com/${unique()}` });
		const w = await taken("judge", j.id);
		expect(w.data.job.missing).toEqual(["company", "title", "posting"]);
		const details = { company: `New ${unique()}`, title: "Lead", posting: "The whole ad", location: "Bonn", postedOn: "2026-12-01" };
		const bad = await complete(w.key, w.id, { claim: w.claim, ...APPLY, details: { title: "Lead" } });
		expect(bad.data.error).toContain("details is missing company, posting");
		expect((await complete(w.key, w.id, { claim: w.claim, ...APPLY, details })).data.job.status).toBe("shortlisted");
		expect(await get(j.id)).toMatchObject({ ...details, needsDetails: false, status: "shortlisted" });
		expect((await workFor("research", j.id)).status).toBe("waiting");
	});

	it("goes straight on when the company it filled in is researched", async () => {
		const known = await job();
		await env.DB.prepare("UPDATE companies SET research = '{}', researched_at = ? WHERE name = ?").bind(Date.now(), known.company).run();
		const { job: j } = await ok(t, "POST", "/jobs", { posting: `Bare ${unique()}` });
		const w = await taken("judge", j.id);
		const r = await complete(w.key, w.id, { claim: w.claim, ...APPLY, details: { company: known.company, title: "Dev" } });
		expect(r.data.job.status).toBe("preparing");
		expect((await workFor("write", j.id)).status).toBe("waiting");
	});

	it("may skip a bare link without details; bringing it back asks again", async () => {
		const { job: j } = await ok(t, "POST", "/jobs", { url: `https://example.com/${unique()}` });
		const w = await taken("judge", j.id);
		expect((await complete(w.key, w.id, { claim: w.claim, verdict: "skip", line: "The page is gone", reasons: ["404"] })).status).toBe(200);
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "found" });
		expect((await workFor("judge", j.id)).status).toBe("waiting");
	});
});

describe("Research", () => {
	const approve = (...ids: string[]) => ok(t, "POST", "/jobs/status", { ids, status: "shortlisted" });

	it("is done once for all jobs of a company, and used for 30 days", async () => {
		const a = await job();
		const b = await job({ company: ` ${a.company.toUpperCase()} ` });
		await approve(a.id, b.id);
		const w = await taken("research", a.id);
		expect((await workFor("research", b.id)).id).toBe(w.id);
		expect(w.data.jobs.map((j: { id: string }) => j.id).sort()).toEqual([a.id, b.id].sort());
		const r = await complete(w.key, w.id, { claim: w.claim, ...RESEARCH });
		expect(r.data.jobs.map((j: { status: string }) => j.status)).toEqual(["preparing", "preparing"]);
		for (const j of [a, b]) {
			expect(await get(j.id)).toMatchObject({ status: "preparing", research: { product: RESEARCH.product, funding: "unknown", contactsNote: "" }, contacts: [{ name: "A. Example" }, { name: "B. Example" }] });
			expect((await workFor("write", j.id)).status).toBe("waiting");
		}
		const count = () => env.DB.prepare("SELECT COUNT(*) AS n FROM work WHERE kind = 'research' AND company_id = (SELECT company_id FROM jobs WHERE id = ?)").bind(a.id).first<number>("n");
		const c = await job({ company: a.company });
		await approve(c.id);
		expect((await get(c.id)).status).toBe("preparing");
		expect(await count()).toBe(1);

		await env.DB.prepare("UPDATE companies SET researched_at = ? WHERE id = (SELECT company_id FROM jobs WHERE id = ?)").bind(Date.now() - 31 * 86_400_000, a.id).run();
		const d = await job({ company: a.company });
		await approve(d.id);
		expect((await get(d.id)).status).toBe("shortlisted");
		expect(await count()).toBe(2);
		const again = await taken("research", d.id);
		await complete(again.key, again.id, { claim: again.claim, ...RESEARCH, contacts: [], contactsNote: "One-person company" });
		expect(await get(d.id)).toMatchObject({ status: "preparing", contacts: [], research: { contactsNote: "One-person company" } });
	});

	it("moves a job on that is approved at the very moment it comes in", async () => {
		for (let i = 0; i < 5; i++) {
			const a = await job();
			const b = await job({ company: a.company });
			await approve(a.id);
			const w = await taken("research", a.id);
			const [done] = await Promise.all([complete(w.key, w.id, { claim: w.claim, ...RESEARCH }), approve(b.id)]);
			expect(done.status).toBe(200);
			for (const j of [a, b]) expect((await get(j.id)).status).toBe("preparing");
		}
	});

	it("isn't written when another job was approved since its jobs were read", async () => {
		const a = await job();
		const b = await job({ company: a.company });
		await approve(a.id);
		const { id } = await workFor("research", a.id);
		const e = env as unknown as AppEnv;
		const row = (await e.DB.prepare(`${SELECT_WORK} WHERE work.id = ?`).bind(id).first<WorkRow>())!;
		const by = await agent(["research"]);
		const planned = await KINDS.research.complete(e, { kind: "agent", id: by.id, name: by.name, rights: new Set(["research"]) }, row, RESEARCH, null, Date.now());
		await approve(b.id);
		await expect(commit(e, planned.statements)).rejects.toBeInstanceOf(Conflict);
		expect(await get(a.id)).toMatchObject({ status: "shortlisted", research: null });
	});

	it("wants every text and 2 to 3 contacts, or a note why not", async () => {
		const j = await job();
		await approve(j.id);
		const w = await taken("research", j.id);
		const error = async (body: object) => {
			const r = await complete(w.key, w.id, { claim: w.claim, ...RESEARCH, ...body });
			expect(r.status).toBe(400);
			return r.data.error;
		};
		const [contact] = RESEARCH.contacts as object[];
		expect(await error({ news: "" })).toBe(`news is missing. If you can't find it out, send "unknown"`);
		expect(await error({ contacts: [contact] })).toContain("contactsNote");
		expect(await error({ contacts: [contact, contact, contact, contact] })).toContain("at most 3");
		expect(await error({ contacts: [contact, { ...contact, link: "unknown" }] })).toContain("contacts[1].link must be a web address");
		expect((await complete(w.key, w.id, { claim: w.claim, ...RESEARCH, contacts: [contact], contactsNote: "Two people work there" })).status).toBe(200);
	});
});

describe("runs", () => {
	it("open once per key, take what is written in them, and close once", async () => {
		const a = await agent(["jobs", "judge"]);
		const open = () => call(a.key, "POST", "/runs", { key: "2027-01-08 morning", purpose: "Morning round" });
		const all = await Promise.all([open(), open(), open()]);
		expect(all.map((r) => r.status).sort()).toEqual([200, 200, 201]);
		const { run } = all[0].data;
		expect(all[1].data).toEqual(all[0].data);
		expect(run).toEqual({ id: run.id, agent: a.name, key: "2027-01-08 morning", purpose: "Morning round", openedAt: run.openedAt, closedAt: null, looked: null, found: null, skipped: null, problems: null });
		// The same key of another agent is another run.
		const b = await agent(["jobs"]);
		expect((await ok(b.key, "POST", "/runs", { key: "2027-01-08 morning", purpose: "x" })).run.id).not.toBe(run.id);

		const { job: j } = await ok(a.key, "POST", "/jobs", { ...posting(), runId: run.id });
		const w = await taken("judge", j.id, a.key);
		await complete(a.key, w.id, { claim: w.claim, runId: run.id, ...APPLY });

		const summary = { looked: 12, found: 1, skipped: [{ title: "Lead", company: "Acme", reason: "On site" }], problems: "" };
		const close = (body: object, key = a.key) => call(key, "POST", `/runs/${run.id}/close`, body);
		expect((await close({ ...summary, skipped: [{ title: "Lead", company: "Acme" }] })).data.error).toBe("skipped[0].reason is missing");
		expect((await close(summary, b.key)).status).toBe(404);
		const twice = await Promise.all([close(summary), close(summary)]);
		expect(twice.map((r) => r.status)).toEqual([200, 200]);
		expect(twice[0].data.run).toMatchObject(summary);
		expect((await close({ ...summary, looked: 13 })).data.error).toContain("closed already");
		expect((await call(a.key, "POST", "/jobs", { ...posting(), runId: run.id })).status).toBe(400);

		expect((await ok(t, "GET", `/activity?run=${run.id}`)).activity.map((x: { action: string }) => x.action)).toEqual(["run.close", "job.status", "job.add", "run.open"]);
		expect(await ok(t, "GET", `/runs/${run.id}`)).toEqual(twice[0].data.run);
		expect((await call(a.key, "GET", `/runs/${run.id}`)).status).toBe(403);
		expect((await ok((await agent(["manage"])).key, "GET", `/runs/${run.id}`)).closedAt).toBeGreaterThan(0);
		expect((await ok(t, "GET", "/activity?filter=runs")).activity.length).toBeGreaterThan(1);
	});
});

describe("history of work", () => {
	it("isn't undoable where it only reports", async () => {
		const w = await taken("judge", (await job()).id);
		await release(w.key, w.id, { claim: w.claim, problem: "Down" });
		expect(await lastActivity()).toMatchObject({ action: "work.fail", canUndo: false });
	});
});
