import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { KINDS } from "../src/work/claims";
import { MESSAGE_MAX } from "../src/work/message";
import { act, application, call, capturePushes, given, lastActivity, material, ok, phone, signIn, undo, uuid, workFor } from "./helpers";

const t = signIn();

/** An application that was sent, with two people to write to. */
async function sent() {
	const a = await application(2);
	expect((await a.complete({ cv: a.cv() })).status).toBe(200);
	expect((await call(t, "POST", `/jobs/${a.job.id}/submitted`, {})).status).toBe(200);
	const messages = async () => (await a.get()).items.filter((i: { type: string }) => i.type === "message");
	const statusOf = async () => (await workFor("message", a.job.id)).status;
	const claim = async () => given(a.key, (await workFor("message", a.job.id)).id);
	const complete = (w: { id: string; claim: string }, list: object[]) => call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, messages: list });
	return { ...a, messages, statusOf, claim, complete };
}
const drafted = (id: string, over: object = {}) => ({ id, text: `Hi ${id.slice(0, 4)}, I applied. How do you test?`, sources: [], reach: "", ...over });

describe("messages", () => {
	beforeEach(async () => {
		await env.DB.prepare("UPDATE jobs_work SET status = 'cancelled' WHERE status IN ('waiting', 'claimed')").run();
	});

	it("are drafted for everybody at once, first of all work, then said by the owner and sent", async () => {
		const a = await sent();
		const [one, two] = await a.messages();
		expect(one.data).toMatchObject({ draft: "", words: "", reach: "", drafting: true });

		const w = await a.claim();
		expect(Object.keys(w)).toEqual(expect.arrayContaining(["profile", "ownMessages", "job", "people", "research", "cv"]));
		expect(w.people).toMatchObject([{ id: one.id, name: "A. Example", facts: "f", matching: "m" }, { id: two.id }]);
		expect(w.cv.letter).toContain("I built it.");
		const done = await capturePushes(async (pushes) => {
			await phone();
			const r = await a.complete(w, [drafted(one.id, { sources: [a.material.id], reach: "https://www.linkedin.com/in/a-example" }), drafted(two.id, { reach: "mailto:b@example.com" })]);
			expect(JSON.stringify(pushes)).toContain("2 messages to say in your words");
			return r;
		});
		expect(done).toMatchObject({ status: 200, data: { job: { id: a.job.id }, messages: [{ id: one.id }, { id: two.id }] } });
		const [first, second] = await a.messages();
		expect(first.data).toMatchObject({ draft: expect.stringContaining("How do you test?"), sources: [{ id: a.material.id }], reach: "https://www.linkedin.com/in/a-example", words: "", drafting: false });
		expect(second.data.reach).toBe("b@example.com");

		// Saying it leaves it on Today, because it is still to be sent. It may be said anew, and taken back.
		await ok(t, "POST", `/today/${one.id}/write`, { text: "Hi A, how do you test?" });
		await ok(t, "POST", `/today/${one.id}/write`, { text: "Hi A, how do you test it?" });
		await ok(t, "POST", `/today/${one.id}/write`, { text: "Hi A, how do you test it?" });
		expect((await a.messages())[0]).toMatchObject({ why: expect.stringContaining("Send it"), data: { words: "Hi A, how do you test it?" } });
		const last = await lastActivity();
		expect(last).toMatchObject({ summary: "Wrote the message to A. Example", canUndo: true, jobId: a.job.id });
		expect((await undo(last.id)).status).toBe(200);
		expect((await a.messages())[0].data.words).toBe("Hi A, how do you test?");
		await act(one.id, "done");
		expect((await call(t, "POST", `/today/${one.id}/write`, { text: "Too late" })).status).toBe(409);
		expect(await a.messages()).toHaveLength(1);

		// The next draft sounds like them.
		const b = await sent();
		expect((await b.claim()).ownMessages[0]).toBe("Hi A, how do you test?");
	});

	it("are refused when one is missing, too long, twice there, or rests on nothing", async () => {
		const a = await sent();
		const [one, two] = await a.messages();
		const w = await a.claim();
		const says = async (...list: object[]) => {
			const r = await a.complete(w, list);
			expect(r.status).toBe(400);
			return r.data.error as string;
		};
		expect(await says(drafted(one.id))).toContain("none for");
		expect(await says(drafted(one.id), drafted(one.id))).toContain("two messages");
		expect(await says(drafted(one.id, { text: "x".repeat(MESSAGE_MAX + 1) }), drafted(two.id))).toContain(`${MESSAGE_MAX + 1} characters`);
		expect(await says(drafted(one.id, { sources: [uuid()] }), drafted(two.id))).toContain("no material");
		expect(await says(drafted(one.id, { reach: "on LinkedIn" }), drafted(two.id))).toContain("web address");
		expect(await says(drafted(one.id, { reach: "javascript:alert(1)" }), drafted(two.id))).toContain("web address");
		expect(KINDS.message.example.messages).toMatchObject([{ text: expect.stringMatching(new RegExp(`^.{1,${MESSAGE_MAX}}$`)) }]);
		expect((await a.complete(w, [drafted(one.id), drafted(two.id)])).status).toBe(200);
	});

	it("aren't drafted for those the owner sees to", async () => {
		const a = await sent();
		const [one, two] = await a.messages();
		const w = await a.claim();
		// They needn't wait for a draft. What an agent hands in later doesn't touch it.
		await ok(t, "POST", `/today/${one.id}/write`, { text: "My own words" });
		const mine = await lastActivity();
		expect(await a.statusOf()).toBe("claimed");
		expect((await a.complete(w, [drafted(one.id), drafted(two.id)])).data).toMatchObject({ messages: [{ id: two.id }] });
		expect((await a.messages())[0].data).toMatchObject({ words: "My own words", draft: "" });
		// Taken back there is nothing for that one again.
		expect((await undo(mine.id)).status).toBe(200);
		expect(await a.statusOf()).toBe("waiting");
		expect((await a.claim()).people).toMatchObject([{ id: one.id }]);
		await act(one.id, "dismiss");
		expect(await a.statusOf()).toBe("cancelled");
	});

	it("are nobody's work once the job moved on, and are again when that was a mistake", async () => {
		const a = await sent();
		await ok(t, "POST", "/jobs/status", { ids: [a.job.id], status: "rejected" });
		expect(await a.statusOf()).toBe("cancelled");
		expect(await a.messages()).toEqual([]);
		expect((await undo((await lastActivity()).id)).status).toBe(200);
		expect(await a.messages()).toHaveLength(2);
		expect(await a.statusOf()).toBe("waiting");
	});

	it("rest on no material that went while they were written", async () => {
		const a = await sent();
		const m = await material(null);
		const [one, two] = await a.messages();
		const w = await a.claim();
		await ok(t, "DELETE", `/profile/material/${m.id}`);
		expect((await a.complete(w, [drafted(one.id, { sources: [m.id] }), drafted(two.id)])).status).toBe(400);
	});
});
