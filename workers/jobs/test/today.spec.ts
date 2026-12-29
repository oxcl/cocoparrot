import { env } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { runTasks } from "../src/cron";
import type { AppEnv } from "../src/lib";
import type { Owner } from "../src/caller";
import { rank, type Todo } from "../src/today/rank";
import { getToday } from "../src/today/today";
import { act, agent, application, call, capturePushes, job, lastActivity, ok, phone, signIn, undo, uuid, workFor } from "./helpers";

const t = signIn();
const e = env as unknown as AppEnv;
const DAY = 86_400_000;
const today = () => ok(t, "GET", "/today");
const ids = (items: { id: string }[]) => items.map((i) => i.id);
/** Starts with nothing to do, no application that could become ready. */
const clear = () => env.DB.batch([env.DB.prepare("UPDATE jobs_jobs SET status = 'closed'"), env.DB.prepare("UPDATE jobs_items SET state = 'cancelled' WHERE state = 'open'")]);

beforeAll(() => ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel" }));

/** Questions of one application, asked in this order. */
async function questions(count: number) {
	const a = await application();
	await a.complete({ cv: a.cv(), questions: Array.from({ length: count }, (_, i) => ({ question: `Question ${i}`, why: "W" })) });
	return a;
}

describe("the order", () => {
	const NOW = Date.parse("2026-12-23T12:00:00Z");
	const todo = (id: string, over: Partial<Todo> = {}): Todo => ({ id, type: "submit", jobId: `job-${id}`, createdAt: 1, postedOn: null, foundAt: NOW, submittedAt: null, priority: null, ...over });
	const order = (...todos: Todo[]) => {
		const there = rank(todos, NOW).map((x) => x.id);
		// It never depends on how they come in.
		expect(rank([...todos].reverse(), NOW).map((x) => x.id)).toEqual(there);
		return there;
	};

	it("is the freshest posting first, by its date or else when it was found", () => {
		expect(order(todo("old", { postedOn: "2026-12-01" }), todo("new", { postedOn: "2026-12-22" }), todo("found", { foundAt: Date.parse("2026-12-10T08:00:00Z") }), todo("older", { postedOn: "2026-11-01", foundAt: NOW }))).toEqual(["new", "found", "old", "older"]);
	});

	it("is the highest priority before the freshest; without one a job counts as 3", () => {
		expect(order(todo("low", { priority: 2, postedOn: "2026-12-23" }), todo("top", { priority: 5, postedOn: "2026-11-01" }), todo("none", { postedOn: "2026-12-22" }), todo("middle", { priority: 3, postedOn: "2026-12-21" }))).toEqual(["top", "none", "middle", "low"]);
	});

	it("is what is ready to submit, then every question, then every rewrite, whatever the priority", () => {
		const same = { jobId: "a", postedOn: "2026-12-22" };
		const other = { jobId: "b", postedOn: "2026-12-22" };
		expect(order(todo("a3", { ...same, type: "submit", priority: 1 }), todo("b2", { ...other, type: "rewrite" }), todo("a2", { ...same, type: "rewrite" }), todo("b1", { ...other, type: "answer" }), todo("a1", { ...same, type: "answer" }))).toEqual(["a3", "a1", "b1", "a2", "b2"]);
	});

	it("puts messages and follow-ups last, by the day of submitting", () => {
		const sent = Date.parse("2026-12-23T09:00:00Z");
		expect(
			order(
				todo("message", { type: "message", postedOn: "2026-12-23", submittedAt: sent }),
				todo("fresh", { postedOn: "2026-12-20" }),
				todo("stale", { postedOn: "2026-12-19" }),
				todo("followup", { type: "followup", submittedAt: sent - 8 * DAY }),
			),
		).toEqual(["fresh", "stale", "message", "followup"]);
	});
});

describe("the list", () => {
	it("has what is ready to submit at the very top", async () => {
		await clear();
		await questions(1);
		const a = await application();
		await a.complete({ cv: a.cv() });
		const { top, todo } = await today();
		expect([top, todo].map((l) => l.map((i: { type: string }) => i.type))).toEqual([["submit"], ["answer"]]);
	});

	it("is all there is to do, and doing one leaves the rest where it was", async () => {
		await clear();
		expect(await today()).toEqual({ top: [], todo: [], updates: [], coco: null });
		await questions(12);
		const first = await today();
		expect(first.todo.map((i: { title: string }) => i.title)).toEqual(Array.from({ length: 12 }, (_, n) => `Question ${n}`));
		await act(first.todo[7].id, "dismiss");
		expect(ids((await today()).todo)).toEqual(ids(first.todo).filter((id: string) => id !== first.todo[7].id));
	});

	it("takes as many queries for a long list as for a short one", async () => {
		await clear();
		const asked = async () => {
			let n = 0;
			const DB = new Proxy(e.DB, {
				get(db, name) {
					if (name === "prepare") n++;
					const v = Reflect.get(db, name);
					return typeof v === "function" ? v.bind(db) : v;
				},
			});
			const { todo } = await getToday({ ...e, DB }, { kind: "owner" } as Owner);
			return { n, items: todo.length };
		};
		const fill = async () => {
			const a = await application();
			await a.complete({ cv: a.cv(), drafts: [], answers: [], questions: [] });
			await questions(3);
			const sent = await job();
			await ok(t, "POST", "/jobs/status", { ids: [sent.id], status: "submitted" });
			await env.DB.prepare("INSERT INTO jobs_items (id, key, type, section, job_id, data, state, created_at) VALUES (?, ?, 'followup', 'todo', ?, '{}', 'open', ?)").bind(uuid(), uuid(), sent.id, Date.now()).run();
		};
		await fill();
		const short = await asked();
		for (let i = 0; i < 4; i++) await fill();
		const long = await asked();
		expect(long.items).toBeGreaterThanOrEqual(short.items * 4);
		expect(long.n).toBe(short.n);
		expect(long.n).toBeLessThan(30);
	});

	it("shows an item again that was reopened, in its place", async () => {
		await clear();
		await questions(6);
		const before = await today();
		await act(before.todo[2].id, "answer", { text: "Yes" });
		expect((await today()).todo).toHaveLength(5);
		await undo((await lastActivity()).id);
		expect(ids((await today()).todo)).toEqual(ids(before.todo));
	});

	it("has what is on top apart", async () => {
		await clear();
		const j = await job();
		await ok(t, "POST", "/jobs/status", { ids: [j.id], status: "interview" });
		await questions(6);
		const r = await today();
		expect(r).toMatchObject({ top: [{ type: "prepare", job: { id: j.id }, title: "Prepare for the interview" }] });
		expect(r.todo).toHaveLength(6);
		expect((await act(r.top[0].id, "done")).data).toEqual({ ok: true });
		expect((await today()).top).toEqual([]);
	});

	it("is only the owner's", async () => {
		const { key } = await agent();
		for (const [method, path] of [["GET", "/today"], ["POST", `/today/${uuid()}/done`]]) expect((await call(key, method, path, method === "GET" ? undefined : {})).status, path).toBe(403);
	});
});

describe("actions", () => {
	it("answer a retry the same, and anything else about a closed item with 409", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x", "y"), drafts: [a.draft("x"), a.draft("y")], questions: [{ question: "Q1", why: "W" }, { question: "Q2", why: "W" }] });
		const [x, y, q1, q2] = [await a.item("rewrite", "Draft x"), await a.item("rewrite", "Draft y"), await a.item("answer", "Q1"), await a.item("answer", "Q2")];
		const twice = async (id: string, action: string, body: object, other: [string, object][]) => {
			const count = async () => (await env.DB.prepare("SELECT (SELECT COUNT(*) FROM jobs_activity) + (SELECT COUNT(*) FROM jobs_material) AS n").first<number>("n"))!;
			const both = await Promise.all([act(id, action, body), act(id, action, body)]);
			const data = { ok: true, ...(action === "answer" && { entryId: null }) };
			expect(both).toEqual([{ status: 200, data }, { status: 200, data }]);
			const written = await count();
			expect((await act(id, action, body)).status).toBe(200);
			for (const [otherAction, otherBody] of other) expect((await act(id, otherAction, otherBody)).status, otherAction).toBe(409);
			expect(await count()).toBe(written);
		};
		await twice(x.id, "rewrite", { text: "Mine" }, [["rewrite", { text: "Something else" }], ["drop", {}]]);
		await twice(y.id, "drop", {}, [["rewrite", { text: "Mine" }]]);
		await twice(q1.id, "answer", { text: "Yes" }, [["answer", { text: "No" }], ["dismiss", {}]]);
		await twice(q2.id, "dismiss", {}, [["answer", { text: "Yes" }]]);
		const { general } = await ok(t, "GET", "/profile");
		expect(general.filter((m: { text: string }) => m.text === "Q1\n\nYes")).toHaveLength(1);
		expect((await a.get()).cv.entries[0].bullets.map((b: { text: string }) => b.text)).toEqual([a.bullet.text, "Mine"]);
	});

	it("say what is wrong", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")], questions: [{ question: "Q", why: "W" }] });
		const [x, q] = [await a.item("rewrite"), await a.item("answer")];
		expect((await act(uuid(), "done")).status).toBe(404);
		expect((await act(x.id, "done")).data.error).toContain("the item is of the type rewrite");
		expect((await act(x.id, "accept")).data.error).toContain("only your own words go on a CV");
		for (const text of ["Draft x", " Draft  x ", ""]) expect((await act(x.id, "rewrite", { text })).status, text).toBe(400);
		expect((await act(x.id, "rewrite", {})).status).toBe(400);
		expect((await act(q.id, "answer", { text: "" })).status).toBe(400);
		// Where it is kept isn't the owner's to say.
		expect((await act(q.id, "answer", { text: "x", entryId: a.entry.id })).status).toBe(400);
		expect((await a.get()).items).toHaveLength(2);
	});

	it("a dropped draft comes back with undo", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		const x = await a.item("rewrite");
		await act(x.id, "drop");
		expect((await a.get()).status).toBe("ready");
		const dropped = (await a.get()).activity.find((r: { action: string }) => r.action === "bullet.delete");
		expect((await undo(dropped.id)).status).toBe(200);
		expect(await a.get()).toMatchObject({ status: "preparing", items: [{ id: x.id }] });
	});
});

describe("updates", () => {
	it("are newest first with rejections last, and Got it takes them away without a trace", async () => {
		await clear();
		const { key } = await agent(["manage"]);
		const set = async (status: string) => {
			const j = await job();
			await ok(key, "POST", "/jobs/status", { ids: [j.id], status, reason: `About ${status}` });
			await new Promise((r) => setTimeout(r, 3));
			return j.id;
		};
		const [i1, r1, i2] = [await set("interview"), await set("rejected"), await set("interview")];
		const { updates } = await today();
		expect(updates.map((u: { type: string; job: { id: string } }) => [u.type, u.job.id])).toEqual([["interview", i2], ["interview", i1], ["rejected", r1]]);
		expect(updates[0].data.text).toBe("About interview");
		const last = (await lastActivity()).id;
		expect((await act(updates[0].id, "done")).status).toBe(200);
		expect((await lastActivity()).id).toBe(last);
		expect((await today()).updates).toHaveLength(2);
	});

	it("failed work can be started again, once", async () => {
		await clear();
		const a = await application();
		for (let i = 0; i < 3; i++) {
			const w = await a.claim();
			await ok(a.key, "POST", `/work/${w.id}/release`, { claim: w.claim, problem: "No idea" });
		}
		const failed = (await today()).updates[0];
		expect(failed).toMatchObject({ type: "failed", job: { id: a.job.id }, data: { text: expect.stringContaining("No idea") } });
		expect((await a.get()).nextStep).toContain("Start it again in Today");
		const both = await Promise.all([act(failed.id, "retry"), act(failed.id, "retry")]);
		expect(both.map((r) => r.status)).toEqual([200, 200]);
		expect(await workFor("write", a.job.id)).toMatchObject({ status: "waiting", attempts: 0 });
		expect((await act(failed.id, "done")).status).toBe(409);
	});
});

describe("time", () => {
	it("a week after submitting asks once to follow up", async () => {
		await clear();
		await capturePushes(async (pushes) => {
			await phone();
			const [a, b, answered] = [await job(), await job(), await job()];
			await ok(t, "POST", "/jobs/status", { ids: [a.id, b.id, answered.id], status: "submitted" });
			await ok(t, "POST", "/jobs/status", { ids: [answered.id], status: "interview" });
			const said = () => new Set(pushes.splice(0).filter((p) => p.data.notice === "followup").map((p) => p.data.message));
			const at = Date.now();
			await runTasks(e, at + 7 * DAY - 60_000);
			expect(said().size).toBe(0);
			await Promise.all([runTasks(e, at + 7 * DAY + 1000), runTasks(e, at + 7 * DAY + 1000)]);
			await runTasks(e, at + 9 * DAY);
			expect([...said()]).toEqual(["Time to follow up on 2 applications"]);
			const { todo } = await today();
			expect(todo.map((i: { type: string }) => i.type)).toEqual(["followup", "followup"]);
			expect(todo[0].data).toEqual({ submittedAt: expect.any(Number), contacts: [] });
			expect((await ok(t, "GET", `/jobs/${a.id}`)).followUpAt).toBeNull();
			await act(todo[0].id, "done");
			await runTasks(e, at + 20 * DAY);
			expect((await today()).todo).toHaveLength(1);
		});
	});

	it("an agent that worked regularly and stopped is said once, until it is back and stops again", async () => {
		await clear();
		await capturePushes(async (pushes) => {
			await phone();
			const [regular, rare, revoked] = [await agent(), await agent(), await agent()];
			const seen = Date.now() - 3 * DAY;
			const opened = async (id: string, daysBefore: number) => env.DB.prepare("INSERT INTO jobs_runs (id, agent_id, key, purpose, opened_at) VALUES (?, ?, ?, 'p', ?)").bind(uuid(), id, uuid(), seen - daysBefore * DAY).run();
			for (const { id } of [regular, rare, revoked]) await env.DB.prepare("UPDATE jobs_agents SET last_seen_at = ? WHERE id = ?").bind(seen, id).run();
			for (const day of [0, 1, 5]) {
				await opened(regular.id, day);
				await opened(revoked.id, day);
			}
			// Two days of the 14, and one long before.
			for (const day of [0, 0, 1, 20]) await opened(rare.id, day);
			await ok(t, "DELETE", `/agents/${revoked.id}`);

			await Promise.all([runTasks(e), runTasks(e)]);
			await runTasks(e, Date.now() + DAY);
			const said = pushes.filter((p) => p.data.notice === "quiet");
			expect(new Set(said.map((p) => p.data.message))).toEqual(new Set([`${regular.name} went quiet: not seen for two days.`]));
			expect(said.length).toBe(new Set(said.map((p) => p.token)).size);
			const { updates } = await today();
			expect(updates).toMatchObject([{ type: "quiet", job: null, data: { text: expect.stringContaining(regular.name) } }]);
			await act(updates[0].id, "done");
			await runTasks(e, Date.now() + 2 * DAY);
			expect((await today()).updates).toEqual([]);

			// Seen again, then quiet again.
			await ok(regular.key, "GET", "/guide");
			await runTasks(e);
			expect((await today()).updates).toEqual([]);
			await env.DB.prepare("UPDATE jobs_agents SET last_seen_at = ? WHERE id = ?").bind(seen, regular.id).run();
			await runTasks(e);
			expect((await today()).updates).toMatchObject([{ type: "quiet" }]);
		});
	});
});
