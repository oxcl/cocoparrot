import { env, SELF } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { everyMinute } from "../src/cron";
import type { AppEnv } from "../src/lib";
import { act, agent, application, BASE, call, job, ok, posting, signIn, workFor } from "./helpers";

const t = signIn();
const FORM = [
	{ question: "First Name", required: true },
	{ question: "Resume/CV", required: true },
	{ question: "Why us?", required: true, max: 60 },
	{ question: "Do you need a visa?", options: ["Yes", "No"] },
	{ question: "Expected pay", required: true },
];
const field = (question: string, over: object = {}) => ({ question, required: false, options: [], max: null, ...over });

beforeAll(() => ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel" }));

describe("the form of a job", () => {
	it("is saved with the job by who finds it, and refused when it makes no sense", async () => {
		const { key } = await agent(["search"]);
		const { job: j } = await ok(key, "POST", "/jobs", posting({ form: FORM }));
		expect((await ok(t, "GET", `/jobs/${j.id}`)).form[2]).toEqual(field("Why us?", { required: true, max: 60 }));
		for (const form of ["a name and a letter", [{ required: true }], [{ question: "Q", required: "yes" }], [{ question: "Q", max: 0 }]]) expect((await call(key, "POST", "/jobs", posting({ form }))).status, JSON.stringify(form)).toBe(400);
	});

	it("is asked for, for the jobs without one, until somebody looked", async () => {
		const { key } = await agent(["search"]);
		const [a, b, sent] = [await job(), await job(), await job()];
		await ok(t, "POST", `/jobs/${sent.id}/submitted`, {});
		const guide = () => ok<string>(key, "GET", "/guide");
		const first = await guide();
		expect([a, b, sent].map((j) => first.includes(j.id))).toEqual([true, true, false]);
		await ok(key, "PUT", `/jobs/${a.id}/form`, { form: FORM });
		await ok(key, "PUT", `/jobs/${b.id}/form`, { form: "unknown" });
		const then = await guide();
		expect([a, b].map((j) => then.includes(j.id))).toEqual([false, false]);
		expect((await ok(t, "GET", `/jobs/${b.id}`)).form).toBeNull();
		expect((await call(key, "PUT", `/jobs/${b.id}/form`, {})).status).toBe(400);
		expect((await call((await agent(["work"])).key, "PUT", `/jobs/${b.id}/form`, { form: [] })).status).toBe(403);
	});

	it("is what the application answers, in its words, choices and lengths; the rest is the owner's", async () => {
		const a = await application();
		const { key } = await agent(["search"]);
		await ok(key, "PUT", `/jobs/${a.job.id}/form`, { form: FORM });
		expect((await a.claim()).job.form).toHaveLength(5);
		const answers = (why: string, visa: string) => ({ cv: a.cv(), answers: [{ question: "do you need a visa", text: visa, sources: [a.material.id] }, { question: "why us", text: why, sources: [a.material.id] }] });
		expect((await a.complete(answers("I build maps.", "Not at all"))).data.error).toContain("Yes | No");
		expect((await a.complete(answers("I build maps. ".repeat(5), "No"))).data.error).toContain("the form takes 60");
		expect((await a.complete(answers("I build maps.", "No"))).status).toBe(200);
		for (const q of ["Why us?", "Do you need a visa?"]) expect((await act((await a.item("rewrite", q)).id, "accept")).status).toBe(200);
		const { data } = await a.item("submit");
		expect(data.answers).toEqual([{ question: "Why us?", text: "I build maps." }, { question: "Do you need a visa?", text: "No" }]);
		expect(data.left).toEqual([field("Expected pay", { required: true })]);
		expect(data.formSeen).toBe(true);
	});

	it("has an application that was there before written anew, when it asks for more than the usual", async () => {
		const { key } = await agent(["search"]);
		for (const [form, status] of [[FORM.slice(0, 2), "done"], [FORM, "waiting"]] as const) {
			const a = await application();
			await a.complete({ cv: a.cv() });
			expect((await a.item("submit")).data).toMatchObject({ left: [], formSeen: false });
			await ok(key, "PUT", `/jobs/${a.job.id}/form`, { form });
			expect((await workFor("write", a.job.id)).status).toBe(status);
		}
	});

	it("may be answered with a field of the basics in other words", async () => {
		await ok(t, "PUT", "/profile/basics", { visa: "None needed in the EU" });
		const a = await application();
		await ok((await agent(["search"])).key, "PUT", `/jobs/${a.job.id}/form`, { form: FORM });
		const say = (answer: object) => a.complete({ cv: a.cv(), answers: [{ question: "Do you need a visa?", basics: "visa", ...answer }] });
		expect((await say({})).status).toBe(400);
		expect((await say({ text: "No" })).status).toBe(200);
		expect((await a.item("rewrite", "visa")).data).toMatchObject({ draft: "No", sources: [] });
	});
});

describe("a job one applies to by mail", () => {
	const mail = { to: "jobs@example.com", subject: "Engineer, Mika Beispiel" };
	const byMail = async () => {
		const a = await application();
		await ok((await agent(["search"])).key, "PUT", `/jobs/${a.job.id}/form`, { form: [] });
		return a;
	};

	it("gets the whole mail, to be sent from the owner's own mail app", async () => {
		const a = await byMail();
		expect((await a.complete({ cv: a.cv() })).data.error).toContain("mail is missing");
		expect((await a.complete({ cv: a.cv(), mail: { ...mail, to: "ask Tim" } })).data.error).toContain("mail.to must be a mail address");
		expect((await a.complete({ cv: a.cv(), mail: { to: mail.to } })).status).toBe(400);
		expect((await a.complete({ cv: a.cv(), mail })).status).toBe(200);
		expect((await a.get()).cv).toMatchObject({ mail, pdfLater: null });
		const item = await a.item("submit");
		expect(item).toMatchObject({ title: "Send the application by email", data: { mail, details: [], formSeen: true, pdf: { size: expect.any(Number) }, letter: expect.stringContaining("Mika Beispiel") } });

		const login = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" }, body: "username=owner&password=password", redirect: "manual" });
		const cookie = login.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
		expect(await (await SELF.fetch(`${BASE}/jobs/${a.job.id}`, { headers: { cookie } })).text()).toContain("mailto:jobs@example.com?subject=Engineer%2C%20Mika%20Beispiel");
	});

	it("says so when nobody knows the address, and has no mail when there is a form after all", async () => {
		const [a, b, c] = [await byMail(), await byMail(), await application()];
		await a.complete({ cv: a.cv(), mail: { ...mail, to: "unknown" } });
		expect((await a.item("submit")).data.mail).toEqual({ ...mail, to: "" });
		await b.complete({ cv: b.cv(), mail: null });
		await c.complete({ cv: c.cv() });
		for (const x of [b, c]) expect((await x.item("submit")).data).toMatchObject({ mail: null, details: expect.arrayContaining([{ name: "Name", text: "Mika Beispiel" }]) });
	});
});

describe("a CV without its file", () => {
	it("says why, and whether it comes by itself", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		const later = async () => (await a.get()).cv.pdfLater;
		expect(await later()).toMatchObject({ soon: false, says: expect.stringContaining("waits for you in Today") });
		await act((await a.item("rewrite")).id, "rewrite", { text: "In my words" });
		expect(await a.get()).toMatchObject({ status: "ready", cv: { pdfLater: null } });

		// A change whose request broke off before the file was made: the next minute makes it.
		await env.DB.prepare("UPDATE jobs_bullets SET text = 'Other words' WHERE id = ?").bind(a.bullet.id).run();
		expect(await a.get()).toMatchObject({ cv: { pdf: null, pdfLater: { soon: true, says: expect.stringContaining("being made") } } });
		expect((await a.item("submit")).data.pdfLater).toMatchObject({ soon: true });
		await everyMinute(env as unknown as AppEnv, 60_000);
		expect((await a.get()).cv).toMatchObject({ pdf: { size: expect.any(Number) }, pdfLater: null });
	});
});
