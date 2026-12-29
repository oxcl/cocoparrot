// A server on Cloudflare's Free plan, without R2: the tracker works, and what needs files says so.
import { createExecutionContext, env, SELF, waitOnExecutionContext } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { runTasks } from "../src/cron";
import { UNFINISHED } from "../src/cv/file";
import worker from "../src/index";
import { sha256Hex } from "@coco/worker-kit";
import { NO_FILES, type AppEnv } from "../src/lib";
import { application, BASE, entry, job, ok, signIn, uuid } from "./helpers";
import { PHOTO } from "./jpeg";

const without = { ...env, FILES: undefined } as unknown as AppEnv;
async function there(method: string, path: string, body?: unknown, headers: Record<string, string> = { authorization: `Bearer ${signIn()}` }) {
	const ctx = createExecutionContext();
	const binary = body instanceof Uint8Array;
	const res = await worker.fetch(new Request(`${BASE}${path}`, { method, headers: { ...headers, ...(body && !binary ? { "content-type": "application/json" } : {}) }, body: binary ? (body as Uint8Array<ArrayBuffer>) : body ? JSON.stringify(body) : undefined, redirect: "manual" }) as never, without, ctx);
	await waitOnExecutionContext(ctx);
	return res;
}
const read = async (path: string) => (await there("GET", `/api${path}`)).json<any>();

beforeEach(async () => {
	for (const table of ["jobs_work", "jobs_items", "jobs_cvs", "jobs_names", "jobs_notes"]) await env.DB.prepare(`DELETE FROM ${table}`).run();
	await ok(signIn(), "PUT", "/profile/basics", { name: "Mika Beispiel" });
});

describe("a server without files", () => {
	it("keeps jobs with the text of their ads, and says what it can't do", async () => {
		const id = uuid();
		expect((await there("POST", "/api/jobs", { id, title: "Baker", posting: "Bread, at night" })).status).toBeLessThan(300);
		expect(await read(`/jobs/${id}`)).toMatchObject({ title: "Baker", posting: "Bread, at night" });
		expect((await there("POST", "/api/jobs/status", { ids: [id], status: "submitted" })).status).toBe(200);
		expect((await read("/me")).files).toBe(false);
		expect((await ok(signIn(), "GET", "/me")).files).toBe(true);

		const e = await entry();
		for (const res of [await there("PUT", "/api/profile/photo", PHOTO), await there("POST", `/api/profile/entries/${e.id}/documents?name=a.pdf`, new Uint8Array([1]))]) {
			expect(res.status).toBe(409);
			expect(await res.text()).toContain(NO_FILES);
		}
	});

	it("says it on the pages where files are", async () => {
		const login = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" }, body: "username=owner&password=password", redirect: "manual" });
		const cookie = login.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
		const e = await entry();
		for (const path of ["/profile/basics", `/profile/entries/${e.id}`, "/control/settings"]) {
			const page = await (await there("GET", path, undefined, { cookie })).text();
			expect(page, path).toContain("This server keeps no files");
			expect(page, path).not.toContain('type="file"');
		}
	});

	it("a finished application says why it has no PDF, once, can be sent all the same, and gets one when files are turned on", async () => {
		const a = await application();
		await a.complete({ cv: a.cv() });
		await env.DB.prepare("UPDATE jobs_cvs SET pdf_key = NULL, pdf_hash = NULL, pdf_size = NULL, pdf_as_of = NULL").run();
		await runTasks(without);
		expect(await read(`/jobs/${a.job.id}`)).toMatchObject({ status: "preparing", nextStep: `Its CV can't be made. ${NO_FILES}.`, cv: { pdf: null } });
		await runTasks(without);
		await runTasks(env as unknown as AppEnv);
		expect(await a.get()).toMatchObject({ status: "ready", cv: { pdf: { hash: expect.any(String) } } });

		const b = await application();
		await b.complete({ cv: b.cv() });
		await env.DB.prepare("UPDATE jobs_cvs SET pdf_as_of = NULL WHERE job_id = ?").bind(b.job.id).run();
		expect((await there("POST", "/api/jobs/status", { ids: [b.job.id], status: "submitted" })).status).toBe(200);
	});
});

describe("on the Free plan with files", () => {
	it("a PDF that Cloudflare cut off says what it needs, doesn't end other requests, and is tried again by the cron", async () => {
		const a = await application();
		await a.complete({ cv: a.cv() });
		// As a worker leaves it that was ended while drawing.
		await env.DB.prepare("UPDATE jobs_jobs SET status = 'preparing' WHERE id = ?").bind(a.job.id).run();
		await env.DB.prepare("UPDATE jobs_cvs SET pdf_key = NULL, pdf_hash = NULL, pdf_size = NULL, pdf_as_of = NULL, pdf_problem = ?").bind(UNFINISHED).run();
		await job();
		expect(await a.get()).toMatchObject({ status: "preparing", nextStep: expect.stringContaining("Workers Paid") });
		await runTasks(env as unknown as AppEnv);
		expect((await a.get()).status).toBe("ready");
	});
});

describe("texts of ads from before migration 0014", () => {
	it("are read from R2, and are in the database from then on", async () => {
		const texts = [`Old ad ${uuid()}`, `Another ${uuid()}`];
		const hashes = await Promise.all(texts.map((t) => sha256Hex(t)));
		await Promise.all(texts.map((t, i) => env.FILES.put(`postings/${hashes[i]}`, t)));
		const [a, b] = [await job(), await job()];
		await env.DB.batch([a, b].map((j, i) => env.DB.prepare("UPDATE jobs_jobs SET posting_hash = ? WHERE id = ?").bind(hashes[i], j.id)));
		await env.DB.prepare("INSERT INTO jobs_postings (hash) VALUES (?)").bind(hashes[1]).run();
		expect((await ok(signIn(), "GET", `/jobs/${a.id}`)).posting).toBe(texts[0]);
		await runTasks(env as unknown as AppEnv);
		const { results } = await env.DB.prepare("SELECT text FROM jobs_postings WHERE hash IN (?, ?) ORDER BY text DESC").bind(...hashes).all<{ text: string }>();
		expect(results.map((r) => r.text)).toEqual(texts);
	});
});
