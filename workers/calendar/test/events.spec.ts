import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { movedRule } from "../src/service";
import { BASE, byId, calendar, event, phone, signIn, sync, userPool, v1 } from "./helpers";

const newUser = userPool(150);

const range = async (token: string, from: string, to: string, q = "") => (await v1(token, `/events?from=${from}&to=${to}&q=${encodeURIComponent(q)}`)).data.events as any[];
const starts = (events: any[]) => events.map((e) => e.start);
const put = (token: string, id: string, body: unknown, query = "") => v1(token, `/events/${id}${query}`, { method: "PUT", body });
const remove = (token: string, id: string, query = "") => v1(token, `/events/${id}${query}`, { method: "DELETE" });

/** Every day at 18:00 in Berlin from 24 December, five times; the third one (the 26th) moved to 20:00, the fourth deleted. */
async function series() {
	const p = await phone(newUser());
	const { data: s } = await v1(p.token, "/events", { body: { title: "Walk", start: "2026-12-24T18:00", end: "2026-12-24T19:00", timeZone: "Europe/Berlin", rrule: "FREQ=DAILY;COUNT=5" } });
	const { data: moved } = await put(p.token, s.id, { start: "2026-12-26T20:00", end: "2026-12-26T21:00" }, "?scope=this&occurrence=2026-12-26T18:00");
	expect((await remove(p.token, s.id, "?scope=this&occurrence=2026-12-27T18:00")).status).toBe(200);
	return { ...p, s, moved, all: () => range(p.token, "2026-12-01", "2027-01-31") };
}

describe("events", () => {
	it("makes, reads, changes and deletes one", async () => {
		const p = await phone(newUser());
		await v1(p.token, "/settings", { method: "PUT", body: { timeZone: "Asia/Tehran" } });
		const made = await v1(p.token, "/events", { body: { title: "Dentist", start: "2026-12-24T09:00", end: "2026-12-24T10:00", id: "chosen-by-me", link: "https://x" } });
		expect(made.data).toMatchObject({ calendarId: p.calendarId, timeZone: "Asia/Tehran", link: null, alerts: null, seriesId: null });
		expect(made.data.id).not.toBe("chosen-by-me");
		// A new start alone keeps the length.
		expect((await put(p.token, made.data.id, { start: "2026-12-24T11:30" })).data).toMatchObject({ title: "Dentist", start: "2026-12-24T11:30", end: "2026-12-24T12:30" });
		expect((await range(p.token, "2026-12-24", "2026-12-24"))[0]).toMatchObject({ occurrenceStart: "2026-12-24T11:30", startAt: Date.parse("2026-12-24T08:00:00Z"), endAt: Date.parse("2026-12-24T09:00:00Z") });
		expect((await remove(p.token, made.data.id)).status).toBe(200);
		expect((await v1(p.token, `/events/${made.data.id}`)).status).toBe(404);
		expect((await sync(p.token, { cursor: p.cursor })).events).toEqual([expect.objectContaining({ id: made.data.id, deleted: true })]);
	});

	it("refuses what isn't an event, a calendar or a range", async () => {
		const p = await phone(newUser());
		const base = { start: "2026-12-24", end: "2026-12-25", allDay: true };
		for (const over of [{ end: "2026-12-24" }, { start: "2026-02-30" }, { rrule: "FREQ=YEARLY;BYWEEKNO=3" }, { timeZone: "Nowhere" }, { calendarId: crypto.randomUUID() }, { notes: "x".repeat(20_001) }]) {
			expect((await v1(p.token, "/events", { body: { ...base, ...over } })).status, JSON.stringify(over).slice(0, 50)).toBe(400);
		}
		expect((await v1(p.token, "/events?from=2026-01-01&to=2027-06-01")).status).toBe(400);
		expect((await v1(p.token, "/events?from=today")).status).toBe(400);
	});

	it("shows all-day events on their day in every zone, and hides hidden calendars and cancelled events", async () => {
		const p = await phone(newUser());
		const hidden = calendar({ visible: false });
		const nowruz = event(p.calendarId, { title: "Nowruz", allDay: true, start: "2027-03-21", end: "2027-03-22", rrule: "RSCALE=PERSIAN;FREQ=YEARLY" });
		await sync(p.token, { calendars: [hidden], events: [nowruz, event(hidden.id), event(p.calendarId, { status: "cancelled" })] });
		for (const timeZone of ["Pacific/Kiritimati", "Asia/Tehran", "Pacific/Pago_Pago"]) {
			await v1(p.token, "/settings", { method: "PUT", body: { timeZone } });
			expect(starts(await range(p.token, "2027-03-21", "2027-03-21"))).toEqual(["2027-03-21"]);
			expect(await range(p.token, "2027-03-22", "2027-03-22")).toEqual([]);
			expect(await range(p.token, "2026-12-24", "2026-12-24")).toEqual([]);
			// 1 Farvardin 1407 is 20 March 2028.
			expect((await range(p.token, "2028-03-01", "2028-03-31"))[0]).toMatchObject({ start: "2028-03-20", end: "2028-03-21" });
		}
	});

	it("finds words in title, place, notes and people, in Persian too", async () => {
		const p = await phone(newUser());
		await sync(p.token, { events: [event(p.calendarId, { title: "كتاب", location: "Café Central", attendees: [{ name: "Sara", email: "s@example.com" }] }), event(p.calendarId)] });
		for (const q of ["کتاب", "cafe sara", "s@example"]) expect(await range(p.token, "2026-12-01", "2026-12-31", q)).toHaveLength(1);
		expect(await range(p.token, "2026-12-01", "2026-12-31", "cafe dinner")).toEqual([]);
	});

	it("shows the same event in two calendars once, from the first of them", async () => {
		const p = await phone(newUser());
		const second = calendar({ position: 3 });
		const [a, b] = [event(second.id, { uid: "shared@x" }), event(p.calendarId, { uid: "shared@x", timeZone: "UTC", start: "2026-12-24T17:00", end: "2026-12-24T18:00" })];
		await sync(p.token, { calendars: [second], events: [a, b] });
		expect((await range(p.token, "2026-12-24", "2026-12-24")).map((e) => e.id)).toEqual([b.id]);
		await sync(p.token, { events: [{ ...b, start: "2026-12-24T15:00", updatedAt: b.updatedAt + 1 }] });
		expect(await range(p.token, "2026-12-24", "2026-12-24")).toHaveLength(2);
	});
});

describe("a repeating event", () => {
	it("this: one occurrence is replaced or left out", async () => {
		const { token, s, moved, all, cursor } = await series();
		expect(moved).toMatchObject({ seriesId: s.id, originalStart: "2026-12-26T18:00", uid: s.uid, rrule: null });
		expect(starts(await all())).toEqual(["2026-12-24T18:00", "2026-12-25T18:00", "2026-12-26T20:00", "2026-12-28T18:00"]);
		// Again, by the row that replaces it.
		await put(token, moved.id, { title: "Run" });
		expect((await all())[2]).toMatchObject({ id: moved.id, title: "Run", occurrenceStart: "2026-12-26T18:00" });
		// Deleting it doesn't bring the original back.
		await remove(token, moved.id);
		expect(starts(await all())).toEqual(["2026-12-24T18:00", "2026-12-25T18:00", "2026-12-28T18:00"]);
		const synced = await sync(token, { cursor });
		expect(byId(synced.events, s.id).exdates).toEqual(["2026-12-26T18:00", "2026-12-27T18:00"]);
		expect(byId(synced.events, moved.id).deleted).toBe(true);
	});

	it("this: asks for an occurrence that exists", async () => {
		const { token, s } = await series();
		expect((await put(token, s.id, { title: "x" }, "?scope=this")).status).toBe(400);
		expect((await put(token, s.id, { title: "x" }, "?scope=this&occurrence=2026-12-24T17:00")).status).toBe(404);
		expect((await put(token, s.id, { title: "x" }, "?scope=this&occurrence=2026-12-27T18:00")).status).toBe(404);
		expect((await put(token, s.id, { title: "x" }, "?scope=some")).status).toBe(400);
	});

	it("following: the series ends before it and a new one goes on", async () => {
		const { token, s, moved, all } = await series();
		const { data: rest } = await put(token, s.id, { title: "Swim" }, "?scope=following&occurrence=2026-12-25T18:00");
		expect(rest).toMatchObject({ title: "Swim", start: "2026-12-25T18:00", rrule: "FREQ=DAILY;COUNT=4" });
		expect([rest.id, rest.uid]).not.toEqual([s.id, s.uid]);
		expect((await all()).map((e) => [e.title, e.start])).toEqual([["Walk", "2026-12-24T18:00"], ["Swim", "2026-12-25T18:00"], ["Walk", "2026-12-26T20:00"], ["Swim", "2026-12-28T18:00"]]);
		expect((await v1(token, `/events/${moved.id}`)).data).toMatchObject({ seriesId: rest.id, uid: rest.uid });
	});

	it("following: replaced occurrences go when the times no longer match", async () => {
		const { token, s, moved, all } = await series();
		await put(token, s.id, { start: "2026-12-25T10:00", end: "2026-12-25T11:00" }, "?scope=following&occurrence=2026-12-25T18:00");
		expect(starts(await all())).toEqual(["2026-12-24T18:00", "2026-12-25T10:00", "2026-12-26T10:00", "2026-12-27T10:00", "2026-12-28T10:00"]);
		expect((await v1(token, `/events/${moved.id}`)).status).toBe(404);
	});

	it("following: from a moved occurrence put back to its time, its row stays with the edit", async () => {
		const { token, s, moved, all } = await series();
		const { data: rest } = await put(token, moved.id, { title: "Swim", start: "2026-12-26T18:00", end: "2026-12-26T18:30" }, "?scope=following&occurrence=2026-12-26T18:00");
		expect((await all()).map((e) => [e.title, e.start])).toEqual([["Walk", "2026-12-24T18:00"], ["Walk", "2026-12-25T18:00"], ["Swim", "2026-12-26T18:00"], ["Swim", "2026-12-28T18:00"]]);
		expect((await v1(token, `/events/${moved.id}`)).data).toMatchObject({ seriesId: rest.id, title: "Swim", end: "2026-12-26T18:30" });
	});

	it("all: from a moved occurrence the series moves only as far as that one did", async () => {
		const { token, s, moved, all } = await series();
		await put(token, moved.id, { start: "2026-12-27T18:00", end: "2026-12-27T18:30" }, "?scope=this");
		const { data } = await put(token, moved.id, { title: "Swim", start: "2026-12-27T18:00", end: "2026-12-27T18:30" }, "?scope=all&occurrence=2026-12-26T18:00");
		expect(data).toMatchObject({ id: s.id, start: s.start, title: "Swim" });
		expect((await all()).every((e) => e.title === "Swim")).toBe(true);
		expect((await v1(token, `/events/${moved.id}`)).data).toMatchObject({ title: "Swim", start: "2026-12-27T18:00", originalStart: "2026-12-26T18:00" });
	});

	it("following: deleting it keeps what came before; from the first on it is the whole series", async () => {
		const { token, s, all } = await series();
		await remove(token, s.id, "?scope=following&occurrence=2026-12-26T18:00");
		expect(starts(await all())).toEqual(["2026-12-24T18:00", "2026-12-25T18:00"]);
		await remove(token, s.id, "?scope=following&occurrence=2026-12-24T18:00");
		expect(await all()).toEqual([]);
	});

	it("all: other fields keep the exceptions, a new time drops them", async () => {
		const { token, s, moved, all } = await series();
		await put(token, s.id, { title: "Hike" }, "?scope=all");
		expect((await all()).map((e) => e.title)).toEqual(["Hike", "Hike", "Walk", "Hike"]);
		// The third occurrence dragged a day on and to 08:00 moves the whole series.
		await put(token, s.id, { start: "2026-12-27T08:00", end: "2026-12-27T08:30" }, "?scope=all&occurrence=2026-12-26T18:00");
		const events = await all();
		expect(starts(events)).toEqual([25, 26, 27, 28, 29].map((d) => `2026-12-${d}T08:00`));
		expect(events[4].end).toBe("2026-12-29T08:30");
		expect((await v1(token, `/events/${moved.id}`)).status).toBe(404);
	});

	it("all: moves to another calendar with its exceptions, and is deleted with them", async () => {
		const { token, s, moved, all } = await series();
		const work = calendar();
		await sync(token, { calendars: [work] });
		await put(token, s.id, { calendarId: work.id });
		expect((await v1(token, `/events/${moved.id}`)).data.calendarId).toBe(work.id);
		await remove(token, s.id);
		expect(await all()).toEqual([]);
		expect((await v1(token, `/events/${moved.id}`)).status).toBe(404);
	});

	it("moves its rule with its start", () => {
		expect(movedRule("FREQ=WEEKLY;BYDAY=TH", "2026-12-24", "2026-12-25")).toBe("FREQ=WEEKLY;BYDAY=FR");
		expect(movedRule("FREQ=MONTHLY;BYMONTHDAY=24", "2026-12-24", "2026-12-27")).toBe("FREQ=MONTHLY;BYMONTHDAY=27");
		expect(movedRule("FREQ=MONTHLY;BYMONTHDAY=1,24", "2026-12-24", "2026-12-27")).toBe("FREQ=MONTHLY;BYMONTHDAY=1,24");
		expect(movedRule("FREQ=MONTHLY;BYDAY=4TH", "2026-12-24", "2026-12-15")).toBe("FREQ=MONTHLY;BYDAY=3TU");
		expect(movedRule("FREQ=DAILY", "2026-12-24", "2026-12-15")).toBe("FREQ=DAILY");
	});
});

/**
 * Mondays 10:00–11:00 from 7 December, six times; the 14th and 4 January deleted; the 21st moved to 15:00–16:00 with a
 * place of its own; the 28th moved to the 29th.
 */
async function weekly() {
	const p = await phone(newUser());
	const { data: s } = await v1(p.token, "/events", { body: { title: "Yoga", start: "2026-12-07T10:00", end: "2026-12-07T11:00", timeZone: "Europe/Berlin", rrule: "FREQ=WEEKLY;COUNT=6;BYDAY=MO" } });
	const this_ = (at: string) => `?scope=this&occurrence=${at}T10:00`;
	const { data: moved } = await put(p.token, s.id, { start: "2026-12-21T15:00", end: "2026-12-21T16:00", location: "Park" }, this_("2026-12-21"));
	await put(p.token, s.id, { start: "2026-12-29T10:00" }, this_("2026-12-28"));
	for (const day of ["2026-12-14", "2027-01-04"]) await remove(p.token, s.id, this_(day));
	const all = async () => (await range(p.token, "2026-12-01", "2027-01-31")).map((e) => `${e.title} ${e.start} ${e.end.slice(11)} ${e.location}`.trim());
	return { ...p, s, moved, all };
}
const ON_MOVED = "&occurrence=2026-12-21T10:00";

describe("an edit of many is the difference to what was shown", () => {
	it("all, title only on a moved occurrence: the series keeps its time, the row and the others stay", async () => {
		const { token, moved, all } = await weekly();
		// As an agent may: the times it saw, sent back.
		await put(token, moved.id, { title: "Run", start: moved.start, end: moved.end }, `?scope=all${ON_MOVED}`);
		expect(await all()).toEqual(["Run 2026-12-07T10:00 11:00", "Run 2026-12-21T15:00 16:00 Park", "Yoga 2026-12-29T10:00 11:00", "Run 2027-01-11T10:00 11:00"]);
	});

	it("following, title only on a moved occurrence: its row goes on with the new series", async () => {
		const { token, moved, all } = await weekly();
		const { data: rest } = await put(token, moved.id, { title: "Run" }, `?scope=following${ON_MOVED}`);
		expect(rest).toMatchObject({ start: "2026-12-21T10:00", end: "2026-12-21T11:00", location: "", rrule: "FREQ=WEEKLY;COUNT=4;BYDAY=MO", exdates: ["2027-01-04T10:00"] });
		expect((await v1(token, `/events/${moved.id}`)).data).toMatchObject({ seriesId: rest.id, uid: rest.uid, title: "Run", start: "2026-12-21T15:00", location: "Park" });
		expect(await all()).toEqual(["Yoga 2026-12-07T10:00 11:00", "Run 2026-12-21T15:00 16:00 Park", "Yoga 2026-12-29T10:00 11:00", "Run 2027-01-11T10:00 11:00"]);
	});

	it("a new time on a moved occurrence: the series takes it, the length stays", async () => {
		const a = await weekly();
		await put(a.token, a.moved.id, { start: "2026-12-21T16:00" }, `?scope=all${ON_MOVED}`);
		expect(await a.all()).toEqual([7, 14, 21, 28].map((d) => `Yoga 2026-12-${String(d).padStart(2, "0")}T16:00 17:00`).concat(["Yoga 2027-01-04T16:00 17:00", "Yoga 2027-01-11T16:00 17:00"]));
		const b = await weekly();
		await put(b.token, b.moved.id, { start: "2026-12-22T16:00", end: "2026-12-22T17:00" }, `?scope=following${ON_MOVED}`);
		expect(await b.all()).toEqual(["Yoga 2026-12-07T10:00 11:00", "Yoga 2026-12-22T16:00 17:00", "Yoga 2026-12-29T16:00 17:00", "Yoga 2027-01-05T16:00 17:00", "Yoga 2027-01-12T16:00 17:00"]);
	});

	it("an end alone changes only the length", async () => {
		const a = await weekly();
		const { data } = await put(a.token, a.s.id, { end: "2027-01-11T12:00" }, "?scope=all&occurrence=2027-01-11T10:00");
		expect(data).toMatchObject({ start: "2026-12-07T10:00", end: "2026-12-07T12:00" });
		const b = await weekly();
		await put(b.token, b.moved.id, { end: "2026-12-21T17:00" }, `?scope=following${ON_MOVED}`);
		expect(await b.all()).toEqual(["Yoga 2026-12-07T10:00 11:00", "Yoga 2026-12-21T15:00 17:00 Park", "Yoga 2026-12-29T10:00 11:00", "Yoga 2027-01-11T10:00 12:00"]);
	});

	it("only the day changed: the series moves by those days, keeps its clock time, and what was deleted stays deleted", async () => {
		for (const scope of ["all", "following"]) {
			const { token, moved, all } = await weekly();
			await put(token, moved.id, { start: "2026-12-22T15:00", end: "2026-12-22T16:00" }, `?scope=${scope}${ON_MOVED}`);
			const first = scope === "all" ? "Yoga 2026-12-08T10:00 11:00" : "Yoga 2026-12-07T10:00 11:00";
			expect(await all()).toEqual([first, "Yoga 2026-12-22T15:00 16:00 Park", "Yoga 2026-12-29T10:00 11:00", "Yoga 2027-01-12T10:00 11:00"]);
		}
	});

	it("only the clock time changed: the series stays on its day", async () => {
		const { token, s } = await weekly();
		const { data } = await put(token, s.id, { start: "2027-01-11T12:00" }, "?scope=all&occurrence=2027-01-11T10:00");
		expect(data).toMatchObject({ start: "2026-12-07T12:00", end: "2026-12-07T13:00", rrule: "FREQ=WEEKLY;COUNT=6;BYDAY=MO" });
	});

	it("an nth weekday moved by days drops what no longer names an occurrence", async () => {
		const p = await phone(newUser());
		const { data: s } = await v1(p.token, "/events", { body: { title: "Club", start: "2027-01-12T10:00", end: "2027-01-12T11:00", rrule: "FREQ=MONTHLY;COUNT=3;BYDAY=2TU" } });
		await remove(p.token, s.id, "?scope=this&occurrence=2027-02-09T10:00");
		const { data } = await put(p.token, s.id, { start: "2027-01-13T10:00" }, "?scope=all&occurrence=2027-01-12T10:00");
		expect(data).toMatchObject({ rrule: "FREQ=MONTHLY;COUNT=3;BYDAY=2WE", exdates: [] });
	});

	it("changing all day changes start and length", async () => {
		const { token, moved } = await weekly();
		const { data } = await put(token, moved.id, { allDay: true, start: "2026-12-21", end: "2026-12-22" }, `?scope=all${ON_MOVED}`);
		expect(data).toMatchObject({ allDay: true, start: "2026-12-07", end: "2026-12-08" });
	});

	it("biweekly Monday and Friday moved a day back stays in the same weeks", async () => {
		const p = await phone(newUser());
		const { data: s } = await v1(p.token, "/events", { body: { title: "Gym", start: "2027-01-04T10:00", end: "2027-01-04T11:00", rrule: "FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=MO,FR" } });
		await put(p.token, s.id, { start: "2027-01-03T10:00" }, "?scope=all");
		expect(starts(await range(p.token, "2027-01-01", "2027-02-28"))).toEqual(["2027-01-03T10:00", "2027-01-07T10:00", "2027-01-17T10:00", "2027-01-21T10:00"]);
	});

	it("a yearly nth weekday moves with its day", () => {
		expect(movedRule("FREQ=YEARLY;BYMONTH=3;BYDAY=2TU", "2026-03-10", "2026-04-15")).toBe("FREQ=YEARLY;BYMONTH=4;BYDAY=3WE");
	});
});

describe(".ics files", () => {
	const ics = (method: string, ...events: string[]) => ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//x//x//EN", `METHOD:${method}`, ...events.flatMap((e) => ["BEGIN:VEVENT", ...e.split("\n"), "END:VEVENT"]), "END:VCALENDAR", ""].join("\r\n");
	const weekly = (extra = "", sequence = 0) => `UID:team@example.com\nSEQUENCE:${sequence}\nDTSTAMP:20261201T000000Z\nSUMMARY:Team\nDTSTART:20261224T090000Z\nDTEND:20261224T100000Z\nRRULE:FREQ=WEEKLY;COUNT=3${extra}`;
	const moved = "UID:team@example.com\nDTSTAMP:20261201T000000Z\nSUMMARY:Team (late)\nRECURRENCE-ID:20261231T090000Z\nDTSTART:20261231T120000Z\nDTEND:20261231T130000Z";
	const load = (token: string, text: string, calendarId?: string) => v1(token, "/ics/import", { body: { ics: text, calendarId } });

	it("reads a file without storing it", async () => {
		const token = signIn(newUser());
		const { data } = await v1(token, "/ics/parse", { body: { ics: ics("REQUEST", weekly()) } });
		expect(data).toMatchObject({ method: "REQUEST", notes: [], events: [{ uid: "team@example.com", rrule: "FREQ=WEEKLY;COUNT=3" }] });
		expect(data.events[0]).not.toHaveProperty("id");
		expect((await sync(token)).events).toEqual([]);
		expect((await v1(token, "/ics/parse", { body: { ics: "" } })).status).toBe(400);
		expect((await v1(token, "/ics/parse", { body: { ics: "x".repeat(1024 * 1024 + 1) } })).status).toBe(413);
	});

	it("adds, updates and cancels by UID, and gives a series back as a file", async () => {
		const p = await phone(newUser());
		const first = await load(p.token, ics("REQUEST", weekly(), moved));
		expect(first.data).toMatchObject({ created: 2, updated: 0, removed: 0 });
		const seen = () => range(p.token, "2026-12-01", "2027-01-31");
		expect(starts(await seen())).toEqual(["2026-12-24T09:00", "2026-12-31T12:00", "2027-01-07T09:00"]);

		const id = first.data.eventIds[0];
		await put(p.token, id, { color: "#112233" });
		const second = await load(p.token, ics("REQUEST", weekly("\nLOCATION:Room 2", 3)));
		expect(second.data).toMatchObject({ created: 0, eventIds: [id] });
		// What the file says is new, what was chosen here stays.
		expect((await v1(p.token, `/events/${id}`)).data).toMatchObject({ location: "Room 2", sequence: 3, color: "#112233" });
		// An older version of it changes nothing.
		const old = await load(p.token, ics("REQUEST", weekly("\nLOCATION:Room 1", 2)));
		expect(old.data).toMatchObject({ created: 0, updated: 0 });
		expect(old.data.notes[0]).toContain("newer version");

		const file = await SELF.fetch(`${BASE}/api/v1/events/${id}/ics`, { headers: { authorization: `Bearer ${p.token}` } });
		expect(file.headers.get("content-type")).toContain("text/calendar");
		const text = await file.text();
		expect(text).toContain("RRULE:FREQ=WEEKLY;COUNT=3");
		expect(text).toContain("RECURRENCE-ID");

		// One occurrence is cancelled, then all of it.
		await load(p.token, ics("CANCEL", "UID:team@example.com\nSEQUENCE:4\nDTSTAMP:20261201T000000Z\nRECURRENCE-ID:20270107T090000Z\nDTSTART:20270107T090000Z\nSTATUS:CANCELLED"));
		expect(starts(await seen())).toEqual(["2026-12-24T09:00", "2026-12-31T12:00"]);
		expect((await load(p.token, ics("CANCEL", weekly("", 5)))).data).toMatchObject({ removed: 2 });
		expect(await seen()).toEqual([]);
	});

	it("only goes into own calendars", async () => {
		const p = await phone(newUser());
		expect((await load(p.token, ics("PUBLISH", weekly()), crypto.randomUUID())).status).toBe(400);
		const work = calendar();
		await sync(p.token, { calendars: [work] });
		await load(p.token, ics("PUBLISH", weekly()), work.id);
		expect((await range(p.token, "2026-12-24", "2026-12-24"))[0].calendarId).toBe(work.id);
	});
});
