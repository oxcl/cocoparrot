import { env, SELF } from "cloudflare:test";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { nameFor } from "../src/cv/names";
import type { AppEnv } from "../src/lib";
import { tellWebsite } from "../src/website";
import { application, BASE, call, entry, ok, signIn, unique, uuid, LETTER } from "./helpers";
import { readPdf } from "./pdf";

const t = signIn();
const e = env as unknown as AppEnv;
const pdf = async (path: string) => readPdf(new Uint8Array(await (await SELF.fetch(`${BASE}/api${path}`, { headers: { authorization: `Bearer ${t}` } })).arrayBuffer()));

beforeAll(async () => {
	await ok(t, "PUT", "/profile/basics", { name: "Robin Example", email: "robin@example.com" });
	await ok(t, "PUT", "/settings", { websiteUrl: "https://robin.example.com/", mailDomain: "@Example.com" });
});
afterAll(async () => {
	await ok(t, "PUT", "/website-hook", { url: "" });
	await ok(t, "PUT", "/settings", { websiteUrl: "", mailDomain: "" });
	vi.unstubAllGlobals();
});

describe("the name of an application", () => {
	it("is one word of many, kept, and never given twice, also when all are taken", async () => {
		const id = uuid();
		const name = await nameFor(e, "job_id", id);
		expect(name).toMatch(/^jh-[a-z]+$/);
		expect(await nameFor(e, "job_id", id)).toBe(name);
		const names = new Set<string>();
		for (let i = 0; i < 400; i++) names.add(await nameFor(e, "job_id", uuid()));
		expect(names.size).toBe(400);
		expect([...names].every((n) => /^jh-[a-z]+(-[a-z]+)?$/.test(n) && n.length <= 40)).toBe(true);
		const both = await Promise.all([1, 2, 3].map(() => nameFor(e, "resume_id", id)));
		expect(new Set(both).size).toBe(1);
		await env.DB.prepare("DELETE FROM jobs_names").run();
	});

	it("is on its CV, in its form and its page, and a new round keeps it", async () => {
		const a = await application();
		const w = await a.claim();
		expect(w.email).toMatch(/^jh-[a-z]+@example\.com$/);
		await call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, cv: a.cv(), answers: [{ question: "Your email?", basics: "email" }] });
		const { cv, answers, status } = await a.get();
		expect(status).toBe("ready");
		expect(cv).toMatchObject({ email: w.email, alias: w.email.split("@")[0], website: "https://robin.example.com/" });
		expect(answers[0].text).toBe(w.email);
		const before = await pdf(`/jobs/${a.job.id}/cv.pdf`);
		expect(before.text).toContain(w.email);
		expect(before.text).not.toContain("robin@example.com");
		expect(before.links).toContain("https://robin.example.com/");

		// The one in the basics is for the general resume alone; the forms of applications don't follow it.
		await ok(t, "PUT", "/profile/basics", { email: "other@example.com" });
		expect((await a.get()).answers[0].text).toBe(w.email);
		await ok(t, "PUT", "/settings", { mailDomain: "" });
		expect((await a.get()).answers[0].text).toBe("other@example.com");
		expect((await a.get()).cv.email).toBe("other@example.com");
		await ok(t, "PUT", "/settings", { mailDomain: "example.com" });
		expect((await a.get()).answers[0].text).toBe(w.email);
		await ok(t, "PUT", "/profile/basics", { email: "robin@example.com" });

		// The mail that comes in says which job it is about.
		expect((await ok(t, "GET", `/jobs?q=${encodeURIComponent(w.email)}`)).jobs.map((j: any) => j.id)).toEqual([a.job.id]);
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "preparing" });
		expect((await a.claim()).email).toBe(w.email);
	});

	it("is a page that only its address leads to, from when it is ready", async () => {
		const sent: any[] = [];
		vi.stubGlobal("fetch", async (_: string, init: RequestInit) => {
			sent.push(JSON.parse(init.body as string));
			return new Response(null, { status: 204 });
		});
		const [general] = (await ok(t, "GET", "/resumes")).resumes;
		await ok(t, "PUT", `/resumes/${general.id}`, { entries: [{ id: (await entry()).id }] });
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		await ok(t, "PUT", "/website-hook", { url: "https://site.example/hook" });
		await tellWebsite(e);
		const { cv } = await a.get();
		const mine = () => sent.at(-1).profile.pages.find((p: any) => p.path === `/${cv.alias}`);
		expect(mine()).toBeUndefined();
		expect(sent.at(-1).profile.pages[0]).toMatchObject({ path: "/", listed: true, email: "robin@example.com" });

		await call(t, "POST", `/today/${(await a.item("rewrite")).id}/rewrite`, { text: "In **my**{hl} words" });
		await tellWebsite(e);
		expect(mine()).toMatchObject({ listed: false, email: cv.email, entries: [{ id: a.entry.id, bullets: [{ text: a.bullet.text }, { text: "In **my**{hl} words" }] }] });
		// Whom it is for is said in one place, for the owner's dashboard, and nowhere the page is made from.
		expect(mine().application).toEqual({ company: a.job.company, title: a.job.title, submittedAt: null });
		mine().application = null;
		expect(JSON.stringify(sent.at(-1))).not.toContain(a.job.company);
		// Now that there is such a page, the CV leads to it.
		expect((await a.get()).cv.website).toBe(`https://robin.example.com/${cv.alias}`);
		const { links, text } = await pdf(`/jobs/${a.job.id}/cv.pdf`);
		expect(links).toContain(`https://robin.example.com/${cv.alias}`);
		expect(text).toContain("In my words");

		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "rejected" });
		await tellWebsite(e);
		expect(mine().application.submittedAt).toBeGreaterThan(0);
	});

	it("belongs to every resume but the general one", async () => {
		const [general] = (await ok(t, "GET", "/resumes")).resumes;
		expect(general).toMatchObject({ alias: null, email: "robin@example.com" });
		const r = await ok(t, "POST", "/resumes", { name: "Backend", path: `/${unique()}`, entries: [{ id: (await entry()).id }] });
		expect(r.email).toBe(`${r.alias}@example.com`);
		expect((await pdf(`/resumes/${r.id}/cv.pdf`)).text).toContain(r.email);
		expect((await call(t, "PUT", `/resumes/${r.id}`, { path: "/jh-mine" })).status).toBe(400);
	});

	it("needs a domain that is one", async () => {
		expect((await call(t, "PUT", "/settings", { mailDomain: "me@example.com" })).status).toBe(400);
		expect((await ok(t, "PUT", "/settings", { mailDomain: "example.com" })).mailDomain).toBe("example.com");
	});
});
