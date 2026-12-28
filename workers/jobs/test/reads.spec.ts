// What is asked all the time reads what it answers, however much there is. The limits are of rows, as Cloudflare counts them.
import { env } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { everyMinute } from "../src/cron";
import { listJobs, trackRecord } from "../src/jobs/view";
import type { AppEnv } from "../src/lib";
import { reminders } from "../src/today/due";
import { getToday } from "../src/today/today";
import { takeOne } from "../src/work/claims";
import { application, ok, signIn } from "./helpers";

const t = signIn();

/** The rows read while `work` runs. */
async function readBy(work: (e: AppEnv) => Promise<unknown>): Promise<number> {
	let rows = 0;
	const count = <T extends { meta: D1Meta }>(r: T) => ((rows += r.meta.rows_read), r);
	const watched = (s: D1PreparedStatement): any => ({
		statement: s,
		bind: (...values: unknown[]) => watched(s.bind(...values)),
		all: async () => count(await s.all()),
		run: async () => count(await s.run()),
		first: async (column?: string) => {
			const [row] = count(await s.all<Record<string, unknown>>()).results;
			return row ? (column ? row[column] : row) : null;
		},
	});
	const DB = {
		prepare: (sql: string) => watched(env.DB.prepare(sql)),
		batch: async (all: { statement: D1PreparedStatement }[]) => (await env.DB.batch(all.map((s) => s.statement))).map(count),
	};
	await work({ ...env, DB } as unknown as AppEnv);
	return rows;
}

const JOBS = 1000;
beforeAll(async () => {
	await ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel" });
	await env.DB.batch([
		env.DB.prepare(
			`INSERT INTO jobs_jobs (id, title, source, status, found_by, created_at, updated_at, priority, submitted_at)
			 SELECT 'many-' || value, 'Job', '', CASE WHEN value % 4 = 0 THEN 'skipped' WHEN value % 50 = 1 THEN 'submitted' ELSE 'preparing' END, 'owner', value, value, 1 + value % 3, CASE WHEN value % 4 <> 0 AND value % 50 = 1 THEN 1 END
			 FROM (WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < ${JOBS}) SELECT value FROM n)`,
		),
		env.DB.prepare("INSERT INTO jobs_work (id, kind, job_id, status, created_at) SELECT 'w' || id, 'write', id, 'waiting', 1 FROM jobs_jobs WHERE status = 'preparing'"),
		env.DB.prepare("INSERT INTO jobs_items (id, key, type, section, job_id, state, created_at) SELECT 'i' || id, 'i' || id, 'answer', 'todo', id, 'open', 1 FROM jobs_jobs WHERE status = 'preparing' LIMIT 40"),
		env.DB.prepare("UPDATE jobs_settings SET coco_works = 1, rests_until = NULL"),
	]);
});

describe("with a thousand jobs", () => {
	it("a minute in which nothing is to be done", async () => {
		await everyMinute(env as unknown as AppEnv, 60_000);
		expect(await readBy((e) => everyMinute(e, 60_000))).toBeLessThan(25);
		// The one of every ten minutes, with all that time alone brings about.
		expect(await readBy((e) => everyMinute(e, 600_000))).toBeLessThan(40);
	});

	it("Today, by what is on it", async () => {
		const owner = { kind: "owner", name: "owner" } as never;
		// 40 questions, and the job of each.
		expect(await readBy(async (e) => expect((await getToday(e, owner)).todo).toHaveLength(40))).toBeLessThan(8 * 40);
	});

	it("the next piece of work, once there is room for it", async () => {
		await env.DB.prepare("UPDATE jobs_items SET state = 'done'").run();
		expect(await readBy(async (e) => expect(await takeOne(e)).toMatchObject({ kind: "write" }))).toBeLessThan(60);
	});

	it.each(["running", "collected", "active", "submitted", "skipped", "closed", "all"])("a page of the list: %s", async (filter) => {
		expect(await readBy((e) => listJobs(e, { filter }))).toBeLessThan(200);
		const { next } = await listJobs(env as unknown as AppEnv, { filter });
		if (next) expect(await readBy((e) => listJobs(e, { filter, cursor: next }))).toBeLessThan(260);
	});

	it("the reminders, and what came of the applications", async () => {
		expect(await readBy(reminders)).toBeLessThan(10);
		expect(await readBy(trackRecord)).toBeLessThan(3 * (JOBS / 50));
	});

	it("a change to one application, and settling it", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		expect((await a.get()).status).toBe("preparing");
		const item = await a.item("rewrite");
		expect(await readBy(async (e) => {
			const { default: worker } = await import("../src/index");
			const res = await worker.fetch(new Request(`https://jobs.test/api/today/${item.id}/rewrite`, { method: "POST", headers: { authorization: `Bearer ${t}`, "content-type": "application/json" }, body: JSON.stringify({ text: "Mine" }) }), e as never, { waitUntil() {}, passThroughOnException() {} } as never);
			expect(res.status).toBe(200);
		})).toBeLessThan(500);
		expect((await a.get()).status).toBe("ready");
	});
});
