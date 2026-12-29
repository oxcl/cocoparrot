import { SELF } from "cloudflare:test";
import { exports } from "cloudflare:workers";
import { fakeApiKey } from "@coco/auth-sdk/testing";
import type { McpServiceMethods } from "@coco/worker-kit";
import { describe, expect, it } from "vitest";
import { appEnv, alert, BASE, byId, calendar, capturePushes, event, MALLORY, phone, pushToken, registerUnified, sync, userPool, v1 } from "./helpers";

const nextUser = userPool(385);
const service = exports.McpService as unknown as McpServiceMethods;
const ask = async (userId: number, method: string, params: object = {}): Promise<any> => service.answer(userId, { jsonrpc: "2.0", id: 1, method, params });

/** A user with a phone in Berlin; `use` calls a tool as Coco Assistant does: what it answered, or the text of its error. */
async function someone() {
	const userId = nextUser();
	const p = await phone(userId);
	await registerUnified(p.token, pushToken(`${userId}`), { installationId: `mcp-installation-${userId}`, name: "Phone", timeZone: "Europe/Berlin" });
	const use = async (name: string, args: object = {}): Promise<any> => {
		const { result } = await ask(userId, "tools/call", { name, arguments: args });
		const { text } = result.content[0];
		return result.isError ? text : JSON.parse(text);
	};
	return { ...p, userId, use };
}
const local = (time: number) => new Date(time).toLocaleString("sv-SE", { timeZone: "Europe/Berlin" }).slice(0, 16).replace(" ", "T");
const MINUTE = 60_000;

describe("the MCP server", () => {
	it("needs a key in the header at /mcp, and a user with the app over RPC", async () => {
		const post = (headers: Record<string, string>) =>
			SELF.fetch(`${BASE}/mcp`, { method: "POST", headers: { "content-type": "application/json", ...headers }, body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "ping" }) });
		const { token, userId } = await someone();
		expect((await post({})).status).toBe(401);
		expect((await post({ cookie: `coco_at=${token}` })).status).toBe(401);
		expect(await (await post({ authorization: `Bearer ${fakeApiKey(userId)}` })).json()).toEqual({ jsonrpc: "2.0", id: 1, result: {} });
		expect((await ask(MALLORY, "tools/list")).error.code).toBe(-32000);
	});

	it("says of every tool what it can do", async () => {
		const { userId } = await someone();
		const { result } = await ask(userId, "tools/list");
		expect(result.tools.map((t: any) => [t.name, t.annotations.readOnlyHint, t.annotations.destructiveHint])).toEqual([
			["list_events", true, false],
			["add_reminder", false, false],
			["add_event", false, false],
			["change_event", false, true],
			["complete_reminder", false, false],
			["delete_event", false, true],
		]);
	});
});

describe("reminders", () => {
	it("“in 2 hours” rings then, on the phone, which hears of it at once", async () => {
		const { userId, use, token, cursor } = await someone();
		await capturePushes(async (pushes) => {
			const before = Date.now();
			const made = await use("add_reminder", { title: "Turn off the stove", in_minutes: 120, alerts: [{ minutes_before: 0, style: "alarm" }] });
			const at = [before, Date.now()].map((t) => local(Math.ceil((t + 120 * MINUTE) / MINUTE) * MINUTE));
			expect(at).toContain(made.start);
			expect(made).toMatchObject({ kind: "reminder", title: "Turn off the stove", done: false, rings: [`${made.start} (alarm)`] });
			expect(made.warning).toBeUndefined();
			expect(pushes).toEqual([{ token: pushToken(`${userId}`), data: { kind: "sync", app: "calendar" } }]);
			const row = byId((await sync(token, { cursor })).events, made.id);
			expect(row).toMatchObject({ kind: "reminder", doneAt: null, start: made.start, end: made.start, timeZone: "Europe/Berlin", busy: false, alerts: [alert(0, "alarm")] });
		});
	});

	it("nags when nothing is said, and refuses a time that has passed", async () => {
		const { use } = await someone();
		const made = await use("add_reminder", { title: "Call mum", start: "2030-06-27T19:00" });
		expect(made).toMatchObject({ start: "2030-06-27T19:00", alerts: [{ minutes_before: 0, style: "nag" }], rings: ["2030-06-27T19:00 (nag)"] });
		expect(await use("add_reminder", { title: "Call mum", start: "2020-06-27T19:00" })).toContain("already passed");
		expect(await use("add_reminder", { title: "Call mum" })).toContain("Say when");
		expect(await use("add_reminder", { title: "Call mum", in_minutes: 0 })).toContain("in_minutes");
		expect(await use("add_reminder", { title: " ", in_minutes: 5 })).toContain("title");
	});

	it("is done, to be done again, and moved", async () => {
		const { use } = await someone();
		const { id } = await use("add_reminder", { title: "Bins", in_minutes: 30 });
		expect(await use("complete_reminder", { id })).toMatchObject({ done: true, rings: [] });
		expect(await use("complete_reminder", { id, done: false })).toMatchObject({ done: false, rings: [expect.stringContaining("(nag)")] });
		await use("complete_reminder", { id });
		// Later again: then it isn't done.
		expect(await use("change_event", { id, start: "2030-01-05T08:00" })).toMatchObject({ done: false, start: "2030-01-05T08:00", rings: ["2030-01-05T08:00 (nag)"] });
	});

	it("that repeats is done one time at a time", async () => {
		const { use } = await someone();
		const { id } = await use("add_reminder", { title: "Vitamins", start: "2030-01-01T09:00", repeat: "FREQ=DAILY" });
		expect(await use("complete_reminder", { id })).toContain("occurrence");
		await use("complete_reminder", { id, occurrence: "2030-01-02T09:00" });
		const { events } = await use("list_events", { from: "2030-01-01", to: "2030-01-03" });
		expect(events.map((e: any) => [e.occurrence, e.done])).toEqual([["2030-01-01T09:00", false], ["2030-01-02T09:00", true], ["2030-01-03T09:00", false]]);
		// The row of one that was done names itself.
		expect(await use("complete_reminder", { id: events[1].id, done: false })).toMatchObject({ done: false, start: "2030-01-02T09:00" });
	});
});

describe("events", () => {
	it("has the alerts that were asked for, and says when it is too late for one", async () => {
		const { use } = await someone();
		const alerts = [{ minutes_before: 120, style: "nag" }, { minutes_before: 15, style: "notification" }];
		const far = await use("add_event", { title: "Meeting", start: "2030-06-27T19:00", alerts });
		expect(far).toMatchObject({ kind: "event", end: "2030-06-27T20:00", rings: ["2030-06-27T17:00 (nag)", "2030-06-27T18:45 (notification)"] });

		const soon = local(Date.now() + 60 * MINUTE);
		const near = await use("add_event", { title: "Meeting", start: soon, alerts });
		expect(near.rings).toHaveLength(1);
		expect(near.warning).toContain("Too late to ring at");
		const passed = await use("add_event", { title: "Yesterday", start: local(Date.now() - 1440 * MINUTE), alerts });
		expect(passed).toMatchObject({ rings: [], warning: expect.stringContaining("won't ring") });
	});

	it("on whole days ends on its last day and rings at a time of day", async () => {
		const { use } = await someone();
		const trip = await use("add_event", { title: "Trip", all_day: true, start: "2030-03-30", end: "2030-04-01", alerts: [{ days_before: 1, time: "18:00", style: "nag" }, { days_before: 0, style: "notification" }] });
		expect(trip).toMatchObject({ all_day: true, start: "2030-03-30", end: "2030-04-01", rings: ["2030-03-29T18:00 (nag)", "2030-03-30T09:00 (notification)"] });
		expect(trip.alerts).toEqual([{ days_before: 1, time: "18:00", style: "nag" }, { days_before: 0, time: "09:00", style: "notification" }]);
		expect(await use("add_event", { title: "Trip", all_day: true, start: "2030-03-30T10:00" })).toContain("date like");
		expect(await use("change_event", { id: trip.id, all_day: false })).toContain("start and end");
		expect(await use("change_event", { id: trip.id, all_day: false, start: "2030-03-30T10:00", end: "2030-03-30T12:00" })).toMatchObject({ start: "2030-03-30T10:00", end: "2030-03-30T12:00" });
	});

	it("shows and takes times on the user's clock, whatever zone an event is in", async () => {
		const { use, token } = await someone();
		const made = await use("add_event", { title: "Call with Tehran", start: "2030-01-10T18:00", time_zone: "Asia/Tehran" });
		expect(made).toMatchObject({ start: "2030-01-10T15:30", end: "2030-01-10T16:30" });
		expect(await use("change_event", { id: made.id, start: "2030-01-10T16:00" })).toMatchObject({ start: "2030-01-10T16:00", end: "2030-01-10T17:00" });
		expect((await v1(token, `/events/${made.id}`)).data).toMatchObject({ start: "2030-01-10T18:30", timeZone: "Asia/Tehran" });
	});

	it("changes and deletes what was named of a repeating one, and nothing by guess", async () => {
		const { use } = await someone();
		const { id } = await use("add_event", { title: "Gym", start: "2030-01-07T18:00", repeat: "FREQ=WEEKLY;BYDAY=MO" });
		expect(await use("change_event", { id, title: "Swim" })).toContain("repeats");
		expect(await use("change_event", { id, scope: "all", start: "2030-01-07T19:00" })).toContain("occurrence");
		expect(await use("delete_event", { id })).toContain("repeats");
		await use("change_event", { id, occurrence: "2030-01-14T18:00", start: "2030-01-14T20:00" });
		await use("change_event", { id, scope: "all", title: "Swim" });
		await use("delete_event", { id, occurrence: "2030-01-21T18:00" });
		await use("delete_event", { id, occurrence: "2030-02-04T18:00", scope: "following" });
		const left = async () => (await use("list_events", { from: "2030-01-01", to: "2030-03-01" })).events.map((e: any) => [e.title, e.start]);
		expect(await left()).toEqual([["Swim", "2030-01-07T18:00"], ["Gym", "2030-01-14T20:00"], ["Swim", "2030-01-28T18:00"]]);
		expect(await use("delete_event", { id, scope: "all" })).toEqual({ deleted: "Swim", scope: "all" });
		expect(await left()).toEqual([]);
	});

	it("of someone else's calendar only take alerts", async () => {
		const { use, userId } = await someone();
		const at = Date.now();
		await appEnv.DB.batch([
			appEnv.DB.prepare("INSERT INTO calendar_calendars (user_id, id, name, color, kind, visible, is_default, alerts, all_day_alerts, position, updated_at, deleted, rev) VALUES (?, 'google-calendar', 'Google', '#0b8043', 'external', 1, 0, '[]', '[]', 1, ?, 0, 1)").bind(userId, at),
			appEnv.DB.prepare(
				`INSERT INTO calendar_events (user_id, id, calendar_id, uid, title, location, notes, url, all_day, starts, ends, time_zone, exdates, status, busy, attendees, sequence, start_at, end_at, created_at, updated_at, deleted, rev)
				 VALUES (?1, 'google-event-1', 'google-calendar', 'u1', 'Standup', '', '', '', 0, '2030-01-07T10:00', '2030-01-07T10:15', 'Europe/Berlin', '[]', 'confirmed', 1, '[]', 0, ?2, ?2, ?3, ?3, 0, 1)`,
			).bind(userId, Date.parse("2030-01-07T09:00Z"), at),
		]);
		expect((await use("list_events", { from: "2030-01-07", to: "2030-01-07" })).events).toMatchObject([{ id: "google-event-1", read_only: true, alerts: [] }]);
		expect(await use("change_event", { id: "google-event-1", title: "x" })).toContain("only its alerts");
		expect(await use("delete_event", { id: "google-event-1" })).toContain("read only");
		expect(await use("change_event", { id: "google-event-1", alerts: [{ minutes_before: 5, style: "alarm" }] })).toMatchObject({ title: "Standup", rings: ["2030-01-07T09:55 (alarm)"] });
	});

	it("are found by their words, a year ahead, with the calendars there are", async () => {
		const { use, token, calendarId } = await someone();
		const hidden = calendar({ name: "Old", visible: false });
		await sync(token, { calendars: [hidden] });
		await use("add_event", { title: "Dentist", start: local(Date.now() + 100 * 1440 * MINUTE) });
		expect((await use("list_events", { search: "dent" })).events).toMatchObject([{ title: "Dentist" }]);
		const week = await use("list_events");
		expect(week).toMatchObject({ time_zone: "Europe/Berlin", now: expect.stringMatching(/^\d{4}-\d\d-\d\dT\d\d:\d\d$/), events: [] });
		expect(week.calendars).toMatchObject([{ id: calendarId, default: true }, { name: "Old", hidden: true }]);
		expect((await use("add_event", { title: "x", start: "2030-01-01T10:00", calendar_id: hidden.id })).warning).toContain("hidden");
		expect(await use("list_events", { from: "tomorrow" })).toContain("date like");
	});
});

it("warns when there is no phone that could ring", async () => {
	const userId = nextUser();
	const { result } = await ask(userId, "tools/call", { name: "add_reminder", arguments: { title: "x", in_minutes: 5 } });
	expect(JSON.parse(result.content[0].text).warning).toContain("No phone");
});

it("a reminder over the API is one moment, with alerts of its own, and never an event that is done", async () => {
	const { token, calendarId } = await phone(nextUser());
	const reminder = event(calendarId, { kind: "reminder", alerts: null });
	const plain = event(calendarId, { doneAt: 5 });
	const day = event(calendarId, { kind: "reminder", allDay: true, start: "2026-12-24", end: "2026-12-25" });
	const daily = event(calendarId, { kind: "reminder", rrule: "FREQ=DAILY", doneAt: 5 });
	const got = await sync(token, { events: [reminder, plain, day, daily] });
	expect(got.rejected.map((r: any) => r.id)).toEqual([plain.id, day.id, daily.id]);
	expect(byId(got.events, reminder.id)).toMatchObject({ kind: "reminder", start: reminder.start, end: reminder.start, alerts: [alert(0, "nag")] });
	expect((await v1(token, `/events/${reminder.id}`, { method: "PUT", body: { doneAt: 1234, kind: "event" } })).data).toMatchObject({ kind: "reminder", doneAt: 1234 });
});
