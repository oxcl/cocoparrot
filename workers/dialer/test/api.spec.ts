import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { MAX_UPLOAD, PAGE } from "../src/contacts";
import { ALICE, BASE, BOB, MALLORY, mobile, signIn, unique, v1 } from "./helpers";

const contact = (name: string, extra: Record<string, unknown> = {}): Record<string, unknown> & { id: string; name: string } => ({ id: crypto.randomUUID(), base: 0, name, phones: [mobile("+37477123456")], ...extra });
const upload = (t: string, changes: unknown[]) => v1(t, "/changes", { method: "POST", body: { changes } });
const revNow = async (t: string) => {
	let [rev, more] = [0, true];
	while (more) ({ rev, more } = (await v1(t, `/changes?since=${rev}`)).data);
	return rev;
};

describe("who may use it", () => {
	it("needs a sign-in with the app", async () => {
		expect((await SELF.fetch(`${BASE}/api/v1/contacts`)).status).toBe(401);
		expect((await SELF.fetch(`${BASE}/api/v1/changes`)).status).toBe(401);
		expect((await v1(signIn(MALLORY), "/contacts")).status).toBe(403);
	});

	it("keeps each user's contacts to themselves", async () => {
		const [alice, bob] = [signIn(ALICE), signIn(BOB)];
		const mine = contact(`Private ${unique()}`);
		const { rev } = (await upload(alice, [mine])).data.saved[0];
		expect((await v1(bob, `/contacts/${mine.id}`)).status).toBe(404);
		expect((await v1(bob, `/contacts/${mine.id}`, { method: "DELETE" })).status).toBe(404);
		expect((await v1(bob, "/changes")).data.changes.map((c: { id: string }) => c.id)).not.toContain(mine.id);
		// The same id is another contact of someone else's: it neither shows nor changes the first.
		await upload(bob, [{ ...mine, name: "Bob's" }]);
		expect((await v1(alice, `/contacts/${mine.id}`)).data).toMatchObject({ name: mine.name, rev });
	});
});

describe("one contact", () => {
	it("is added, replaced and deleted", async () => {
		const t = signIn(ALICE);
		const { status, data } = await v1(t, "/contacts", { method: "POST", body: { name: " Anna ", company: "Bakery", notes: "Bread", starred: true, phones: [{ value: "077 1", label: "Shop" }], emails: [{ value: "a@b.am" }] } });
		expect([status, data]).toEqual([201, expect.objectContaining({ name: "Anna", company: "Bakery", notes: "Bread", starred: true, phones: [{ value: "077 1", label: "Shop" }], emails: [{ value: "a@b.am", label: "" }] })]);
		const put = await v1(t, `/contacts/${data.id}`, { method: "PUT", body: { name: "Anna B", phones: [mobile("077 2")] } });
		expect(put.data).toMatchObject({ name: "Anna B", company: "", starred: false, phones: [mobile("077 2")], emails: [] });
		expect(put.data.rev).toBeGreaterThan(data.rev);
		expect((await v1(t, `/contacts/${data.id}`, { method: "DELETE" })).status).toBe(200);
		expect((await v1(t, `/contacts/${data.id}`)).status).toBe(404);
		expect((await v1(t, `/contacts/${data.id}`, { method: "PUT", body: { name: "Back" } })).status).toBe(404);
	});

	it.each([
		["nothing to call them by", { notes: "Who?" }],
		["a number that is none", { name: "A", phones: [{ value: " " }] }],
		["a name too long", { name: "a".repeat(201) }],
		["phones that are no list", { name: "A", phones: "077" }],
		["a star that is no yes or no", { name: "A", starred: 1 }],
	])("refuses %s", async (_, body) => {
		expect((await v1(signIn(ALICE), "/contacts", { method: "POST", body })).status).toBe(400);
	});
});

describe("syncing", () => {
	it("tells what changed since, deletions too", async () => {
		const t = signIn(ALICE);
		const since = await revNow(t);
		const [a, b] = [contact("A"), contact("B")];
		const { saved, stale } = (await upload(t, [a, b])).data;
		expect(stale).toEqual([]);
		expect(new Set(saved.map((s: { rev: number }) => s.rev))).toEqual(new Set([since + 1, since + 2]));
		const revOf = (id: string) => saved.find((s: { id: string }) => s.id === id).rev;

		await upload(t, [{ id: a.id, base: revOf(a.id), deleted: true }]);
		const { changes, rev, more } = (await v1(t, `/changes?since=${since}`)).data;
		expect(changes).toEqual([expect.objectContaining({ id: b.id, name: "B" }), { id: a.id, rev: since + 3, deleted: true }]);
		expect([rev, more]).toEqual([since + 3, false]);
		expect((await v1(t, `/changes?since=${rev}`)).data).toEqual({ changes: [], rev, more: false });
	});

	it("writes nothing over a change it doesn't know of, and the rest anyway", async () => {
		const t = signIn(ALICE);
		const [a, b] = [contact("Anna"), contact("Berta")];
		const first = (await upload(t, [a])).data.saved[0].rev;
		const web = (await v1(t, `/contacts/${a.id}`, { method: "PUT", body: { name: "Anna from the web" } })).data;
		const r = (await upload(t, [{ ...a, base: first, name: "Anna from the phone" }, b])).data;
		expect(r).toEqual({ saved: [{ id: b.id, rev: expect.any(Number) }], stale: [a.id] });
		expect((await v1(t, `/contacts/${a.id}`)).data.name).toBe("Anna from the web");
		// Read again, it can be written.
		expect((await upload(t, [{ ...a, base: web.rev, name: "Both" }])).data.stale).toEqual([]);
		// The same upload again, its answer lost on the way, isn't a second contact.
		expect((await upload(t, [b])).data.stale).toEqual([b.id]);
	});

	it("brings a deleted contact back when the phone changed it", async () => {
		const t = signIn(ALICE);
		const a = contact("Gone");
		await upload(t, [a]);
		await v1(t, `/contacts/${a.id}`, { method: "DELETE" });
		const base = await revNow(t);
		expect((await upload(t, [{ ...a, base }])).data.stale).toEqual([]);
		expect((await v1(t, `/contacts/${a.id}`)).data.name).toBe("Gone");
	});

	it("gives long lists in pages without a gap or a repeat", async () => {
		const t = signIn(BOB);
		const since = await revNow(t);
		const all = Array.from({ length: PAGE + 20 }, (_, i) => contact(`Page ${i}`));
		for (let i = 0; i < all.length; i += MAX_UPLOAD) await upload(t, all.slice(i, i + MAX_UPLOAD));
		const one = (await v1(t, `/changes?since=${since}`)).data;
		expect([one.changes.length, one.more]).toEqual([PAGE, true]);
		const two = (await v1(t, `/changes?since=${one.rev}`)).data;
		expect([two.changes.length, two.more]).toEqual([20, false]);
		expect(new Set([...one.changes, ...two.changes].map((c) => c.id)).size).toBe(all.length);
	});

	it("keeps what is written, whatever is in it", async () => {
		const t = signIn(ALICE);
		const a = contact(`O'Neil "x" 'y' \\ علی 🐊`, { notes: "a\nb", emails: [{ value: "x@y.z", label: "کار" }] });
		await upload(t, [a]);
		expect((await v1(t, `/contacts/${a.id}`)).data).toMatchObject({ name: a.name, notes: a.notes, emails: a.emails });
	});

	it("refuses what isn't an upload", async () => {
		const t = signIn(ALICE);
		const a = contact("A");
		for (const changes of [null, [{ ...a, id: "1" }], [a, a], [{ ...a, base: -1 }], [{ id: a.id, name: "A" }], Array.from({ length: MAX_UPLOAD + 1 }, () => contact("x"))])
			expect((await v1(t, "/changes", { method: "POST", body: { changes } })).status).toBe(400);
		expect((await v1(t, "/changes?since=x")).status).toBe(400);
	});
});
