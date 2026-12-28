import { beforeAll, describe, expect, it } from "vitest";
import { act, agent, application, call, job, ok, posting, signIn, workFor } from "./helpers";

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
