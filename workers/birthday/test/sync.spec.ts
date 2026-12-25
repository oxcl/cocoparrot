import { describe, expect, it } from "vitest";
import { ALICE, BOB, OWNER, birthday, calendar, signIn, unique, v1 } from "./helpers";

type Person = { id: string; name: string; notes: string; presents: string[]; starred: boolean; contactKey: string | null; updatedAt: number; events: { kind: string; year: number | null }[] };
const id = () => crypto.randomUUID();
const put = (person: object, extra: object = {}) => ({ id: id(), updatedAt: Date.now(), known: false, deleted: false, person, ...extra });

/** A phone of `user`: sends changes, answers with who has a name starting with `prefix`. */
const phone = (prefix: string, user = OWNER) => {
	const t = signIn(user);
	return async (...changes: object[]) => {
		const r = await v1<{ people: Person[]; error?: string }>(t, "/sync", { method: "POST", body: { changes } });
		expect(r.status, r.data.error).toBe(200);
		return r.data.people.filter((p) => p.name.startsWith(prefix));
	};
};

describe("sync", () => {
	it("takes what a phone added, changed and deleted, with the phone's ids, and tells Calendar", async () => {
		const name = unique();
		const [a, b] = [phone(name), phone(name)];
		const ali = put(birthday(`${name} Ali`, 3, 4));
		await calendar.takeTold();
		expect((await a(ali)).map((p) => p.id)).toEqual([ali.id]);
		await expect.poll(() => calendar.takeTold()).toEqual([OWNER]);
		expect(await b()).toHaveLength(1);
		const changed = await b({ ...ali, known: true, updatedAt: Date.now(), person: birthday(`${name} Ali B`, 3, 5, { starred: true, notes: "x" }) });
		expect(changed[0]).toMatchObject({ id: ali.id, name: `${name} Ali B`, starred: true, notes: "x" });
		expect(await a({ id: ali.id, updatedAt: Date.now(), known: true, deleted: true })).toEqual([]);
		// Changed on the other phone after that: they stay deleted.
		expect(await b({ ...ali, known: true, updatedAt: Date.now() })).toEqual([]);
	});

	it("keeps the newer of two changes, and doesn't believe a clock from the future", async () => {
		const name = unique();
		const a = phone(name);
		const c = put(birthday(`${name} new`, 1, 1), { updatedAt: Date.now() + 9e9 });
		const [p] = await a(c);
		expect(p.updatedAt).toBeLessThanOrEqual(Date.now());
		expect((await a({ ...c, known: true, updatedAt: p.updatedAt - 1000, person: birthday(`${name} old`, 1, 1) }))[0].name).toBe(`${name} new`);
		expect(await a({ ...c, known: true, updatedAt: p.updatedAt - 1000, deleted: true })).toHaveLength(1);
	});

	it("makes one of the same person added on two phones, and loses nothing", async () => {
		const name = unique();
		const [a, b] = [phone(name), phone(name)];
		const mia = put({ name: `${name} Mia`, notes: "Maps", presents: ["a globe"], events: [{ kind: "birthday", month: 7, day: 14 }] });
		await a(mia);
		const [one, ...others] = await b(
			put({ name: `${name} MIA`, starred: true, notes: "Tea", presents: ["a cup", "a globe"], contactKey: `${name}-k`, events: [{ kind: "birthday", month: 7, day: 14, year: 1990 }, { kind: "anniversary", month: 1, day: 2 }] }),
		);
		expect(others).toEqual([]);
		expect(one).toMatchObject({ id: mia.id, name: `${name} Mia`, starred: true, notes: "Maps\nTea", presents: ["a globe", "a cup"], contactKey: `${name}-k` });
		expect(one.events.map((e) => [e.kind, e.year])).toEqual([["anniversary", null], ["birthday", 1990]]);
		// The same name with another date is somebody else.
		expect(await b(put(birthday(`${name} Mia`, 2, 2)))).toHaveLength(2);
		// The same contact is the same person, whatever they are called.
		expect(await b(put(birthday(`${name} Mimi`, 5, 5, { contactKey: `${name}-k` })))).toHaveLength(2);
	});

	it("lets nobody reach another user's people by their id", async () => {
		const name = unique();
		const c = put(birthday(`${name} Mine`, 1, 1));
		await phone(name)(c);
		const r = await v1(signIn(ALICE), "/sync", { method: "POST", body: { changes: [{ ...c, person: birthday(`${name} Theirs`, 1, 1) }] } });
		expect(r.status).toBeGreaterThanOrEqual(400);
		expect(await phone(name, ALICE)({ ...c, known: true, deleted: true })).toEqual([]);
		expect((await phone(name)())[0].name).toBe(`${name} Mine`);
	});

	it("brings the settings along, and refuses what isn't a change", async () => {
		const t = signIn(BOB);
		const post = (body: object) => v1(t, "/sync", { method: "POST", body });
		expect((await post({ changes: [], settings: { notifyHours: [7], timeZone: "Asia/Yerevan" } })).data.settings).toEqual({ notifyHours: [7], daysBefore: 3, timeZone: "Asia/Yerevan" });
		expect((await post({ changes: [] })).data.settings.notifyHours).toEqual([7]);
		const good = put(birthday("x", 1, 1));
		for (const changes of [undefined, [{ ...good, id: "1" }], [good, good], [{ ...good, updatedAt: "now" }], [{ ...good, known: undefined }], [{ ...good, deleted: undefined }], [{ ...good, person: { name: "" } }], Array(101).fill(good)])
			expect((await post({ changes })).status).toBe(400);
	});
});
