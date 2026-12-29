import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { agent, call, job, ok, signIn, unique, uuid } from "./helpers";

const t = signIn();
const get = (id: string) => ok(t, "GET", `/jobs/${id}`);
const day = 86_400_000;
const phoneJob = (over: Record<string, unknown> = {}) => ({
	id: uuid(),
	title: "Gardener",
	company: `Parks ${unique()}`,
	location: "",
	salary: "",
	language: "",
	visa: "",
	url: `https://example.com/${unique()}`,
	posting: "Plants and trees.",
	status: "submitted",
	statusReason: "",
	createdAt: 1_760_000_000_000,
	submittedAt: 1_760_000_000_000 + day,
	followUpAt: Date.now() + day,
	contacts: [{ id: uuid(), name: "Sam", role: "Head gardener", link: "sam@example.com", facts: "Likes roses" }],
	notes: [{ id: uuid(), text: "Ask about tools", createdAt: 1_760_000_500_000 }],
	history: [{ at: 1_760_000_000_000, summary: "Saved" }, { at: 1_760_000_000_000 + day, summary: "Applied" }],
	...over,
});
const notesOf = (j: any) => j.notes.map((n: any) => n.text);

describe("a job from the phone", () => {
	it("keeps everything it had, and nobody is asked to answer its notes", async () => {
		const sent = phoneJob();
		await ok(t, "POST", "/jobs/move", sent);
		const j = await get(sent.id);
		expect(j).toMatchObject({ title: sent.title, company: sent.company, url: sent.url, posting: sent.posting, status: "submitted", createdAt: sent.createdAt, submittedAt: sent.submittedAt, followUpAt: sent.followUpAt });
		expect(notesOf(j)).toEqual(["Ask about tools"]);
		expect(j.contacts).toEqual([{ ...sent.contacts[0], matching: "", own: true }]);
		expect(j.notes.every((n: any) => !n.waiting && n.addedBy === "owner")).toBe(true);
		expect(j.activity.map((a: any) => [a.summary, a.canUndo])).toEqual([[`Moved Gardener, ${sent.company} from the phone`, false], ["Applied", false], ["Saved", false]]);
		expect(j.activity[2].at).toBe(sent.createdAt);
	});

	it("is there once, however often it is sent", async () => {
		const sent = phoneJob();
		await Promise.all([1, 2, 3].map(() => ok(t, "POST", "/jobs/move", sent)));
		await ok(t, "POST", "/jobs/move", sent);
		const j = await get(sent.id);
		expect([j.notes.length, j.contacts.length, j.activity.length]).toEqual([1, 1, 3]);
	});

	it("needs no more than the phone asked for, and a saved one is judged", async () => {
		const sent = { id: uuid(), title: "", company: "", url: null, posting: "", status: "found", createdAt: 1 };
		await ok(t, "POST", "/jobs/move", { ...sent, title: "Baker" });
		expect(await get(sent.id)).toMatchObject({ title: "Baker", company: "", url: null, status: "found", needsDetails: true, submittedAt: null });
		expect(await env.DB.prepare("SELECT kind FROM jobs_work WHERE job_id = ?").bind(sent.id).first("kind")).toBe("judge");
	});

	it("that the server has already leaves that one as it is and says what the phone knew", async () => {
		const there = await job();
		const sent = phoneJob({ url: `${there.url}?utm_source=phone`, salary: "40 an hour" });
		await ok(t, "POST", "/jobs/move", sent);
		await ok(t, "POST", "/jobs/move", sent);
		const j = await get(there.id);
		expect(j).toMatchObject({ title: there.title, company: there.company, status: there.status });
		expect(j.notes).toHaveLength(2);
		expect(j.contacts).toMatchObject([{ name: "Sam", own: true }]);
		const said = notesOf(j).find((n: string) => n.startsWith("This job was on the phone too:"));
		for (const line of ["Title: Gardener", "Pay: 40 an hour", "Status: submitted", "Applied on: 2025-10-10"]) expect(said).toContain(line);
		expect((await call(t, "GET", `/jobs/${sent.id}`)).status).toBe(404);
	});

	it("comes only from the owner, and complete", async () => {
		const { key } = await agent();
		expect((await call(key, "POST", "/jobs/move", phoneJob())).status).toBe(403);
		for (const wrong of [{ status: "ready" }, { status: "skipped" }, { id: "x" }, { createdAt: null }, { url: "ftp://x" }, { more: 1 }]) expect((await call(t, "POST", "/jobs/move", phoneJob(wrong))).status, JSON.stringify(wrong)).toBe(400);
	});
});
