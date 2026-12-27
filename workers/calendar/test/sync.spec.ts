import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { alert, BASE, byId, calendar, capturePushes, event, MALLORY, phone, pushToken, registerUnified, signIn, sync, userPool, v1 } from "./helpers";

const newUser = userPool(100);
const byKey = (rows: { key: string }[], key: string) => rows.find((r) => r.key === key);

describe("access", () => {
	it("needs a session of a user with the app", async () => {
		expect((await SELF.fetch(`${BASE}/api/v1/calendars`)).status).toBe(401);
		expect((await v1(signIn(MALLORY), "/sync", { body: {} })).status).toBe(403);
	});

	it("starts with settings and one default calendar", async () => {
		const token = signIn(newUser());
		const first = await sync(token);
		expect(first).toMatchObject({ more: false, rejected: [], events: [], alerts: [], settings: { timeZone: "UTC", weekStart: "monday" } });
		expect(first.calendars).toEqual([expect.objectContaining({ name: "Calendar", kind: "own", isDefault: true, visible: true, alerts: [alert(10)], allDayAlerts: [alert(-540)] })]);
		expect((await sync(token, { cursor: first.cursor })).calendars).toEqual([]);
		expect((await v1(token, "/settings", { method: "PUT", body: { timeZone: "Asia/Tehran", weekStart: "saturday" } })).data).toEqual({ timeZone: "Asia/Tehran", weekStart: "saturday" });
		expect((await v1(token, "/settings", { method: "PUT", body: { timeZone: "Mars/Base" } })).status).toBe(400);
	});
});

describe("sync", () => {
	it("carries events, calendars and deletions between two phones", async () => {
		const user = newUser();
		const [a, b] = [await phone(user), await phone(user)];
		const work = calendar({ alerts: [alert(15, "alarm")] });
		const dinner = event(work.id, { notes: "bring wine", alerts: [alert(30, "nag")], attendees: [{ name: "Sara", email: "sara@example.com", status: "accepted", self: false }] });
		const sent = await sync(a.token, { cursor: a.cursor, calendars: [work], events: [dinner] });
		expect(sent.rejected).toEqual([]);

		const got = await sync(b.token, { cursor: b.cursor });
		expect(byId(got.calendars, work.id)).toEqual(work);
		expect(byId(got.events, dinner.id)).toMatchObject({ ...dinner, status: "confirmed", busy: true, rrule: null, response: null });
		// One revision for the whole call.
		expect(got.cursor).toBe(b.cursor + 1);

		const deleted = { id: dinner.id, deleted: true, updatedAt: dinner.updatedAt + 5 };
		await sync(b.token, { cursor: got.cursor, events: [deleted] });
		const after = await sync(a.token, { cursor: sent.cursor });
		expect(after.events).toEqual([deleted]);
	});

	it("lets the newest change win, a tie going to the newcomer, and tells an older phone what counts", async () => {
		const p = await phone(newUser());
		const e = event(p.calendarId);
		const { cursor } = await sync(p.token, { events: [e] });
		const old = await sync(p.token, { cursor, events: [{ ...e, title: "Old", updatedAt: e.updatedAt - 1 }] });
		expect(old).toMatchObject({ cursor, rejected: [], events: [{ id: e.id, title: "Dinner" }] });
		const tie = await sync(p.token, { cursor, events: [{ ...e, title: "Tie" }] });
		expect(byId(tie.events, e.id).title).toBe("Tie");
		// The same again changes nothing.
		expect((await sync(p.token, { cursor: tie.cursor, events: [{ ...e, title: "Tie" }] })).cursor).toBe(tie.cursor);
		// An old deletion doesn't delete.
		const late = await sync(p.token, { cursor: tie.cursor, events: [{ id: e.id, deleted: true, updatedAt: e.updatedAt - 1 }] });
		expect(byId(late.events, e.id).title).toBe("Tie");
	});

	it("carries what the month shows of an event, also to the rest of a series that is split", async () => {
		const user = newUser();
		const [a, b] = [await phone(user), await phone(user)];
		const shift = event(a.calendarId, { rrule: "FREQ=DAILY;INTERVAL=5" });
		const mark = { key: shift.id, icon: "night", label: "", updatedAt: Date.now() };
		const sent = await sync(a.token, { cursor: a.cursor, events: [shift], marks: [mark, { ...mark, key: "another-event", icon: "nonsense" }] });
		expect(sent.rejected).toEqual([{ kind: "mark", id: "another-event", error: expect.stringContaining("icon") }]);
		expect(byKey(sent.marks, "another-event")).toMatchObject({ icon: null, label: "" });
		const got = await sync(b.token, { cursor: b.cursor });
		expect(got.marks).toEqual([mark]);

		// The newest wins; an older one is answered with what counts.
		const none = { ...mark, icon: "none", updatedAt: mark.updatedAt + 5 };
		const { cursor } = await sync(b.token, { cursor: got.cursor, marks: [none] });
		expect((await sync(a.token, { cursor, marks: [mark] })).marks).toEqual([none]);

		const rest = await v1(a.token, `/events/${shift.id}?scope=following&occurrence=2026-12-29T18:00`, { method: "PUT", body: { title: "Later" } });
		expect(byKey((await sync(b.token, { cursor })).marks, rest.data.id)).toMatchObject({ icon: "none" });
	});

	it("saves the valid rows and lists the others with the server's version", async () => {
		const p = await phone(newUser());
		const good = event(p.calendarId);
		const noEnd = event(p.calendarId, { end: "2026-12-24T17:00" });
		const nowhere = event(crypto.randomUUID());
		const badRule = event(p.calendarId, { rrule: "FREQ=HOURLY" });
		const orphan = event(p.calendarId, { seriesId: crypto.randomUUID(), originalStart: "2026-12-24T18:00" });
		const foreign = calendar({ kind: "external" });
		const r = await sync(p.token, {
			cursor: p.cursor,
			calendars: [foreign, { id: p.calendarId, deleted: true, updatedAt: Date.now() + 1000 }],
			events: [good, noEnd, nowhere, badRule, orphan],
			alerts: [{ key: "nonsense", alerts: [], updatedAt: 1 }],
		});
		expect(r.rejected.map((x: any) => [x.kind, x.id]).sort()).toEqual(
			[["alerts", "nonsense"], ["calendar", foreign.id], ["calendar", p.calendarId], ["event", noEnd.id], ["event", nowhere.id], ["event", badRule.id], ["event", orphan.id]].sort(),
		);
		expect(byId(r.events, good.id).title).toBe("Dinner");
		expect(byId(r.events, noEnd.id)).toMatchObject({ deleted: true });
		expect(byId(r.calendars, foreign.id)).toMatchObject({ deleted: true });
		expect(byId(r.calendars, p.calendarId)).toMatchObject({ isDefault: true });
	});

	it("keeps exactly one default calendar and deletes a calendar with its events", async () => {
		const p = await phone(newUser());
		const [work, e] = [calendar({ isDefault: true }), event(p.calendarId)];
		const one = await sync(p.token, { calendars: [work], events: [e] });
		expect(one.calendars.filter((c: any) => c.isDefault).map((c: any) => c.id)).toEqual([work.id]);
		const two = await sync(p.token, { cursor: one.cursor, calendars: [{ id: p.calendarId, deleted: true, updatedAt: Date.now() + 1000 }] });
		expect(two.rejected).toEqual([]);
		expect(byId(two.calendars, p.calendarId)).toMatchObject({ deleted: true });
		expect(byId(two.events, e.id)).toMatchObject({ deleted: true });
	});

	it("deletes replacing rows with their series and keeps one per occurrence", async () => {
		const p = await phone(newUser());
		const series = event(p.calendarId, { rrule: "FREQ=DAILY" });
		const replacing = (at: number) => event(p.calendarId, { uid: series.uid, seriesId: series.id, originalStart: "2026-12-25T18:00", start: "2026-12-25T20:00", end: "2026-12-25T21:00", updatedAt: at });
		const [first, second] = [replacing(1000), replacing(2000)];
		const r = await sync(p.token, { events: [first, series, second] });
		expect(r.rejected).toEqual([]);
		expect(byId(r.events, first.id)).toMatchObject({ deleted: true });
		expect(byId(r.events, second.id).start).toBe("2026-12-25T20:00");
		const gone = await sync(p.token, { cursor: r.cursor, events: [{ id: series.id, deleted: true, updatedAt: Date.now() + 1 }] });
		expect(gone.events.filter((e: any) => e.deleted).map((e: any) => e.id).sort()).toEqual([series.id, second.id].sort());
	});

	it("hands out a long history in parts", async () => {
		const p = await phone(newUser());
		for (let i = 0; i < 5; i++) await sync(p.token, { cursor: 1e9, events: Array.from({ length: 500 }, (_, n) => event(p.calendarId, { title: `${i}/${n}` })) });
		const seen = new Set<string>();
		let [cursor, more, rounds] = [0, true, 0];
		while (more) {
			const r = await sync(p.token, { cursor });
			for (const e of r.events) seen.add(e.id);
			({ cursor, more } = r);
			rounds++;
		}
		expect([seen.size, rounds]).toEqual([2500, 2]);
	});

	it("refuses more than 500 rows and more than 10 alerts", async () => {
		const p = await phone(newUser());
		expect((await v1(p.token, "/sync", { body: { events: Array.from({ length: 501 }, () => ({})) } })).status).toBe(400);
		const many = event(p.calendarId, { alerts: Array.from({ length: 11 }, (_, i) => alert(i)) });
		const long = event(p.calendarId, { title: "x".repeat(501) });
		const far = event(p.calendarId, { alerts: [alert(40_321)] });
		expect((await sync(p.token, { events: [many, long, far] })).rejected).toHaveLength(3);
	});

	it("keeps users apart", async () => {
		const [a, b] = [await phone(newUser()), await phone(newUser())];
		const e = event(a.calendarId, { title: "Secret" });
		await sync(a.token, { events: [e] });
		expect((await v1(b.token, `/events/${e.id}`)).status).toBe(404);
		expect((await v1(b.token, `/events/${e.id}`, { method: "PUT", body: { title: "Mine" } })).status).toBe(404);
		expect((await v1(b.token, `/events/${e.id}`, { method: "DELETE" })).status).toBe(404);
		// Into someone else's calendar, or over someone else's id.
		const r = await sync(b.token, { events: [event(a.calendarId), { ...e, calendarId: b.calendarId, title: "Copy" }] });
		expect(r.rejected).toHaveLength(1);
		expect((await v1(a.token, `/events/${e.id}`)).data.title).toBe("Secret");
	});

	it("tells the user's other phones, not the one that changed something", async () => {
		const user = newUser();
		const [a, b] = [await phone(user), await phone(user)];
		for (const [p, name] of [[a, "a"], [b, "b"]] as const) {
			const r = await registerUnified(p.token, pushToken(`${user}-${name}`), { installationId: `installation-of-phone-${name}`, name, timeZone: "Asia/Tehran" });
			expect(r.status).toBe(200);
		}
		expect((await v1(a.token, "/settings")).data.timeZone).toBe("Asia/Tehran");
		await capturePushes(async (pushes) => {
			await sync(a.token, { cursor: a.cursor });
			expect(pushes).toEqual([]);
			await sync(a.token, { events: [event(a.calendarId)] });
			expect(pushes).toEqual([{ token: pushToken(`${user}-b`), data: { kind: "sync", app: "calendar" } }]);
			expect((await v1(a.token, "/test-push", { body: {} })).data).toEqual({ devices: 2, delivered: 2, waiting: 0 });
		});
		const { devices } = (await v1(a.token, "/devices")).data;
		expect(devices).toHaveLength(2);
		expect((await v1(a.token, `/devices/${devices[0].id}`, { method: "DELETE" })).status).toBe(200);
	});
});
