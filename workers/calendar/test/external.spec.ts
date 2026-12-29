import { env } from "cloudflare:test";
import type { CalendarAccount } from "@coco/calendar-sdk";
import { beforeEach, describe, expect, it } from "vitest";
import { runCron } from "../src/refresh";
import { originalUid } from "../src/providers/microsoft";
import { alert, appEnv, byId, phone, sync, userPool, v1, type Route } from "./helpers";

const newUser = userPool(200);

const DAY = 86_400_000;
/** A date some days from today, so that everything lies in the window a refresh reads. */
const day = (n: number) => new Date(Date.now() + n * DAY).toISOString().slice(0, 10);

const account = (id: number, provider: "google" | "microsoft" = "google", ok = true): CalendarAccount => ({ id, email: `me${id}@example.com`, provider, ok });

const gCalendar = (id: string, over: Record<string, unknown> = {}) => ({ id, summary: id, backgroundColor: "#16a765", selected: true, timeZone: "Europe/Berlin", ...over });
const gEvent = (id: string, over: Record<string, unknown> = {}) => ({
	id,
	status: "confirmed",
	iCalUID: `${id}@google.com`,
	summary: id,
	start: { dateTime: `${day(3)}T10:00:00Z` },
	end: { dateTime: `${day(3)}T11:00:00Z` },
	...over,
});
const gList = (...items: unknown[]): Route => ({ path: "users/me/calendarList", body: { items } });
const gPage = (calendar: string, body: Record<string, unknown>, when = ""): Route => ({ path: `calendars/${calendar}/events?${when}`, body });

/** A user with a phone, one account in Mail and routes for it. */
async function connected(routes: Route[], accounts = [account(1)]) {
	const user = newUser();
	const p = await phone(user);
	await env.MAIL.setAccounts(user, accounts);
	await env.MAIL.setRoutes(user, routes);
	const refresh = async () => (await v1(p.token, "/refresh", { body: {} })).data.calendars as any[];
	/** Everything the server has. */
	const all = () => sync(p.token);
	return { ...p, user, refresh, all };
}

const titles = (rows: any[]) => rows.filter((r) => !r.deleted).map((r) => r.title).sort();

describe("Google", () => {
	const routes = (events: unknown[], token = "tok1") => [gList(gCalendar("main", { primary: true, defaultReminders: [{ method: "popup", minutes: 10 }, { method: "email", minutes: 60 }] })), gPage("main", { items: events, nextSyncToken: token }, "singleEvents=true")];

	it("copies calendars and events, without the birthdays of contacts and hidden calendars", async () => {
		const t = await connected([
			gList(gCalendar("main", { primary: true }), gCalendar("off", { selected: false }), gCalendar("x#contacts@group.v.calendar.google.com"), gCalendar("gone", { hidden: true })),
			gPage("main", {
				items: [
					gEvent("meet", {
						hangoutLink: "https://meet.example/abc",
						description: "<b>Agenda</b><br>one &amp; two",
						reminders: { useDefault: false, overrides: [{ method: "popup", minutes: 30 }] },
						attendees: [{ email: "me1@example.com", self: true, responseStatus: "needsAction" }, { email: "sara@example.com", responseStatus: "accepted" }],
						organizer: { email: "sara@example.com", displayName: "Sara" },
					}),
					gEvent("trip", { start: { date: day(5) }, end: { date: day(7) } }),
					gEvent("cancelled", { status: "cancelled" }),
				],
				nextSyncToken: "tok1",
			}),
			gPage("off", { items: [], nextSyncToken: "tok1" }),
		]);
		const calendars = await t.refresh();
		expect(calendars.filter((c) => c.kind === "external").map((c) => [c.name, c.visible, c.accountEmail, c.provider, c.error])).toEqual([
			["main", true, "me1@example.com", "google", null],
			["off", false, "me1@example.com", "google", null],
		]);
		const { events } = await t.all();
		expect(titles(events)).toEqual(["meet", "trip"]);
		expect(events.find((e: any) => e.title === "meet")).toMatchObject({
			uid: "meet@google.com",
			url: "https://meet.example/abc",
			notes: "Agenda\none & two",
			alerts: [alert(30)],
			response: "needs-action",
			start: `${day(3)}T${new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Berlin", hour: "2-digit", minute: "2-digit" }).format(new Date(`${day(3)}T10:00:00Z`))}`,
			timeZone: "Europe/Berlin",
			seriesId: null,
			rrule: null,
		});
		expect(events.find((e: any) => e.title === "trip")).toMatchObject({ allDay: true, start: day(5), end: day(7) });
	});

	it("reads on with the syncToken; unchanged rows keep their revision", async () => {
		const t = await connected(routes([gEvent("a"), gEvent("b"), gEvent("c")]));
		await t.refresh();
		const first = await t.all();
		await env.MAIL.setRoutes(t.user, [...routes([]).slice(0, 1), gPage("main", { items: [], nextSyncToken: "tok2" }, "singleEvents=true")]);
		await t.refresh();
		expect((await sync(t.token, { cursor: first.cursor })).cursor).toBe(first.cursor);
		await env.MAIL.takeCalls(t.user);

		await env.MAIL.setRoutes(t.user, [...routes([]).slice(0, 1), gPage("main", { items: [gEvent("a"), gEvent("b", { summary: "B!" }), { id: "c", status: "cancelled" }], nextSyncToken: "tok3" }, "singleEvents=true")]);
		await t.refresh();
		const next = await sync(t.token, { cursor: first.cursor });
		expect(next.events.map((e: any) => (e.deleted ? "deleted" : e.title)).sort()).toEqual(["B!", "deleted"]);
		const read = (await env.MAIL.takeCalls(t.user)).find((c) => c.path.includes("/events?"))!;
		expect(read.path).toContain("syncToken=tok2");
		expect(read.path).not.toContain("timeMin");
	});

	it("starts over on 410 and drops what the full read no longer has", async () => {
		const t = await connected(routes([gEvent("a"), gEvent("b")]));
		await t.refresh();
		const first = await t.all();
		await env.MAIL.setRoutes(t.user, [...routes([]).slice(0, 1), { path: "syncToken=tok1", status: 410, body: {} }, gPage("main", { items: [gEvent("a")], nextSyncToken: "tok9" })]);
		await t.refresh();
		await t.refresh();
		const next = await sync(t.token, { cursor: first.cursor });
		expect(next.events).toEqual([expect.objectContaining({ deleted: true })]);
		expect(titles((await t.all()).events)).toEqual(["a"]);
	});

	it("keeps what the user chose through a refresh, and takes no other change", async () => {
		const t = await connected(routes([gEvent("a")]));
		await t.refresh();
		const got = await t.all();
		const cal = got.calendars.find((c: any) => c.kind === "external");
		const [event] = got.events;
		const key = `${cal.id}:${event.id}`;
		const done = await sync(t.token, {
			calendars: [{ ...cal, name: "Mine", color: "#000000", visible: false, alerts: [alert(5, "alarm")], updatedAt: Date.now() + 10 }],
			events: [{ ...event, title: "Edited", updatedAt: Date.now() + 10 }],
			alerts: [{ key, alerts: [alert(60, "nag")], updatedAt: Date.now() }],
		});
		expect(done.rejected).toEqual([expect.objectContaining({ kind: "event", id: event.id })]);
		expect(byId(done.events, event.id).title).toBe("a");
		await env.MAIL.setRoutes(t.user, routes([gEvent("a", { summary: "a2" })], "tok2"));
		await t.refresh();
		const after = await t.all();
		expect(byId(after.calendars, cal.id)).toMatchObject({ name: "Mine", color: "#000000", visible: false, alerts: [alert(5, "alarm")] });
		expect(after.alerts).toEqual([expect.objectContaining({ key, alerts: [alert(60, "nag")] })]);
		expect((await v1(t.token, `/events/${event.id}`, { method: "DELETE" })).status).toBe(403);
	});

	it("shows why a calendar can't be read and removes what is gone from Mail", async () => {
		const t = await connected(routes([gEvent("a")]));
		await t.refresh();
		await env.MAIL.setAccounts(t.user, [account(1, "google", false)]);
		let calendars = await t.refresh();
		expect(calendars.find((c) => c.kind === "external").error).toBe("Connect the account again in Coco Mail");
		expect(titles((await t.all()).events)).toEqual(["a"]);

		await env.MAIL.setAccounts(t.user, [account(1)]);
		calendars = await t.refresh();
		expect(calendars.find((c) => c.kind === "external").error).toBeNull();

		const before = await t.all();
		await env.MAIL.setAccounts(t.user, []);
		calendars = await t.refresh();
		expect(calendars.map((c) => c.kind)).toEqual(["own"]);
		const after = await sync(t.token, { cursor: before.cursor });
		expect(after.calendars).toEqual([expect.objectContaining({ deleted: true })]);
		expect(after.events).toEqual([expect.objectContaining({ deleted: true })]);
	});

	it("shows an event that is also in ours once, ours first", async () => {
		const t = await connected(routes([gEvent("a", { iCalUID: "shared@x" })]));
		await t.refresh();
		await v1(t.token, "/ics/import", { body: { ics: ["BEGIN:VCALENDAR", "BEGIN:VEVENT", "UID:shared@x", "SUMMARY:a", `DTSTART:${day(3).replaceAll("-", "")}T100000Z`, `DTEND:${day(3).replaceAll("-", "")}T110000Z`, "END:VEVENT", "END:VCALENDAR", ""].join("\r\n") } });
		const { data } = await v1(t.token, `/events?from=${day(2)}&to=${day(4)}`);
		expect(data.events).toHaveLength(1);
		expect(data.events[0].calendarId).toBe(t.calendarId);
	});

	it("answers an invitation at Google for the whole series", async () => {
		const instance = gEvent("s_1", { recurringEventId: "s", attendees: [{ email: "me1@example.com", self: true, responseStatus: "needsAction" }] });
		const t = await connected(routes([instance]));
		await t.refresh();
		const event = (await t.all()).events[0];
		await env.MAIL.setRoutes(t.user, [
			{ path: "calendars/main/events/s", body: { id: "s", etag: '"1"', attendees: [{ email: "me1@example.com", self: true, responseStatus: "needsAction" }, { email: "b@x.com" }] } },
			{ path: "calendars/main/events/s", method: "PATCH", body: {} },
		]);
		await env.MAIL.takeCalls(t.user);
		const answered = await v1(t.token, `/events/${event.id}/respond`, { body: { response: "accepted" } });
		expect(answered.data).toMatchObject({ response: "accepted", attendees: [{ status: "accepted", self: true }] });
		const patch = (await env.MAIL.takeCalls(t.user)).find((c) => c.method === "PATCH")!;
		expect(patch.path).toContain("sendUpdates=all");
		expect(patch.headers).toEqual({ "if-match": '"1"' });
		expect((patch.body as any).attendees).toHaveLength(2);
		expect((await v1(t.token, `/events/${event.id}/respond`, { body: { response: "maybe" } })).status).toBe(400);
	});
});

describe("Microsoft", () => {
	const calendars: Route = { path: "me/calendars?", body: { value: [{ id: "cal", name: "Calendar", isDefaultCalendar: true, hexColor: "#ff0000" }] } };
	const graph = "https://graph.microsoft.com/v1.0/";
	const time = (date: string, t: string) => ({ dateTime: `${date}T${t}:00.0000000`, timeZone: "UTC" });
	const master = {
		id: "m",
		type: "seriesMaster",
		subject: "Weekly",
		iCalUId: "weekly@outlook",
		isReminderOn: true,
		reminderMinutesBeforeStart: 15,
		originalStartTimeZone: "UTC",
		responseStatus: { response: "notResponded" },
		onlineMeeting: { joinUrl: "https://teams.example/1" },
		body: { content: "text body" },
		start: time(day(1), "09:00"),
		end: time(day(1), "10:00"),
	};
	const occurrence = (id: string, n: number) => ({ id, type: "occurrence", seriesMasterId: "m", start: time(day(n), "09:00"), end: time(day(n), "10:00") });
	const single = { id: "one", type: "singleInstance", subject: "Off", isAllDay: true, iCalUId: "off@outlook", originalStartTimeZone: "UTC", start: time(day(4), "00:00"), end: time(day(5), "00:00") };

	it("reads pages of a delta, puts occurrences and their series together, and follows removals", async () => {
		const t = await connected(
			[calendars, { path: "skiptoken=2", body: { value: [master], "@odata.deltaLink": `${graph}delta?deltatoken=1` } }, { path: "calendarView/delta", body: { value: [occurrence("o1", 1), occurrence("o2", 8), single], "@odata.nextLink": `${graph}delta?skiptoken=2` } }],
			[account(2, "microsoft")],
		);
		await t.refresh();
		let { events } = await t.all();
		expect(titles(events)).toEqual(["Off", "Weekly", "Weekly"]);
		expect(events.find((e: any) => e.title === "Weekly")).toMatchObject({ uid: "weekly@outlook", url: "https://teams.example/1", notes: "text body", alerts: [alert(15)], response: "needs-action" });
		expect(events.find((e: any) => e.title === "Off")).toMatchObject({ allDay: true, start: day(4), end: day(5) });
		expect((await env.MAIL.takeCalls(t.user)).filter((c) => c.path.includes("delta")).map((c) => c.headers?.prefer)).toEqual(expect.arrayContaining([expect.stringContaining('outlook.body-content-type="text"')]));

		const ids = events.filter((e: any) => e.title === "Weekly").sort((a: any, b: any) => a.start.localeCompare(b.start));
		await env.MAIL.setRoutes(t.user, [calendars, { path: "deltatoken=1", body: { value: [{ id: "o2", "@removed": { reason: "deleted" } }, { ...master, subject: "Renamed" }], "@odata.deltaLink": `${graph}delta?deltatoken=2` } }]);
		await t.refresh();
		events = (await t.all()).events;
		expect(titles(events)).toEqual(["Off", "Renamed"]);
		expect(byId(events, ids[1].id)).toMatchObject({ deleted: true });

		await env.MAIL.setRoutes(t.user, [{ path: "me/events/m/tentativelyAccept", method: "POST", status: 202, body: null }]);
		await env.MAIL.takeCalls(t.user);
		expect((await v1(t.token, `/events/${ids[0].id}/respond`, { body: { response: "tentative" } })).data.response).toBe("tentative");
		expect((await env.MAIL.takeCalls(t.user)).at(-1)).toMatchObject({ method: "POST", path: "me/events/m/tentativelyAccept", body: { sendResponse: true } });
	});

	it("asks for a series no page had", async () => {
		const t = await connected(
			[calendars, { path: "calendarView/delta", body: { value: [occurrence("o1", 1)], "@odata.deltaLink": `${graph}delta?deltatoken=1` } }, { path: "deltatoken=1", body: { value: [], "@odata.deltaLink": `${graph}delta?deltatoken=1` } }, { path: "me/events/m", body: master }],
			[account(2, "microsoft")],
		);
		// What one request can't do, the next does.
		await t.refresh();
		await t.refresh();
		expect(titles((await t.all()).events)).toEqual(["Weekly"]);
	});

	it("gives back the UID an invitation had in the mail", () => {
		const hex = (s: string) => Array.from(new TextEncoder().encode(s), (b) => b.toString(16).padStart(2, "0")).join("");
		expect(originalUid(`040000008200E00074C5B7101A82E008${"0".repeat(40)}20000000${hex("vCal-Uid")}01000000${hex("abc@x")}00`.toUpperCase())).toBe("abc@x");
		expect(originalUid("plain@x")).toBe("plain@x");
	});
});

describe("the cron", () => {
	// It does everybody's work: that of the users of other tests waits.
	beforeEach(async () => {
		const later = Date.now() + DAY;
		await appEnv.DB.batch(["UPDATE calendar_settings SET accounts_due = ?", "UPDATE calendar_accounts SET due = ?", "UPDATE calendar_sources SET due = ?"].map((sql) => appEnv.DB.prepare(sql).bind(later)));
	});

	it("is bounded per run, gets to everything in time, and a failing account doesn't hold up the others", async () => {
		const names = Array.from({ length: 20 }, (_, i) => `c${i}`);
		const t = await connected(
			[
				{ ...gList(...names.map((n) => gCalendar(n))), accountId: 1 },
				{ path: "users/me/calendarList", accountId: 3, status: 500, body: {} },
				...names.map((n) => gPage(n, { items: [gEvent(`e-${n}`)], nextSyncToken: "s" })),
			],
			[account(3), account(1)],
		);
		let runs = 0;
		for (; runs < 12; runs++) {
			await env.MAIL.takeCalls(t.user);
			await runCron(appEnv);
			const calls = await env.MAIL.takeCalls(t.user);
			expect(calls.length).toBeLessThanOrEqual(12);
			if (!calls.length) break;
		}
		expect(runs).toBeGreaterThan(1);
		const got = await t.all();
		expect(titles(got.events)).toHaveLength(20);
		const failing = await appEnv.DB.prepare("SELECT failures, due FROM calendar_accounts WHERE user_id = ? AND account_id = 3").bind(t.user).first<{ failures: number; due: number }>();
		expect(failing!.failures).toBe(1);
		expect(failing!.due).toBeGreaterThan(Date.now());
	});

	it("reads calendars once an hour, public holidays once a day and in full, and all when asked to, the holidays last", async () => {
		const holidays = "en.am#holiday@group.v.calendar.google.com";
		const t = await connected([gList(gCalendar(holidays), gCalendar("main")), gPage(holidays, { items: [gEvent("New Year")], nextSyncToken: "s" }), gPage("main", { items: [gEvent("a")], nextSyncToken: "s" })]);
		/** The calendars whose events were asked for since the last time, in that order. */
		const read = async () => (await env.MAIL.takeCalls(t.user)).filter((c) => c.path.includes("/events?")).map((c) => (decodeURIComponent(c.path).includes(holidays) ? `holidays${c.path.includes("syncToken") ? " by token" : ""}` : "main"));
		/** As if everything had happened that much earlier. */
		const later = (ms: number) =>
			appEnv.DB.prepare("UPDATE calendar_sources SET due = due - ?2, read_at = read_at - ?2, full_at = full_at - ?2 WHERE user_id = ?1").bind(t.user, ms).run();
		await t.refresh();
		// What one request can't do, the next runs do.
		await runCron(appEnv);
		await runCron(appEnv);
		expect(titles((await t.all()).events)).toEqual(["New Year", "a"]);
		await read();

		// The others once an hour; a phone's sync asks for nothing.
		await later(50 * 60_000);
		await t.all();
		await runCron(appEnv);
		expect(await read()).toEqual([]);
		await later(11 * 60_000);
		await runCron(appEnv);
		expect(await read()).toEqual(["main"]);

		await later(DAY / 2);
		await t.refresh();
		expect(await read()).toEqual(["main", "holidays"]);

		await later(DAY + 60_000);
		await runCron(appEnv);
		expect((await read()).sort()).toEqual(["holidays", "main"]);
		expect(titles((await t.all()).events)).toEqual(["New Year", "a"]);
	});

	it("goes on from the page it stopped at", async () => {
		const pages = 25;
		const t = await connected([
			gList(gCalendar("big")),
			...Array.from({ length: pages - 1 }, (_, i) => ({ path: `pageToken=p${i + 1}`, body: { items: [gEvent(`n${i + 1}`)], ...(i + 2 < pages ? { nextPageToken: `p${i + 2}` } : { nextSyncToken: "s" }) } })).reverse(),
			gPage("big", { items: [gEvent("n0")], nextPageToken: "p1" }),
		]);
		for (let i = 0; i < 10; i++) await runCron(appEnv);
		expect(titles((await t.all()).events)).toHaveLength(pages);
	});
});
