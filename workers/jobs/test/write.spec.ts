// From a claim of Write to the file that is sent: what agents may put on a CV, what the owner has to do, and that no
// word goes out that isn't the owner's.
import { env, SELF } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { runTasks } from "../src/cron";
import { makeFile } from "../src/cv/file";
import { settleApplications } from "../src/jobs/settle";
import type { Right } from "../src/caller";
import type { AppEnv } from "../src/lib";
import { KINDS } from "../src/work/claims";
import { act, agent, application, BASE, call, capturePushes, entry, lastActivity, material, ok, phone, signIn, undo, unique, uuid, workFor, LETTER } from "./helpers";
import { readPdf } from "./pdf";

const t = signIn();
const e = env as unknown as AppEnv;
type Application = Awaited<ReturnType<typeof application>>;
const INTRO = { id: uuid(), label: "General", text: "I ship whole products." };

beforeAll(() => ok(t, "PUT", "/profile/basics", { name: "Mika Beispiel", email: "mika@example.com", earliestStart: "In May", visa: "Blue Card", intros: [INTRO] }));

async function pdf(jobId: string): Promise<{ status: number; text: string; bytes: string; headers: Headers }> {
	const res = await SELF.fetch(`${BASE}/api/jobs/${jobId}/cv.pdf`, { headers: { authorization: `Bearer ${t}` } });
	if (res.status !== 200) return { status: res.status, text: (await res.json<{ error: string }>()).error, bytes: "", headers: res.headers };
	const file = new Uint8Array(await res.arrayBuffer());
	return { status: 200, text: (await readPdf(file)).text, bytes: file.join(), headers: res.headers };
}
const refused = async (a: Application, claim: { id: string; claim: string }, result: object) => {
	const r = await call(a.key, "POST", `/work/${claim.id}/complete`, { claim: claim.claim, letter: LETTER, ...result });
	expect(r.status, JSON.stringify(r.data)).toBe(400);
	return r.data.error as string;
};

describe("a result of Write", () => {
	it("becomes a CV, and an item for everything that isn't the owner's yet", async () => {
		const a = await application();
		const r = await a.complete({
			cv: { introId: INTRO.id, ...a.cv("offline") },
			drafts: [a.draft("offline", { skills: ["Kotlin"], angle: "Scale" })],
			answers: [
				{ question: "When can you start?", basics: "earliestStart" },
				{ question: "Why us?", text: "Because of maps", sources: [a.material.id] },
			],
			questions: [{ question: "How many users?", why: "They ask for scale", entryId: a.entry.id }],
		});
		expect(r).toEqual({ status: 200, data: { job: { id: a.job.id }, drafts: [{ key: "offline", id: expect.any(String) }] } });
		const job = await a.get();
		expect(job).toMatchObject({
			status: "preparing",
			nextStep: "Write what Today asks for this job.",
			cv: { intro: INTRO, pdf: null, entries: [{ id: a.entry.id, bullets: [{ id: a.bullet.id, author: "owner" }, { id: r.data.drafts[0].id, author: "ai", text: "Draft offline", sources: [a.material.id], skills: ["Kotlin"], angle: "Scale" }] }] },
			answers: [
				{ question: "When can you start?", text: "In May", author: "basics" },
				{ question: "Why us?", text: "Because of maps", author: "ai" },
			],
		});
		const about = { id: a.job.id, title: "Engineer", company: a.job.company, url: a.job.url };
		expect(job.items).toHaveLength(3);
		expect(await a.item("rewrite", "Draft offline")).toMatchObject({
			job: about,
			section: "todo",
			title: "Write a line about Engineer, Acme GmbH in your words",
			data: { kind: "bullet", draft: "Draft offline", sources: [{ id: a.material.id, text: a.material.text }], entry: { id: a.entry.id, title: "Engineer, Acme GmbH" } },
		});
		expect(await a.item("rewrite", "Because")).toMatchObject({ title: "Check the answer to: Why us?", data: { kind: "answer", draft: "Because of maps", question: "Why us?", sources: [{ id: a.material.id }] } });
		const asked = await a.item("answer");
		expect(asked).toMatchObject({ title: "How many users?", why: "They ask for scale", data: { question: "How many users?", reason: "They ask for scale" } });
		expect((await call(t, "POST", "/jobs/status", { ids: [a.job.id], status: "ready" })).data.error).toContain("its CV has bullets the owner hasn't rewritten; it has form answers the owner hasn't accepted; questions are waiting for the owner's answer");
		expect(await pdf(a.job.id)).toMatchObject({ status: 409, text: expect.stringContaining("hasn't rewritten") });
		expect(job.activity.slice(0, 2).map((x: { action: string }) => x.action)).toEqual(["job.write", "bullet.add"]);
	});

	it("is refused, with what to fix, when it breaks a rule", async () => {
		const [a, b] = [await application(), await application()];
		const w = await a.claim();
		const no = (result: object) => refused(a, w, { cv: a.cv(), ...result });
		const [off, gone] = [await entry({ onCv: false }), await entry()];
		const lost = await material(gone.id);
		await ok(t, "DELETE", `/profile/entries/${gone.id}`);
		const { key } = await agent(["manage"]);
		const loose = await ok(key, "POST", "/profile/bullets", { entryId: a.entry.id, text: "By an agent", sources: [a.material.id] });

		// No source, no bullet.
		expect(await no({ cv: a.cv("x"), drafts: [a.draft("x", { sources: undefined })] })).toContain("drafts[0].sources is missing");
		expect(await no({ cv: a.cv("x"), drafts: [a.draft("x", { sources: [] })] })).toContain("drafts[0].sources is missing");
		expect(await no({ cv: a.cv("x"), drafts: [a.draft("x", { sources: [b.material.id] })] })).toContain(`there is no material ${b.material.id} in this entry`);
		expect(await no({ cv: a.cv("x"), drafts: [a.draft("x", { sources: [lost.id] })] })).toContain(`there is no material ${lost.id}`);
		expect(await no({ answers: [{ question: "Q", text: "A" }] })).toContain("answers[0].sources is missing");
		expect(await no({ answers: [{ question: "Q", text: "A", sources: [lost.id] }] })).toContain(`there is no material ${lost.id}`);
		expect(await no({ answers: [{ question: "Q", basics: "phone" }] })).toContain("hasn't filled in phone");
		expect(await no({ answers: [{ question: "Q", basics: "intros" }] })).toContain("must be one of: name, email");
		expect(await no({ answers: [{ question: "Q", basics: "email", sources: [] }] })).toContain("not both");
		// Only what is on CVs, and only what the owner wrote or this job was drafted.
		expect(await no({ cv: { entries: [{ id: off.id, bullets: [] }] } })).toBe(`cv.entries[0].id: the owner keeps the entry ${off.id} off CVs. Leave it out`);
		expect(await no({ cv: { entries: [{ id: gone.id, bullets: [] }] } })).toBe(`cv.entries[0].id: there is no entry ${gone.id}`);
		expect(await no({ cv: a.cv(loose.id) })).toContain("hasn't rewritten this bullet");
		expect(await no({ cv: a.cv(b.bullet.id) })).toContain("must be the id of a bullet of this entry");
		expect(await no({ cv: { entries: [] } })).toContain("at least one entry");
		expect(await no({ cv: a.cv(a.bullet.id) })).toContain("on it already");
		expect(await no({ cv: { introId: uuid(), ...a.cv() } })).toContain("introId isn't one of");
		expect(await no({ drafts: [a.draft("x")] })).toContain("The draft x isn't on the CV");
		expect(await no({ cv: a.cv("x"), drafts: [a.draft("x"), a.draft("x")] })).toContain("Two drafts have the key x");
		expect(await no({ questions: [{ question: "Q" }] })).toBe("questions[0].why is missing");
		expect(await no({ questions: [{ question: "Q", why: "W", entryId: gone.id }] })).toContain("there is no entry");
		// None of it cost the claim or left anything behind.
		expect((await a.get()).cv).toBeNull();
		expect((await ok(t, "GET", `/profile/entries/${a.entry.id}`)).bullets).toHaveLength(2);
		expect((await call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, cv: a.cv() })).status).toBe(200);
	});

	it("takes the guide's example as it is", async () => {
		const [entryId, bulletId, materialId] = [1, 2, 3].map((n) => `6f1d1f3e-0000-4000-a000-00000000000${n}`);
		await entry({ id: entryId });
		await ok(t, "POST", "/profile/bullets", { id: bulletId, entryId, text: "Mine" });
		await ok(t, "POST", "/profile/material", { id: materialId, entryId, text: "It had an offline cache" });
		const a = await application();
		expect((await a.complete(KINDS.write.example)).status).toBe(200);
	});

	it("isn't written when what it uses changed since it was checked", async () => {
		const a = await application();
		const w = await a.claim();
		const row = { job_id: a.job.id } as Parameters<typeof KINDS.write.complete>[2];
		const by = { kind: "agent", id: uuid(), name: "x", rights: new Set<Right>() } as const;
		const planned = await KINDS.write.complete(e, by, row, { cv: a.cv("x"), drafts: [a.draft("x")], letter: LETTER }, null, Date.now());
		await ok(t, "DELETE", `/profile/material/${a.material.id}`);
		await expect(env.DB.batch(planned.statements)).rejects.toThrow();
		expect((await a.get()).cv).toBeNull();
		expect(await refused(a, w, { cv: a.cv("x"), drafts: [a.draft("x")] })).toContain("there is no material");
	});

	it("writes a draft once when it is sent twice", async () => {
		const a = await application();
		const w = await a.claim();
		const send = () => call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, cv: a.cv("x"), drafts: [a.draft("x")] });
		const both = await Promise.all([send(), send()]);
		expect(both[0]).toEqual(both[1]);
		expect((await a.get()).cv.entries[0].bullets).toHaveLength(2);
		expect((await a.get()).items).toHaveLength(1);
	});
});

describe("becoming ready", () => {
	it("happens by itself when nothing is open, with the file", async () => {
		const a = await application();
		await a.complete({ cv: { introId: INTRO.id, ...a.cv() }, answers: [{ question: "Start?", basics: "earliestStart" }], letter: { text: "Dear team,\n\nI like maps.\n\nKind regards,", sources: [a.material.id] } });
		const job = await a.get();
		expect(job).toMatchObject({ status: "ready", cv: { pdf: { size: expect.any(Number) } } });
		expect(job.items).toMatchObject([{ type: "submit", title: "Submit the application", why: "The CV and the cover letter are ready", data: { url: a.job.url, pdf: job.cv.pdf, letter: "Dear team,\n\nI like maps.\n\nKind regards,\nMika Beispiel", details: expect.arrayContaining([{ name: "Name", text: "Mika Beispiel" }, { name: "Email", text: job.cv.email }]), answers: [{ question: "Start?", text: "In May" }], deadline: null } }]);
		expect(job.activity[0]).toMatchObject({ actor: "system", action: "job.status", summary: `Engineer, ${a.job.company} is ready to submit` });
		const file = await pdf(a.job.id);
		expect(file.headers.get("content-type")).toBe("application/pdf");
		expect(file.headers.get("content-disposition")).toContain('inline; filename="CV Mika Beispiel, ');
		for (const said of ["Mika Beispiel", INTRO.text, a.bullet.text]) expect(file.text).toContain(said);
		for (const never of ["Blue Card", "In May"]) expect(file.text).not.toContain(never);
	});

	it("waits for the last draft; only the owner's words are in the file", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("1", "2"), drafts: [a.draft("1"), a.draft("2")], answers: [{ question: "Why?", text: "An agent's reason", sources: [a.material.id] }] });
		await act((await a.item("rewrite", "Draft 1")).id, "rewrite", { text: "First, my way" });
		expect((await a.get()).status).toBe("preparing");
		await act((await a.item("rewrite", "Draft 2")).id, "rewrite", { text: "Second, my way" });
		expect((await a.get()).status).toBe("preparing");
		await act((await a.item("rewrite", "reason")).id, "accept");
		const job = await a.get();
		expect(job).toMatchObject({ status: "ready", answers: [{ text: "An agent's reason", author: "owner", draft: "An agent's reason" }] });
		const { text } = await pdf(a.job.id);
		for (const mine of ["First, my way", "Second, my way", a.bullet.text]) expect(text).toContain(mine);
		expect(text).not.toContain("Draft");
		expect(text).not.toContain("agent");
	});

	it("tells the owner once for each event", async () => {
		await capturePushes(async (pushes) => {
			await phone();
			const said = () => [...new Set(pushes.splice(0).map((p) => `${p.data.kind} ${p.data.notice}: ${p.data.message}`))];
			const a = await application();
			const name = `Engineer, ${a.job.company}`;
			said();
			await env.DB.prepare("UPDATE jobs_settings SET told_at = NULL").run();
			await a.complete({ cv: a.cv("1", "2"), drafts: [a.draft("1"), a.draft("2")], questions: [{ question: "Q?", why: "W" }] });
			expect(said()).toEqual([`notice write: ${name}: 2 texts to rewrite and 1 question to answer.`]);
			await act((await a.item("answer")).id, "dismiss");
			await act((await a.item("rewrite", "1")).id, "drop");
			expect(said()).toEqual([]);
			// Told of an application a moment ago: another one is news only after a while.
			await env.DB.prepare("UPDATE jobs_settings SET told_at = 1").run();
			await act((await a.item("rewrite", "2")).id, "rewrite", { text: "Mine" });
			expect(said()).toEqual([`notice ready: ${name} is ready to submit.`]);
		});
	});

	it("is refused, and said, while a character can't be printed, and follows once it is gone", async () => {
		await capturePushes(async (pushes) => {
			await phone();
			const a = await application();
			await ok(t, "PUT", `/profile/bullets/${a.bullet.id}`, { text: "Worked in 漢" });
			await a.complete({ cv: a.cv() });
			const job = await a.get();
			expect(job).toMatchObject({ status: "preparing", cv: { pdf: null }, nextStep: expect.stringContaining("no character for “漢” (U+6F22") });
			expect((await call(t, "POST", "/jobs/status", { ids: [a.job.id], status: "ready" }))).toMatchObject({ status: 409, data: { error: expect.stringContaining("“漢”") } });
			await runTasks(e);
			expect(new Set(pushes.filter((p) => p.data.notice === "cv").map((p) => p.data.message)).size).toBe(1);
			expect(pushes.filter((p) => p.data.notice === "cv" && p.data.message.includes(a.job.company)).length).toBe(new Set(pushes.map((p) => p.token)).size);
			await ok(t, "PUT", `/profile/bullets/${a.bullet.id}`, { text: "Worked in China" });
			expect((await a.get()).status).toBe("ready");
		});
	});
});

describe("before it is sent", () => {
	const ready = async (contacts = 0) => {
		const a = await application(contacts);
		await a.complete({ cv: { introId: INTRO.id, ...a.cv() }, answers: [{ question: "Mail?", basics: "email" }] });
		expect((await a.get()).status).toBe("ready");
		return a;
	};

	it("the file follows the profile, and nothing else is made anew", async () => {
		const a = await ready();
		const seen = new Set<string>();
		const changed = async (says: string) => {
			const { cv, status } = await a.get();
			expect(status).toBe("ready");
			expect(seen.has(cv.pdf.hash), says).toBe(false);
			seen.add(cv.pdf.hash);
			expect((await pdf(a.job.id)).text).toContain(says);
		};
		await changed(a.bullet.text);
		await ok(t, "PUT", `/profile/bullets/${a.bullet.id}`, { text: "Said better" });
		await changed("Said better");
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { data: { organization: "Renamed SE", title: "Engineer" } });
		await changed("Renamed SE");
		await ok(t, "PUT", "/profile/basics", { location: `Bonn ${unique()}`, email: "new@example.com" });
		await changed("new@example.com");
		expect((await a.get()).answers[0].text).toBe("new@example.com");
		await ok(t, "PUT", "/profile/basics", { intros: [{ ...INTRO, text: "Another intro." }] });
		await changed("Another intro.");
		const language = await ok(t, "POST", "/profile/languages", { language: "Esperanto", level: "B1" });
		await changed("Esperanto (intermediate, B1)");
		await ok(t, "PUT", "/settings", { websiteUrl: "https://mika.example.com" });
		await changed("mika.example.com");
		await ok(t, "DELETE", `/profile/languages/${language.id}`);

		const { hash } = (await a.get()).cv.pdf;
		await ok(t, "POST", "/profile/bullets", { entryId: a.entry.id, text: "Not on this CV" });
		await material(a.entry.id);
		expect((await a.get()).cv.pdf.hash).toBe(hash);
		await ok(t, "PUT", "/profile/basics", { email: "mika@example.com", intros: [INTRO] });
	});

	it("an entry that is taken off CVs leaves it, and comes back", async () => {
		const a = await application();
		const other = await entry({ type: "project", data: { title: `Side ${unique()}` } });
		await a.complete({ cv: { entries: [...a.cv("x").entries, { id: other.id, bullets: [] }] }, drafts: [a.draft("x")] });
		const item = await a.item("rewrite");
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { onCv: false });
		// Its draft needs no words any more, so the rest is ready.
		const job = await a.get();
		expect(job).toMatchObject({ status: "ready", cv: { entries: [{ id: other.id }] }, items: [{ type: "submit" }] });
		expect((await pdf(a.job.id)).text).not.toContain("Acme");
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { onCv: true });
		expect(await a.get()).toMatchObject({ status: "preparing", items: [{ id: item.id, type: "rewrite" }] });
		await ok(t, "DELETE", `/profile/entries/${a.entry.id}`);
		expect((await a.get()).status).toBe("ready");
		await ok(t, "PUT", `/profile/entries/${other.id}`, { onCv: false });
		expect(await a.get()).toMatchObject({ status: "preparing", nextStep: "Its CV can't be made. There is nothing on it that may be on a CV." });
	});

	it("undoing a rewrite makes it a draft again, reopens its item and takes the job back, without new Write work", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		const item = await a.item("rewrite");
		await act(item.id, "rewrite", { text: "Mine now" });
		const rewrite = (await a.get()).activity.find((x: { action: string }) => x.action === "bullet.rewrite");
		expect((await a.get()).status).toBe("ready");
		expect((await undo(rewrite.id)).status).toBe(200);
		expect(await a.get()).toMatchObject({ status: "preparing", items: [{ id: item.id, type: "rewrite", data: { draft: "Draft x" } }], cv: { pdf: null } });
		expect((await workFor("write", a.job.id)).status).toBe("done");
		// The same words again are no retry of what was undone.
		expect((await act(item.id, "rewrite", { text: "Mine now" })).data).toEqual({ ok: true });
		expect(await a.get()).toMatchObject({ status: "ready", cv: { entries: [{ bullets: [{}, { text: "Mine now", author: "owner", draft: "Draft x" }] }] } });
	});

	it("only what is ready by itself is sent as ready: a job that opens at that moment isn't", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		const { id } = await a.item("rewrite");
		await Promise.all([act(id, "rewrite", { text: "Mine" }), settleApplications(e), settleApplications(e)]);
		await settleApplications(e);
		const { activity, status } = await a.get();
		expect(status).toBe("ready");
		expect(activity.filter((x: { summary: string }) => x.summary.endsWith("is ready to submit"))).toHaveLength(1);
	});

	it("submitting freezes the file, even when a bullet is edited later", async () => {
		const a = await ready(2);
		const before = await pdf(a.job.id);
		expect((await call(t, "POST", `/jobs/${a.job.id}/submitted`, {})).status).toBe(200);
		const sent = await a.get();
		await ok(t, "PUT", `/profile/bullets/${a.bullet.id}`, { text: "Written after sending" });
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { onCv: false });
		await ok(t, "PUT", "/profile/basics", { email: "later@example.com" });
		await runTasks(e);
		// Nor does one that was being made at the moment of sending take its place.
		await makeFile(e, a.job.id);
		expect((await pdf(a.job.id)).bytes).toBe(before.bytes);
		const now = await a.get();
		expect(now).toMatchObject({ status: "submitted", cv: { pdf: sent.cv.pdf }, answers: [{ text: "mika@example.com" }] });

		// Its contacts are written to, each once.
		const messages = now.items.filter((i: { type: string }) => i.type === "message");
		expect(messages).toHaveLength(2);
		expect(messages[0]).toMatchObject({ title: "Write to A. Example, Lead", data: { contact: { name: "A. Example", role: "Lead", link: "https://example.com", facts: "f", matching: "m" } } });
		await act(messages[0].id, "done");
		await act(messages[1].id, "dismiss");
		expect((await a.get()).items).toEqual([]);
		expect((await lastActivity()).summary).toBe("Not needed: Write to A. Example, Lead");

		// Whatever happens next, and also when taking it back was a mistake.
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "interview" });
		expect((await pdf(a.job.id)).bytes).toBe(before.bytes);
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { onCv: true });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "ready" });
		const back = (await a.get()).activity[0].id;
		expect((await pdf(a.job.id)).text).toContain("Written after sending");
		expect((await undo(back)).status).toBe(200);
		expect(await a.get()).toMatchObject({ status: "interview", submittedAt: sent.submittedAt, cv: { pdf: sent.cv.pdf } });
		expect((await pdf(a.job.id)).bytes).toBe(before.bytes);
		await ok(t, "PUT", "/profile/basics", { email: "mika@example.com" });
	});

	it("never shows the file of one submission as that of another", async () => {
		const a = await ready();
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "ready" });
		const first = (await a.get()).activity[0].id;
		await ok(t, "PUT", `/profile/bullets/${a.bullet.id}`, { text: "The second time" });
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "ready" });
		expect((await undo(first)).status).toBe(200);
		expect(await a.get()).toMatchObject({ status: "submitted", cv: { pdf: null } });
		expect((await pdf(a.job.id)).status).toBe(404);
	});

	it("another day of sending keeps the file that was sent", async () => {
		const a = await ready();
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		await ok(t, "PUT", `/jobs/${a.job.id}`, { submittedAt: Date.now() - 5 * 86_400_000 });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "ready" });
		const back = (await a.get()).activity[0].id;
		await ok(t, "PUT", `/profile/bullets/${a.bullet.id}`, { text: "After it was sent" });
		expect((await undo(back)).status).toBe(200);
		expect((await pdf(a.job.id)).text).not.toContain("After it was sent");
	});

	it("submitting right after an edit sends the edit", async () => {
		const a = await ready();
		await env.DB.prepare("UPDATE jobs_bullets SET text = 'At the last moment' WHERE id = ?").bind(a.bullet.id).run();
		await env.DB.prepare("INSERT INTO jobs_activity (at, actor, action, kind, target_type, target_id, summary) VALUES (1, 'owner', 'bullet.edit', 'other', 'bullet', ?, 'x')").bind(a.bullet.id).run();
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		expect((await pdf(a.job.id)).text).toContain("At the last moment");
	});

	it("a CV that isn't finished has no file when the job is marked submitted", async () => {
		const a = await application();
		await a.complete({ cv: a.cv("x"), drafts: [a.draft("x")] });
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		expect(await pdf(a.job.id)).toMatchObject({ status: 404 });
		expect((await a.get()).cv.pdf).toBeNull();
	});

	it("a job whose application opened again has no file when it is marked submitted, and gets one when it is finished", async () => {
		const a = await ready();
		// New Write work is something open, though nothing that is printed changed.
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "preparing" });
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		expect((await pdf(a.job.id)).status).toBe(404);
		expect((await a.get()).cv.pdf).toBeNull();
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "preparing" });
		await a.complete({ cv: a.cv() });
		expect(await a.get()).toMatchObject({ status: "ready", cv: { pdf: { size: expect.any(Number) } } });
	});

	it("what the worker does by itself isn't undone", async () => {
		const a = await ready();
		const [row] = (await a.get()).activity;
		expect(row).toMatchObject({ actor: "system", canUndo: false });
		expect((await undo(row.id)).status).toBe(409);
		expect((await workFor("write", a.job.id)).status).toBe("done");
	});

	it("text in which nothing can be seen is no text", async () => {
		const a = await application();
		const unseen = "\u200b\u2060 \ufeff";
		for (const [path, body] of [
			["/profile/bullets", { entryId: a.entry.id, text: unseen }],
			["/profile/entries", { type: "project", onCv: true, data: { title: unseen } }],
		] as const) {
			expect((await call(t, "POST", path, body)).status, path).toBe(400);
		}
		// An optional field like that is left out, and the CV is made.
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { data: { organization: "Acme GmbH", title: unseen } });
		await a.complete({ cv: a.cv() });
		expect(await a.get()).toMatchObject({ status: "ready" });
		expect((await pdf(a.job.id)).status).toBe(200);
	});

	it("answers stay as they were sent", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), answers: [{ question: "Why?", text: "Maps", sources: [a.material.id] }] });
		await act((await a.item("rewrite")).id, "rewrite", { text: "I like maps" });
		const { id } = (await a.get()).activity.find((x: { action: string }) => x.action === "answer.rewrite");
		expect((await undo(id)).status).toBe(200);
		expect(await a.get()).toMatchObject({ status: "preparing", answers: [{ text: "Maps", author: "ai" }], items: [{ type: "rewrite" }] });
		const redo = (await a.get()).activity.find((x: { action: string }) => x.action === "answer.undo");
		expect((await undo(redo.id)).status).toBe(200);
		await ok(t, "POST", `/jobs/${a.job.id}/submitted`, {});
		const undone = (await a.get()).activity.find((x: { action: string }) => x.action === "answer.redo");
		expect((await undo(undone.id)).data.error).toContain("was sent");
		expect((await a.get()).answers).toMatchObject([{ text: "I like maps", author: "owner" }]);
	});
});

describe("the one page of a CV", () => {
	it("refuses more than fits, says what has no room, and takes less", async () => {
		const a = await application();
		const say = (i: number) => `Built part ${"abcdefghijklmnopqrstuvwxyz"[i].repeat(6)} ${Array.from({ length: 30 }, (_, k) => `w${i}x${k}`).join(" ")}`;
		const drafts = Array.from({ length: 24 }, (_, i) => a.draft(`d${i}`, { text: say(i) }));
		const refused = await a.complete({ cv: a.cv(...drafts.map((d) => d.key)), drafts });
		expect(refused.status).toBe(400);
		expect(refused.data.error).toContain("The CV is longer than one page. There is no room for: ");
		expect(refused.data.error).toContain(say(23));
		expect(refused.data.error).not.toContain(a.bullet.text);
		const { id, claim } = await workFor("write", a.job.id);
		expect(claim).not.toBeNull();
		const few = drafts.slice(0, 5);
		expect((await call(a.key, "POST", `/work/${id}/complete`, { claim, letter: LETTER, cv: a.cv(...few.map((d) => d.key)), drafts: few })).status).toBe(200);
	});
});

describe("a second round", () => {
	it("follows when all questions are closed and one was answered, and gives the answers", async () => {
		const a = await application();
		const w = await a.claim();
		expect(w).toMatchObject({ previousCv: null, previousAnswers: [], asked: [] });
		await a.complete({ cv: a.cv(), questions: [{ question: "How many users?", why: "Scale", entryId: a.entry.id }, { question: "Which database?", why: "Stack" }, { question: "Salary?", why: "Form" }] });
		await act((await a.item("answer", "How many")).id, "answer", { text: "About 300" });
		await act((await a.item("answer", "Salary")).id, "answer", { text: "50,000" });
		expect((await workFor("write", a.job.id)).status).toBe("done");
		await act((await a.item("answer", "database")).id, "dismiss");
		expect((await workFor("write", a.job.id)).status).toBe("waiting");
		expect((await a.get()).status).toBe("preparing");
		const added = (await ok(t, "GET", `/profile/entries/${a.entry.id}`)).material.at(-1);
		expect(added).toMatchObject({ text: "How many users?\n\nAbout 300", addedBy: "owner" });

		const second = await a.claim();
		expect(second.asked).toEqual([
			{ question: "How many users?", answer: "How many users?\n\nAbout 300" },
			{ question: "Which database?", answer: null },
			{ question: "Salary?", answer: "Salary?\n\n50,000" },
		]);
		expect(second.previousCv.entries[0].bullets).toMatchObject([{ id: a.bullet.id }]);
		expect(JSON.stringify(second)).not.toContain("Not for agents");
		// Nothing is asked twice, however it is written.
		await a.complete({ cv: a.cv(), questions: [{ question: "how many  USERS?", why: "Again" }] });
		expect((await a.get()).status).toBe("ready");
	});

	it("isn't made when every question was dismissed", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), questions: [{ question: "Q1", why: "W" }, { question: "Q2", why: "W" }] });
		for (const q of ["Q1", "Q2"]) await act((await a.item("answer", q)).id, "dismiss");
		expect((await workFor("write", a.job.id)).status).toBe("done");
		expect((await a.get()).status).toBe("ready");
	});

	it("isn't lost when an answer comes while an agent is at work", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), questions: [{ question: "Q1", why: "W" }] });
		const q = await a.item("answer");
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "found" });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "preparing" });
		const w = await a.claim();
		await env.DB.prepare("UPDATE jobs_items SET state = 'open' WHERE id = ?").bind(q.id).run();
		await new Promise((r) => setTimeout(r, 5));
		await act(q.id, "answer", { text: "Yes" });
		await call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, cv: a.cv() });
		expect((await workFor("write", a.job.id)).status).toBe("waiting");
		expect((await a.claim()).asked).toMatchObject([{ question: "Q1", answer: "Q1\n\nYes" }]);
	});

	it("taking an answer back asks again", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), questions: [{ question: "Q1", why: "W" }] });
		const q = await a.item("answer");
		await act(q.id, "answer", { text: "Wrong" });
		expect((await undo((await lastActivity()).id)).status).toBe(200);
		expect((await a.get()).items).toMatchObject([{ id: q.id, type: "answer" }]);
		expect((await act(q.id, "answer", { text: "Right" })).status).toBe(200);
		expect((await a.claim()).asked).toEqual([{ question: "Q1", answer: "Q1\n\nRight" }]);
	});

	it("may have any number of drafts, also in a later round, and asks only for those on the CV", async () => {
		const a = await application();
		const keys = Array.from({ length: 12 }, (_, i) => `n${i}`);
		const first = await a.complete({ cv: a.cv(...keys), drafts: keys.map((k) => a.draft(k)) });
		expect(first.status).toBe(200);
		const [one, two] = first.data.drafts.map((d: { id: string }) => d.id);
		expect((await a.get()).items).toHaveLength(12);
		await act((await a.item("rewrite", "Draft n0")).id, "rewrite", { text: "Mine" });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "found" });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "preparing" });
		expect((await a.complete({ cv: a.cv(one, "x", "y"), drafts: [a.draft("x"), a.draft("y")] })).status).toBe(200);
		const { items, cv } = await a.get();
		expect(items.map((i: { data: { draft: string } }) => i.data.draft).sort()).toEqual(["Draft x", "Draft y"]);
		expect(JSON.stringify(cv)).not.toContain(two);
	});

	it("a cover letter is no longer than the form takes, the name included", async () => {
		const a = await application();
		const letter = (words: number, max?: number) => ({ letter: { text: `Dear team,\n\n${"maps ".repeat(words).trim()}\n\nKind regards,`, sources: [], ...(max !== undefined && { max }) } });
		// 10 + 4 + 5 * words - 1 + 4 + 13, and 2 + 13 for the name.
		expect((await a.complete({ cv: a.cv(), ...letter(12, 100) })).data.error).toContain("letter.text has 105 characters with the owner's name under it, and the form takes 100");
		const w = await a.claim();
		const send = (l: object) => call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, cv: a.cv(), ...l });
		expect((await send(letter(12, -1))).status).toBe(400);
		expect((await send(letter(11, 100))).status).toBe(200);
	});

	it("an agent doesn't read an answer that rests on something that is gone", async () => {
		const a = await application();
		await a.complete({ cv: a.cv(), answers: [{ question: "Why?", text: "Drawn from the entry", sources: [a.material.id] }], letter: { text: "A letter from the entry", sources: [a.material.id] } });
		const { key } = await agent(["manage"]);
		expect((await ok(key, "GET", `/jobs/${a.job.id}`)).cv.letter).toBe("A letter from the entry");
		expect((await ok(key, "GET", `/jobs/${a.job.id}`)).answers).toMatchObject([{ text: "Drawn from the entry" }]);
		await ok(t, "PUT", `/profile/entries/${a.entry.id}`, { onCv: false });
		expect((await ok(key, "GET", `/jobs/${a.job.id}`)).answers).toHaveLength(1);
		await ok(t, "DELETE", `/profile/entries/${a.entry.id}`);
		for (const [method, body] of [["GET", undefined], ["PUT", {}]] as const) {
			const seen = await ok(key, method, `/jobs/${a.job.id}`, body);
			expect(seen.answers).toEqual([]);
			expect(JSON.stringify(seen)).not.toContain("from the entry");
		}
		const own = await a.get();
		expect(own.answers).toMatchObject([{ text: "Drawn from the entry" }]);
		expect(own.cv.letter).toContain("A letter from the entry");
	});

	it("keeps the answers the owner wrote and replaces the agents'", async () => {
		const a = await application();
		const say = (question: string, text: string) => ({ question, text, sources: [a.material.id] });
		await a.complete({ cv: a.cv(), answers: [say("Why?", "Reason 1"), say("Hobby?", "Chess")] });
		await act((await a.item("rewrite", "Reason")).id, "rewrite", { text: "My reason" });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "found" });
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "preparing" });
		expect((await a.claim()).previousAnswers).toEqual([{ question: "Why?", text: "My reason", author: "owner" }, { question: "Hobby?", text: "Chess", author: "ai" }]);
		await a.complete({ cv: a.cv(), answers: [say("why?", "Reason 2"), say("Hobby?", "Go")] });
		const { answers, items } = await a.get();
		expect(answers.map((x: { text: string }) => x.text)).toEqual(["My reason", "Go"]);
		expect(items.map((i: { data: { draft: string } }) => i.data.draft)).toEqual(["Go"]);
		// And they are there for the next job.
		const b = await application();
		expect((await b.claim()).ownAnswers).toContainEqual({ question: "Why?", text: "My reason", sources: [a.material.id] });
	});
});
