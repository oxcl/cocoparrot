import { env, SELF } from "cloudflare:test";
import { fakeApiKey } from "@coco/auth-sdk/testing";
import { describe, expect, it, vi } from "vitest";
import { ALICE, BASE, BOB, MALLORY, OWNER, birthday, calendar, signIn, unique, v1 } from "./helpers";

/** A fresh user id per test would need Coco Auth; instead every test uses its own names and only looks at them. */
const mine = (list: { people: { name: string }[] }, prefix: string) => list.people.filter((p) => p.name.startsWith(prefix));

describe("access", () => {
	it("needs a signed-in user who may use the app", async () => {
		expect((await SELF.fetch(`${BASE}/api/v1/people`)).status).toBe(401);
		expect((await v1(signIn(MALLORY), "/people")).status).toBe(403);
		expect((await v1(signIn(OWNER), "/people")).status).toBe(200);
		expect((await v1(signIn(ALICE), "/people")).status).toBe(200);
	});

	it("keeps everyone's people to themselves", async () => {
		const o = signIn(OWNER);
		const a = signIn(ALICE);
		const p = (await v1(o, "/people", { method: "POST", body: birthday(`Iso ${unique()}`, 3, 4) })).data;
		expect((await v1(a, `/people/${p.id}`)).status).toBe(404);
		expect((await v1(a, `/people/${p.id}`, { method: "DELETE" })).status).toBe(404);
		expect((await v1(a, `/people/${p.id}`, { method: "PUT", body: birthday("Hijack", 1, 1) })).status).toBe(404);
		expect((await v1(a, "/people")).data.people.some((x: { id: string }) => x.id === p.id)).toBe(false);
		expect((await v1(o, `/people/${p.id}`)).data.name).toBe(p.name);
	});
});

describe("people", () => {
	it("creates, reads, replaces and deletes a person with several dates", async () => {
		const t = signIn();
		const name = `Ali ${unique()}`;
		const c = await v1(t, "/people", {
			method: "POST",
			body: {
				name,
				starred: true,
				notes: "likes cake",
				presents: [" a  scarf ", "a book"],
				events: [
					{ kind: "birthday", month: 2, day: 29, year: 1992 },
					{ kind: "anniversary", month: 6, day: 1, year: 2020 },
					{ kind: "other", label: "Passport", month: 9, day: 9 },
				],
			},
		});
		expect(c.status).toBe(201);
		expect(c.data).toMatchObject({ name, starred: true, notes: "likes cake", presents: ["a scarf", "a book"], contactKey: null });
		expect(c.data.events).toHaveLength(3);
		const bday = c.data.events.find((e: { kind: string }) => e.kind === "birthday");
		expect(bday.next).toMatch(/^\d{4}-02-(28|29)$/);
		expect(bday.daysAway).toBeGreaterThanOrEqual(0);
		expect(bday.turning).toBeGreaterThan(30);

		for (const presents of ["a scarf", [""], ["x".repeat(201)], Array(21).fill("x")])
			expect((await v1(t, `/people/${c.data.id}`, { method: "PUT", body: { name, presents, events: [{ kind: "birthday", month: 5, day: 5 }] } })).status).toBe(400);

		const put = await v1(t, `/people/${c.data.id}`, { method: "PUT", body: { name: `${name} B`, events: [{ kind: "birthday", month: 5, day: 5 }] } });
		expect(put.status).toBe(200);
		expect(put.data).toMatchObject({ name: `${name} B`, starred: false });
		expect(put.data.events).toHaveLength(1);
		expect(put.data.events[0].turning).toBeNull();

		expect((await v1(t, `/people/${c.data.id}`, { method: "DELETE" })).status).toBe(200);
		expect((await v1(t, `/people/${c.data.id}`)).status).toBe(404);
		const left = await env.DB.prepare("SELECT COUNT(*) AS n FROM events WHERE person_id = ?").bind(c.data.id).first<{ n: number }>();
		expect(left!.n).toBe(0);
	});

	it("lists people by name with today's date in the user's time zone", async () => {
		const t = signIn();
		const prefix = `List${unique()}`;
		for (const n of ["b", "A", "c"]) await v1(t, "/people", { method: "POST", body: birthday(`${prefix} ${n}`, 1, 1) });
		const r = await v1(t, "/people");
		expect(r.data.today).toMatch(/^\d{4}-\d{2}-\d{2}$/);
		expect(mine(r.data, prefix).map((p) => p.name)).toEqual([`${prefix} A`, `${prefix} b`, `${prefix} c`]);
	});

	it("rejects what makes no sense", async () => {
		const t = signIn();
		const bad = (body: unknown) => v1(t, "/people", { method: "POST", body }).then((r) => r.status);
		expect(await bad({ events: [{ kind: "birthday", month: 1, day: 1 }] })).toBe(400); // no name
		expect(await bad({ name: "x" })).toBe(400); // no dates
		expect(await bad({ name: "x", events: [] })).toBe(400);
		expect(await bad(birthday("x", 2, 30))).toBe(400);
		expect(await bad(birthday("x", 13, 1))).toBe(400);
		expect(await bad({ name: "x", events: [{ kind: "party", month: 1, day: 1 }] })).toBe(400);
		expect(await bad({ name: "x", events: [{ kind: "other", month: 1, day: 1 }] })).toBe(400); // other needs a label
		expect(await bad({ name: "x", events: [{ kind: "birthday", month: 1, day: 1, year: 0 }] })).toBe(400);
		expect(await bad({ name: "x", events: [{ kind: "birthday", month: 1, day: 1 }, { kind: "birthday", month: 1, day: 1 }] })).toBe(400);
		expect(await bad(birthday("x", 1, 1, { starred: "yes" }))).toBe(400);
		expect(await bad(birthday("x".repeat(101), 1, 1))).toBe(400);
		expect(await bad([1])).toBe(400);
	});

	it("links a person to one phone contact, and only one", async () => {
		const t = signIn();
		const key = `0r1-${unique()}`;
		expect((await v1(t, "/people", { method: "POST", body: birthday("Linked", 4, 4, { contactKey: key }) })).status).toBe(201);
		const again = await v1(t, "/people", { method: "POST", body: birthday("Linked again", 4, 4, { contactKey: key }) });
		expect(again.status).toBe(409);
		// Another user may link the same contact key: it is theirs.
		expect((await v1(signIn(ALICE), "/people", { method: "POST", body: birthday("Linked", 4, 4, { contactKey: key }) })).status).toBe(201);
	});

	it("imports contacts, skipping the ones already added", async () => {
		const t = signIn();
		const k = unique();
		const batch = [1, 2, 3].map((i) => birthday(`Imp ${k} ${i}`, i, i, { contactKey: `${k}-${i}` }));
		expect((await v1(t, "/people/import", { method: "POST", body: { people: batch } })).data).toEqual({ created: 3, skipped: 0 });
		const more = [...batch, birthday(`Imp ${k} 4`, 4, 4, { contactKey: `${k}-4` }), birthday(`Imp ${k} 4`, 4, 4, { contactKey: `${k}-4` })];
		expect((await v1(t, "/people/import", { method: "POST", body: { people: more } })).data).toEqual({ created: 1, skipped: 4 });
		expect(mine((await v1(t, "/people")).data, `Imp ${k}`)).toHaveLength(4);
		expect((await v1(t, "/people/import", { method: "POST", body: { people: Array(101).fill(birthday("x", 1, 1)) } })).status).toBe(400);
		expect((await v1(t, "/people/import", { method: "POST", body: { people: [{ name: "" }] } })).status).toBe(400);
	});
});

describe("Shamsi dates", () => {
	it("stores an event in its own calendar and reports when it next falls, in both", async () => {
		const t = signIn();
		const c = await v1(t, "/people", {
			method: "POST",
			body: { name: `Sara ${unique()}`, events: [{ kind: "birthday", calendar: "jalali", month: 12, day: 30, year: 1370 }, { kind: "anniversary", month: 3, day: 3 }] },
		});
		expect(c.status).toBe(201);
		const j = c.data.events.find((e: { calendar: string }) => e.calendar === "jalali");
		expect(j.next).toMatch(/^\d{4}-03-(19|20|21)$/); // Esfand ends just before Nowruz
		expect(j.nextDate).toMatch(/^\d{4}-12-(29|30)$/);
		expect(j.turning).toBe(Number(j.nextDate.slice(0, 4)) - 1370);
		expect(c.data.events.find((e: { calendar: string }) => e.calendar === "gregorian").nextDate).toBe(c.data.events.find((e: { calendar: string }) => e.calendar === "gregorian").next);
	});

	it("checks the day against the calendar", async () => {
		const t = signIn();
		const mk = (e: object) => v1(t, "/people", { method: "POST", body: { name: "X", events: [e] } });
		expect((await mk({ kind: "birthday", calendar: "jalali", month: 7, day: 31 })).status).toBe(400); // Mehr has 30
		expect((await mk({ kind: "birthday", calendar: "jalali", month: 6, day: 31 })).status).toBe(201); // Shahrivar has 31
		expect((await mk({ kind: "birthday", calendar: "gregorian", month: 6, day: 31 })).status).toBe(400);
		expect((await mk({ kind: "birthday", calendar: "persian", month: 6, day: 1 })).status).toBe(400);
		expect((await mk({ kind: "birthday", calendar: "jalali", month: 6, day: 1, year: 3500 })).status).toBe(400); // beyond the Jalali years
	});

	it("lets the same day be listed in both calendars", async () => {
		const t = signIn();
		const r = await v1(t, "/people", {
			method: "POST",
			body: { name: "Both", events: [{ kind: "birthday", calendar: "gregorian", month: 1, day: 1 }, { kind: "birthday", calendar: "jalali", month: 1, day: 1 }] },
		});
		expect(r.status).toBe(201);
	});
});

describe("settings", () => {
	it("has defaults and validates changes", async () => {
		const t = signIn(ALICE);
		expect((await v1(t, "/settings")).data).toEqual({ timeZone: "UTC", notifyHours: [9], daysBefore: 3 });
		expect((await v1(t, "/settings", { method: "PUT", body: { notifyHours: [18, 7, 18], daysBefore: 2, timeZone: "Europe/Berlin" } })).data).toEqual({
			timeZone: "Europe/Berlin",
			notifyHours: [7, 18],
			daysBefore: 2,
		});
		for (const notifyHours of [[24], [-1], [], [1.5], 9, "9", [0, 1, 2, 3, 4, 5, 6, 7, 8]]) {
			expect((await v1(t, "/settings", { method: "PUT", body: { notifyHours } })).status).toBe(400);
		}
		expect((await v1(t, "/settings", { method: "PUT", body: { timeZone: "Mars/Base" } })).status).toBe(400);
		expect((await v1(t, "/settings", { method: "PUT", body: { daysBefore: 99 } })).status).toBe(400);
		expect((await v1(t, "/settings")).data.notifyHours).toEqual([7, 18]);
	});
});

describe("when to be reminded", () => {
	it("is no more than an event of Coco Calendar can have", async () => {
		const t = signIn(BOB);
		const put = (body: object) => v1(t, "/settings", { method: "PUT", body });
		expect((await put({ notifyHours: [18, 9, 9], daysBefore: 28, timeZone: "Asia/Tehran" })).data).toEqual({ timeZone: "Asia/Tehran", notifyHours: [9, 18], daysBefore: 28 });
		for (const bad of [{ daysBefore: 29 }, { notifyHours: [1, 2, 3, 4, 5, 6] }]) expect((await put(bad)).status).toBe(400);
	});

	it("tells Coco Calendar of every change", async () => {
		const t = signIn(ALICE);
		const told = async (change: () => Promise<{ status: number; data: any }>) => {
			await calendar.takeTold();
			const { data } = await change();
			await vi.waitFor(async () => expect(await calendar.takeTold()).toContain(ALICE));
			return data;
		};
		const { id } = await told(() => v1(t, "/people", { method: "POST", body: birthday("Told", 5, 5) }));
		await told(() => v1(t, `/people/${id}`, { method: "PUT", body: birthday("Told", 5, 5, { starred: true, presents: ["tea"] }) }));
		await told(() => v1(t, "/people/import", { method: "POST", body: { people: [birthday("Told too", 6, 6)] } }));
		await told(() => v1(t, "/settings", { method: "PUT", body: { notifyHours: [8] } }));
		await told(() => v1(t, `/people/${id}`, { method: "DELETE" }));
	});
});
