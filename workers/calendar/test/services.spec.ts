// The Birthdays and Pills calendars, and CalendarService, which Coco Mail, Coco Birthday and Coco Pills call.
import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import type { BirthdayDate, PillDose } from "@coco/calendar-sdk";
import { describe, expect, it } from "vitest";
import { importEvents, readIcs } from "../src/ics";
import { refreshProducts } from "../src/products";
import { refreshNow } from "../src/refresh";
import { CalendarService } from "../src/rpc";
import { alert, appEnv, byId, capturePushes, MALLORY, phone, pushToken, registerUnified, sync, userPool, v1 } from "./helpers";

const newUser = userPool(260);

const date = (id: string, over: Partial<BirthdayDate> = {}): BirthdayDate => ({ id, personId: `p-${id}`, name: "Sara", kind: "birthday", label: "", calendar: "gregorian", month: 3, day: 10, year: 1990, presents: [], reminders: [{ daysBefore: 0, hour: 9 }], ...over });

async function call<T>(work: (service: CalendarService) => Promise<T>): Promise<T> {
	const ctx = createExecutionContext();
	const result = await work(new CalendarService(ctx, appEnv));
	await waitOnExecutionContext(ctx);
	return result;
}

describe("birthdays", () => {
	it("are yearly all-day events, in Shamsi years where the date is, and follow Coco Birthday", async () => {
		const user = newUser();
		const p = await phone(user);
		expect((await sync(p.token)).calendars.map((c: any) => c.kind)).toEqual(["own"]);
		await env.BIRTHDAY.setDates(user, [date("d1"), date("d2", { name: "Ali", calendar: "jalali", month: 12, day: 30, year: null }), date("d3", { name: "A and B", kind: "anniversary", month: 2, day: 29, year: null }), date("d4", { name: "Reza", kind: "death", month: 7, day: 20, year: 2024 })]);
		await v1(p.token, "/refresh", { body: {} });
		const got = await sync(p.token);
		const calendar = got.calendars.find((c: any) => c.kind === "birthdays");
		expect(calendar).toMatchObject({ name: "Birthdays", visible: true, alerts: [] });
		const events = got.events.filter((e: any) => !e.deleted);
		expect(events.map((e: any) => [e.title, e.rrule]).sort()).toEqual([
			["A and B: anniversary", "RSCALE=GREGORIAN;FREQ=YEARLY;SKIP=BACKWARD;BYMONTH=2;BYMONTHDAY=29"],
			["Ali", "RSCALE=PERSIAN;FREQ=YEARLY;SKIP=BACKWARD;BYMONTH=12;BYMONTHDAY=30"],
			["Reza: passed away", "RSCALE=GREGORIAN;FREQ=YEARLY;SKIP=BACKWARD;BYMONTH=7;BYMONTHDAY=20"],
			["Sara", "RSCALE=GREGORIAN;FREQ=YEARLY;SKIP=BACKWARD;BYMONTH=3;BYMONTHDAY=10"],
		]);
		const sara = events.find((e: any) => e.title === "Sara");
		expect(sara).toMatchObject({ allDay: true, start: "1990-03-10", end: "1990-03-11", person: { kind: "birthday", year: 1990, month: 3, day: 10, calendar: "gregorian" } });
		// Each year once, on the day of its own calendar: 30 Esfand falls back to the 29th in a year without it.
		const range = (await v1(p.token, "/events?from=2027-02-01&to=2027-04-01")).data.events;
		expect(range.map((e: any) => [e.title, e.occurrenceStart])).toEqual([["A and B: anniversary", "2027-02-28"], ["Sara", "2027-03-10"], ["Ali", "2027-03-20"]]);

		// Read again: the ids stay and nothing gets a new revision.
		await v1(p.token, "/refresh", { body: {} });
		expect((await sync(p.token, { cursor: got.cursor })).cursor).toBe(got.cursor);

		// Read only, apart from its look and one's own alerts.
		const r = await sync(p.token, { cursor: got.cursor, events: [{ ...sara, title: "x", updatedAt: Date.now() + 5 }], alerts: [{ key: `${calendar.id}:${sara.id}`, alerts: [alert(0, "alarm")], updatedAt: Date.now() }] });
		expect(r.rejected).toHaveLength(1);
		expect(r.alerts).toHaveLength(1);

		await env.BIRTHDAY.setDates(user, "fail");
		await v1(p.token, "/refresh", { body: {} });
		expect((await sync(p.token)).events.filter((e: any) => !e.deleted)).toHaveLength(4);

		await env.BIRTHDAY.setDates(user, [date("d1")]);
		await v1(p.token, "/refresh", { body: {} });
		expect((await sync(p.token)).events.filter((e: any) => !e.deleted).map((e: any) => e.id)).toEqual([sara.id]);

		// Without dates and without the birthday app the calendar goes.
		await env.BIRTHDAY.setDates(user, []);
		await v1(p.token, "/refresh", { body: {} });
		expect(byId((await sync(p.token)).calendars, calendar.id)).toMatchObject({ deleted: true });
	});

	it("are reminded of when Coco Birthday says, with what is planned, and follow its changes at once", async () => {
		const user = newUser();
		const p = await phone(user);
		const service = new CalendarService(createExecutionContext(), appEnv);
		const shown = async () => (await sync(p.token)).events.filter((e: any) => !e.deleted).map((e: any) => [e.alerts, e.notes]);
		await env.BIRTHDAY.setDates(user, [date("d1", { presents: ["a scarf"], reminders: [{ daysBefore: 3, hour: 18 }, { daysBefore: 0, hour: 9 }] })]);
		await service.birthdaysChanged(user);
		expect(await shown()).toEqual([[[alert(3 * 1440 - 18 * 60), alert(-540)], "Planned present: a scarf"]]);
		// Not a minute later, as a sync would.
		await env.BIRTHDAY.setDates(user, [date("d1", { presents: ["a scarf", "tea"] })]);
		await registerUnified(p.token, pushToken(`${user}`), { installationId: `inst-${user}-0123456789` });
		await capturePushes(async (pushes) => {
			const ctx = createExecutionContext();
			await new CalendarService(ctx, appEnv).birthdaysChanged(user);
			await new CalendarService(ctx, appEnv).birthdaysChanged(user);
			await waitOnExecutionContext(ctx);
			// The second time nothing had changed.
			expect(pushes).toEqual([{ token: pushToken(`${user}`), data: { kind: "sync", app: "calendar" } }]);
		});
		expect(await shown()).toEqual([[[alert(-540)], "Planned presents: a scarf, tea"]]);
	});

	it("show an empty calendar to users of the birthday app", async () => {
		const p = await phone(1);
		expect((await sync(p.token)).calendars.map((c: any) => c.kind)).toContain("birthdays");
	});
});

describe("pills", () => {
	const HOUR = 3_600_000;
	const noon = Math.floor(Date.now() / (24 * HOUR)) * 24 * HOUR + 12 * HOUR;
	const dose = (hours: number, over: Partial<PillDose> = {}): PillDose => ({ pillId: "p1", title: "Ibuprofen 400 mg", notes: "Take 1 tablet", color: "#336699", dueAt: noon + hours * HOUR, status: "pending", answeredAt: null, ...over });
	const live = (rows: any[]) => rows.filter((e) => !e.deleted).sort((a, b) => (a.start < b.start ? -1 : 1));

	it("are reminders that ring elsewhere, done when taken or skipped, and follow Coco Pills at once", async () => {
		const user = newUser();
		const p = await phone(user);
		await env.PILLS.setDoses(user, { timeZone: "Europe/Berlin", doses: [] });
		await call((s) => s.pillsChanged(user));
		const empty = await sync(p.token);
		const calendar = empty.calendars.find((c: any) => c.kind === "pills");
		expect(calendar).toMatchObject({ name: "Pills", visible: true, alerts: [] });

		const at = noon - 47 * HOUR;
		await env.PILLS.setDoses(user, {
			timeZone: "UTC",
			doses: [dose(24 * -40), dose(-72, { status: "missed" }), dose(-48, { status: "taken", answeredAt: at }), dose(-47, { status: "skipped", answeredAt: at }), dose(48), dose(54)],
		});
		await call((s) => s.pillsChanged(user));
		const got = await sync(p.token);
		const events = live(got.events);
		expect(events.map((e: any) => [e.title, e.doneAt])).toEqual([
			["Ibuprofen 400 mg (missed)", null],
			["Ibuprofen 400 mg", at],
			["Ibuprofen 400 mg (skipped)", at],
			["Ibuprofen 400 mg", null],
			["Ibuprofen 400 mg", null],
		]);
		expect(events[3]).toMatchObject({ kind: "reminder", alerts: [], busy: false, color: "#336699", timeZone: "UTC", start: new Date(noon + 48 * HOUR).toISOString().slice(0, 16) });

		// The later ones move with the last answer: the same rows, and nothing else is new.
		await env.PILLS.setDoses(user, { timeZone: "UTC", doses: [dose(-72, { status: "missed" }), dose(-48, { status: "taken", answeredAt: at }), dose(-47, { status: "skipped", answeredAt: at }), dose(49), dose(55)] });
		await call((s) => s.pillsChanged(user));
		const moved = await sync(p.token, { cursor: got.cursor });
		expect(live(moved.events).map((e: any) => e.id)).toEqual(events.slice(3).map((e: any) => e.id));
		expect(moved.events).toHaveLength(2);

		// Read only, also its alerts.
		expect((await v1(p.token, `/events/${events[3].id}/alerts`, { method: "PUT", body: { alerts: [alert(0, "alarm")] } })).status).toBe(403);
		expect((await v1(p.token, `/events/${events[3].id}`, { method: "PUT", body: { title: "x" } })).status).toBe(403);

		await env.PILLS.setDoses(user, "fail");
		await call((s) => s.pillsChanged(user));
		expect(live((await sync(p.token)).events)).toHaveLength(5);

		// Without the pills app the calendar goes.
		await env.PILLS.setDoses(user, null);
		await call((s) => s.pillsChanged(user));
		const gone = await sync(p.token);
		expect(byId(gone.calendars, calendar.id)).toMatchObject({ deleted: true });
		expect(live(gone.events)).toEqual([]);
	});
});

describe("CalendarService", () => {
	const ics = (method: string, sequence: number, extra = "") =>
		["BEGIN:VCALENDAR", `METHOD:${method}`, "BEGIN:VEVENT", "UID:invite@x", `SEQUENCE:${sequence}`, "SUMMARY:Lunch", "DTSTART:20270105T120000Z", "DTEND:20270105T130000Z", ...(extra ? [extra] : []), "END:VEVENT", "END:VCALENDAR", ""].join("\r\n");

	it("says where an invitation is, puts it into the calendar, updates and removes it", async () => {
		const user = newUser();
		const status = (sequence: number) => call((s) => s.eventStatus(user, [{ uid: "invite@x", sequence, occurrence: null }]));
		expect(await status(0)).toEqual([{ uid: "invite@x", eventId: null, calendar: null, response: null, outdated: false }]);
		const added = await call((s) => s.importIcs(user, ics("REQUEST", 1), { response: "accepted" }));
		expect(added).toMatchObject({ events: [{ uid: "invite@x", calendar: { name: "Calendar", external: false }, response: "accepted", outdated: false }] });
		expect((await status(2))[0].outdated).toBe(true);
		await call((s) => s.importIcs(user, ics("CANCEL", 2), {}));
		expect((await status(2))[0].eventId).toBeNull();
		await call((s) => s.importIcs(user, ics("REQUEST", 3), { response: "tentative" }));
		await call((s) => s.importIcs(user, ics("REQUEST", 3), { response: "declined" }));
		expect((await status(3))[0].eventId).toBeNull();
	});

	describe("one occurrence of a series", () => {
		// Weekly from Tuesday 5 January 2027, 13:00 in Berlin.
		const vevent = (sequence: number, lines: string[]) => ["BEGIN:VEVENT", "UID:weekly@x", `SEQUENCE:${sequence}`, "SUMMARY:Weekly", ...lines, "END:VEVENT"];
		const file = (method: string, ...events: string[][]) => ["BEGIN:VCALENDAR", `METHOD:${method}`, ...events.flat(), "END:VCALENDAR", ""].join("\r\n");
		const series = vevent(0, ["DTSTART;TZID=Europe/Berlin:20270105T130000", "DTEND;TZID=Europe/Berlin:20270105T140000", "RRULE:FREQ=WEEKLY"]);
		const moved = (sequence: number) => vevent(sequence, ["RECURRENCE-ID:20270112T120000Z", "DTSTART:20270112T150000Z", "DTEND:20270112T160000Z"]);
		/** The second week, as the file without the series names it: in UTC, while the series is in Berlin. */
		const second = { originalStart: "2027-01-12T12:00", timeZone: "UTC" };

		async function withSeries() {
			const user = newUser();
			await call((s) => s.importIcs(user, file("REQUEST", series), { response: "accepted" }));
			const status = async (sequence: number, occurrence = second) => (await call((s) => s.eventStatus(user, [{ uid: "weekly@x", sequence, occurrence }])))[0];
			const whole = (await call((s) => s.eventStatus(user, [{ uid: "weekly@x", sequence: 0, occurrence: null }])))[0];
			return { user, status, seriesId: whole.eventId! };
		}

		it("an update is offered until it is stored, also with an unchanged SEQUENCE", async () => {
			for (const sequence of [0, 1]) {
				const t = await withSeries();
				expect(await t.status(sequence)).toMatchObject({ eventId: t.seriesId, calendar: { external: false }, response: "accepted", outdated: true });
				const imported = await call((s) => s.importIcs(t.user, file("REQUEST", moved(sequence)), {}));
				expect(imported).toMatchObject({ events: [{ outdated: false }] });
				const after = await t.status(sequence);
				expect(after).toMatchObject({ outdated: false, calendar: { external: false } });
				expect(after.eventId).not.toBe(t.seriesId);
				expect(after.eventId).not.toBeNull();
				expect((await t.status(sequence + 1)).outdated).toBe(true);
				// The other weeks are as before.
				expect(await t.status(0, { originalStart: "2027-01-19T13:00", timeZone: "Europe/Berlin" })).toMatchObject({ eventId: t.seriesId });
			}
		});

		it("answered when our calendar has only the series: that time gets its own row with the answer", async () => {
			const t = await withSeries();
			await env.MAIL.setAccounts(t.user, [{ id: 1, email: "me1@example.com", provider: "google", ok: true }]);
			const instance = { id: "s_20270112T120000Z", status: "confirmed", originalStartTime: { dateTime: "2027-01-12T12:00:00Z" } };
			await env.MAIL.setRoutes(t.user, [
				{ path: "calendars/primary/events?", body: { items: [{ id: "s" }] } },
				{ path: "calendars/primary/events/s/instances?", body: { items: [instance] } },
				{ path: "calendars/primary/events/s_20270112T120000Z", body: { id: instance.id, attendees: [{ email: "me1@example.com", self: true }] } },
				{ path: "calendars/primary/events/s_20270112T120000Z", method: "PATCH", body: {} },
			]);
			for (const response of ["declined", "tentative"] as const) {
				expect(await call((s) => s.respondExternal(t.user, 1, "weekly@x", second, response))).toEqual({ handled: true });
				const after = await t.status(0);
				expect(after).toMatchObject({ response, outdated: false, calendar: { external: false } });
				expect(after.eventId).not.toBe(t.seriesId);
			}
			expect(await t.status(0, { originalStart: "2027-01-19T13:00", timeZone: "Europe/Berlin" })).toMatchObject({ eventId: t.seriesId, response: "accepted" });
			// An answer to the whole series leaves the time that was answered on its own.
			await env.MAIL.setRoutes(t.user, [
				{ path: "calendars/primary/events?", body: { items: [{ id: "s" }] } },
				{ path: "calendars/primary/events/s", body: { id: "s", attendees: [{ email: "me1@example.com", self: true }] } },
				{ path: "calendars/primary/events/s", method: "PATCH", body: {} },
			]);
			expect(await call((s) => s.respondExternal(t.user, 1, "weekly@x", null, "declined"))).toEqual({ handled: true });
			expect(await t.status(0)).toMatchObject({ response: "tentative" });
			expect(await t.status(0, { originalStart: "2027-01-19T13:00", timeZone: "Europe/Berlin" })).toMatchObject({ response: "declined" });
		});

		it("answered by mail when our calendar has only the series: the row has the answer and keeps the series' colour", async () => {
			const t = await withSeries();
			const p = await phone(t.user);
			await v1(p.token, `/events/${t.seriesId}`, { method: "PUT", body: { color: "#112233" } });
			await call((s) => s.importIcs(t.user, file("REQUEST", moved(0)), { response: "tentative" }));
			const after = await t.status(0);
			expect(after).toMatchObject({ response: "tentative", outdated: false });
			expect((await v1(p.token, `/events/${after.eventId}`)).data.color).toBe("#112233");
		});

		it("a request for a deleted time brings it back, a cancellation doesn't", async () => {
			const t = await withSeries();
			const p = await phone(t.user);
			const times = async () => (await v1(p.token, "/events?from=2027-01-10&to=2027-01-15")).data.events.length;
			await call((s) => s.importIcs(t.user, file("CANCEL", moved(1)), {}));
			await call((s) => s.importIcs(t.user, file("CANCEL", moved(1)), {}));
			expect(await times()).toBe(0);
			const added = await call((s) => s.importIcs(t.user, file("REQUEST", moved(2)), { response: "accepted" }));
			expect(added).toMatchObject({ events: [{ response: "accepted", outdated: false }] });
			expect(await times()).toBe(1);
		});

		it("a RECURRENCE-ID in another zone replaces the time it names, not the one that reads the same", async () => {
			const user = newUser();
			const p = await phone(user);
			const daily = vevent(0, ["DTSTART;TZID=Pacific/Auckland:20270110T130000", "DTEND;TZID=Pacific/Auckland:20270110T140000", "RRULE:FREQ=DAILY;COUNT=5"]);
			await call((s) => s.importIcs(user, file("REQUEST", daily), {}));
			// 13:00 on the 12th in Pago Pago is 13:00 on the 13th in Auckland.
			await call((s) => s.importIcs(user, file("REQUEST", vevent(1, ["RECURRENCE-ID;TZID=Pacific/Pago_Pago:20270112T130000", "DTSTART;TZID=Pacific/Pago_Pago:20270112T150000"])), {}));
			const rows = (await sync(p.token)).events;
			expect(rows.filter((e: any) => e.originalStart).map((e: any) => e.originalStart)).toEqual(["2027-01-13T13:00"]);
		});

		it("is gone once removed, and a time the series doesn't have isn't there", async () => {
			const t = await withSeries();
			await call((s) => s.importIcs(t.user, file("CANCEL", moved(1)), {}));
			expect(await t.status(1)).toMatchObject({ eventId: null, calendar: null, response: null, outdated: false });
			expect(await t.status(1, { originalStart: "2027-01-13T12:00", timeZone: "UTC" })).toMatchObject({ eventId: null });
		});

		it("all-day: named by its date", async () => {
			const user = newUser();
			await call((s) => s.importIcs(user, file("REQUEST", vevent(0, ["DTSTART;VALUE=DATE:20270105", "RRULE:FREQ=WEEKLY"])), {}));
			const occurrence = { originalStart: "2027-01-12", timeZone: "UTC" };
			const status = async () => (await call((s) => s.eventStatus(user, [{ uid: "weekly@x", sequence: 0, occurrence }])))[0];
			expect((await status()).outdated).toBe(true);
			await call((s) => s.importIcs(user, file("REQUEST", vevent(0, ["RECURRENCE-ID;VALUE=DATE:20270112", "DTSTART;VALUE=DATE:20270113"])), {}));
			expect((await status()).outdated).toBe(false);
		});

		it("is answered at Google as that instance, never the series", async () => {
			const user = newUser();
			await phone(user);
			await env.MAIL.setAccounts(user, [{ id: 1, email: "me1@example.com", provider: "google", ok: true }]);
			const me = { email: "me1@example.com", self: true, responseStatus: "needsAction" };
			const respond = (occurrence: { originalStart: string; timeZone: string }) => call((s) => s.respondExternal(user, 1, "weekly@x", occurrence, "declined"));
			const writes = async () => (await env.MAIL.takeCalls(user)).filter((c) => c.method !== "GET").map((c) => decodeURIComponent(c.path));
			// The same moment, in the file's zone and in Google's.
			const berlin = { originalStart: "2027-01-12T13:00", timeZone: "Europe/Berlin" };
			const found = { path: "calendars/primary/events?", body: { items: [{ id: "s" }] } };
			const instance = { id: "s_20270112T120000Z", status: "confirmed", originalStartTime: { dateTime: "2027-01-12T07:00:00-05:00" } };
			await env.MAIL.setRoutes(user, [
				found,
				{ path: "calendars/primary/events/s/instances?", body: { items: [instance] } },
				{ path: "calendars/primary/events/s_20270112T120000Z", body: { id: instance.id, attendees: [me] } },
				{ path: "calendars/primary/events/s_20270112T120000Z", method: "PATCH", body: {} },
				{ path: "calendars/primary/events/s", body: { id: "s", attendees: [me] } },
				{ path: "calendars/primary/events/s", method: "PATCH", body: {} },
			]);
			expect(await respond(berlin)).toEqual({ handled: true });
			expect(await writes()).toEqual(["calendars/primary/events/s_20270112T120000Z?sendUpdates=all"]);

			// No such instance, or no instances at all: Mail answers by mail.
			await env.MAIL.setRoutes(user, [found, { path: "calendars/primary/events/s/instances?", body: { items: [] } }]);
			expect(await respond(berlin)).toEqual({ handled: false });
			await env.MAIL.setRoutes(user, [found]);
			expect(await respond(berlin)).toEqual({ handled: false });
			expect(await writes()).toEqual([]);
		});

		it("is found among the events read from Google, by the start it had", async () => {
			const user = newUser();
			const p = await phone(user);
			const me = { email: "me1@example.com", self: true, responseStatus: "needsAction" };
			const day = new Date(Date.now() + 5 * 86_400_000).toISOString().slice(0, 10);
			const next = new Date(Date.now() + 12 * 86_400_000).toISOString().slice(0, 10);
			const id = (d: string) => `s_${d.replaceAll("-", "")}T120000Z`;
			// The second one was moved by a day.
			const item = (d: string, at: string) => ({ id: id(d), recurringEventId: "s", iCalUID: "weekly@x", status: "confirmed", start: { dateTime: `${at}T12:00:00Z` }, end: { dateTime: `${at}T13:00:00Z` }, attendees: [me] });
			const moved = new Date(Date.now() + 13 * 86_400_000).toISOString().slice(0, 10);
			await env.MAIL.setAccounts(user, [{ id: 1, email: "me1@example.com", provider: "google", ok: true }]);
			await env.MAIL.setRoutes(user, [
				{ path: "users/me/calendarList", body: { items: [{ id: "main", primary: true, selected: true }] } },
				{ path: "calendars/main/events?", body: { items: [item(day, day), item(next, moved)], nextSyncToken: "t" } },
			]);
			await v1(p.token, "/refresh", { body: {} });
			const occurrence = { originalStart: `${next}T12:00`, timeZone: "UTC" };
			const rows = (await sync(p.token)).events;
			const row = rows.find((e: any) => e.start.startsWith(moved));
			const [status] = await call((s) => s.eventStatus(user, [{ uid: "weekly@x", sequence: 3, occurrence }]));
			expect(status).toMatchObject({ eventId: row.id, calendar: { external: true }, response: null, outdated: false });

			await env.MAIL.setRoutes(user, [
				{ path: `calendars/main/events/${id(next)}`, body: { id: id(next), attendees: [me] } },
				{ path: `calendars/main/events/${id(next)}`, method: "PATCH", body: {} },
			]);
			await env.MAIL.takeCalls(user);
			expect(await call((s) => s.respondExternal(user, 1, "weekly@x", occurrence, "accepted"))).toEqual({ handled: true });
			expect((await env.MAIL.takeCalls(user)).map((c) => [c.method, decodeURIComponent(c.path).split("?")[0]])).toEqual([["GET", `calendars/main/events/${id(next)}`], ["PATCH", `calendars/main/events/${id(next)}`]]);
			const after = (await sync(p.token)).events;
			expect(after.map((e: any) => [e.id === row.id, e.response]).sort()).toEqual([[false, "needs-action"], [true, "accepted"]]);

			// A request for the whole series still answers the series.
			await env.MAIL.setRoutes(user, [
				{ path: "calendars/main/events/s", body: { id: "s", attendees: [me] } },
				{ path: "calendars/main/events/s", method: "PATCH", body: {} },
			]);
			await env.MAIL.takeCalls(user);
			expect(await call((s) => s.respondExternal(user, 1, "weekly@x", null, "declined"))).toEqual({ handled: true });
			expect((await env.MAIL.takeCalls(user)).map((c) => [c.method, decodeURIComponent(c.path).split("?")[0]])).toEqual([["GET", "calendars/main/events/s"], ["PATCH", "calendars/main/events/s"]]);
		});

		it("is answered at Microsoft as that instance, never the series", async () => {
			const user = newUser();
			await phone(user);
			await env.MAIL.setAccounts(user, [{ id: 2, email: "me2@example.com", provider: "microsoft", ok: true }]);
			const found = { path: "me/events?", body: { value: [{ id: "m", responseStatus: { response: "notResponded" } }] } };
			const instances = {
				path: "me/events/m/instances?",
				body: {
					value: [
						{ id: "i1", originalStart: "2027-01-05T12:00:00Z" },
						{ id: "i2", originalStart: "2027-01-12T12:00:00Z" },
					],
				},
			};
			const occurrence = { originalStart: "2027-01-12T13:00", timeZone: "Europe/Berlin" };
			const respond = () => call((s) => s.respondExternal(user, 2, "weekly@x", occurrence, "tentative"));
			const writes = async () => (await env.MAIL.takeCalls(user)).filter((c) => c.method !== "GET").map((c) => c.path);
			await env.MAIL.setRoutes(user, [found, instances, { path: "me/events/i2/tentativelyAccept", method: "POST", status: 202, body: null }]);
			expect(await respond()).toEqual({ handled: true });
			expect(await writes()).toEqual(["me/events/i2/tentativelyAccept"]);

			await env.MAIL.setRoutes(user, [found, { path: "me/events/m/instances?", body: { value: [] } }]);
			expect(await respond()).toEqual({ handled: false });
			await env.MAIL.setRoutes(user, [found, { path: "me/events/m/instances?", status: 400, body: { error: { code: "ErrorInvalidRequest" } } }]);
			expect(await respond()).toEqual({ handled: false });
			expect(await writes()).toEqual([]);
		});
	});

	it("knows the user by every address they have in Mail", async () => {
		const user = newUser();
		const p = await phone(user);
		await env.MAIL.setAddresses(user, ["me@own.test"]);
		const invite = ics("REQUEST", 0, "ORGANIZER:mailto:sara@x.test\r\nATTENDEE;PARTSTAT=NEEDS-ACTION:mailto:Me@Own.test");
		await call((s) => s.importIcs(user, invite, { response: "accepted" }));
		expect((await sync(p.token)).events[0].attendees).toMatchObject([{ self: true, status: "accepted" }]);
	});

	it("only serves users of the app, each their own", async () => {
		expect(await call((s) => s.importIcs(MALLORY, ics("REQUEST", 0), {}))).toMatchObject({ status: 403 });
		const [a, b] = [newUser(), newUser()];
		await call((s) => s.importIcs(a, ics("REQUEST", 0), {}));
		expect((await call((s) => s.eventStatus(b, [{ uid: "invite@x", sequence: 0, occurrence: null }])))[0].eventId).toBeNull();
		expect((await call((s) => s.eventStatus(MALLORY, [{ uid: "invite@x", sequence: 0, occurrence: null }])))[0].eventId).toBeNull();
		expect(await call((s) => s.importIcs(a, "x".repeat(1024 * 1024 + 1), {}))).toMatchObject({ status: 413 });
	});

	it("answers at the provider when an external calendar of the account has the event, else leaves it to Mail", async () => {
		const user = newUser();
		const p = await phone(user);
		const respond = (accountId: number) => call((s) => s.respondExternal(user, accountId, "invite@x", null, "accepted"));
		await env.MAIL.setAccounts(user, [{ id: 1, email: "me1@example.com", provider: "google", ok: true }]);
		await env.MAIL.setRoutes(user, [{ path: "calendars/primary/events?", body: { items: [] } }]);
		expect(await respond(1)).toEqual({ handled: false });
		expect(await respond(9)).toEqual({ handled: false });

		// Not read yet: found by its UID.
		const me = { email: "me1@example.com", self: true, responseStatus: "needsAction" };
		await env.MAIL.setRoutes(user, [
			{ path: "calendars/primary/events?", body: { items: [{ id: "ev" }] } },
			{ path: "calendars/primary/events/ev", body: { id: "ev", attendees: [me] } },
			{ path: "calendars/primary/events/ev", method: "PATCH", body: {} },
		]);
		await env.MAIL.takeCalls(user);
		expect(await respond(1)).toEqual({ handled: true });
		expect((await env.MAIL.takeCalls(user)).map((c) => c.method)).toEqual(["GET", "GET", "PATCH"]);

		await env.MAIL.setRoutes(user, [{ path: "calendars/primary/events/ev", status: 403, body: { error: { code: "forbidden" } } }, { path: "calendars/primary/events?", body: { items: [{ id: "ev" }] } }]);
		expect(await respond(1)).toMatchObject({ status: 502 });
		expect((await v1(p.token, "/calendars")).status).toBe(200);
	});
});

describe("a server that has only Coco Calendar", () => {
	it("syncs, refreshes and imports without the other apps' workers", async () => {
		const alone = { ...appEnv, MAIL: undefined, BIRTHDAY: undefined, PILLS: undefined };
		const user = newUser();
		const p = await phone(user);
		await sync(p.token);
		expect(await refreshProducts(alone, user, true)).toBe(false);
		await refreshNow(alone, user);
		expect((await sync(p.token)).calendars.map((c: any) => [c.kind, c.error ?? null])).toEqual([["own", null]]);
		const ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:a\nDTSTART:20270111T100000Z\nATTENDEE:mailto:bo@example.com\nEND:VEVENT\nEND:VCALENDAR";
		expect(await importEvents(alone, user, readIcs(ics, "UTC"))).toMatchObject({ created: 1 });
	});
});
