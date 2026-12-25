import { describe, expect, it } from "vitest";
import fixtures from "../fixtures/schedule.json";
import { endOfLocalDay, localDateTime, missedWithoutRecord, nextDose, occurrences, parseSchedule, zonedToEpoch, type DoseRecord, type Schedule, type Timed } from "../src/schedule";

const ms = (iso: string) => Date.parse(iso);

type Case = (typeof fixtures)["cases"][number];

function timed(c: Case): Timed {
	const s = c.pill.schedule as Record<string, unknown>;
	const schedule = (s.type === "interval" ? { ...s, first: ms(s.first as string) } : s) as Schedule;
	return { schedule, startAt: ms(c.pill.startAt), archivedAt: c.pill.archivedAt ? ms(c.pill.archivedAt) : null, missedAfterMin: c.pill.missedAfterMin };
}

describe("schedule fixtures (shared with the Kotlin port)", () => {
	for (const c of fixtures.cases) {
		it(c.name, () => {
			const records = new Map<number, DoseRecord>(c.records.map((r) => [ms(r.dueAt), { dueAt: ms(r.dueAt), status: r.status as DoseRecord["status"], at: ms(r.at) }]));
			const got = occurrences(timed(c), records, c.tz, ms(c.now), ms(c.from), ms(c.until)).map((o) => ({ dueAt: o.dueAt, state: o.state }));
			expect(got.map((o) => `${new Date(o.dueAt).toISOString()} ${o.state}`)).toEqual(c.expect.map((e) => `${new Date(ms(e.dueAt)).toISOString()} ${e.state}`));
		});
	}
});

describe("time zones", () => {
	it("turns a wall clock into an instant and back", () => {
		expect(zonedToEpoch(2026, 12, 20, 8, 0, "Europe/Berlin")).toBe(ms("2026-12-20T07:00:00Z"));
		expect(zonedToEpoch(2026, 7, 1, 8, 0, "Europe/Berlin")).toBe(ms("2026-07-01T06:00:00Z"));
		expect(zonedToEpoch(2026, 12, 20, 8, 0, "Asia/Kolkata")).toBe(ms("2026-12-20T02:30:00Z"));
		expect(localDateTime(ms("2026-12-20T23:30:00Z"), "Europe/Berlin")).toEqual({ date: "2026-12-21", minutes: 30 });
		expect(endOfLocalDay(ms("2026-12-20T12:00:00Z"), "Europe/Berlin")).toBe(ms("2026-12-20T22:59:59.999Z"));
	});

	it("takes the earlier time when a wall clock shows a time twice", () => {
		// 2026-10-25 02:30 happens at 00:30Z (summer time) and 01:30Z (winter time) in Berlin.
		expect(zonedToEpoch(2026, 10, 25, 2, 30, "Europe/Berlin")).toBe(ms("2026-10-25T00:30:00Z"));
	});

	it("moves a time the clock skips forward by the jump", () => {
		// 2027-03-28 02:30 doesn't exist in Berlin: the clock jumps from 02:00 to 03:00, so it is 03:30 (01:30Z).
		expect(zonedToEpoch(2027, 3, 28, 2, 30, "Europe/Berlin")).toBe(ms("2027-03-28T01:30:00Z"));
	});
});

describe("helpers", () => {
	it("lists the doses that are missed without a record", () => {
		const s: Timed = { schedule: { type: "calendar", every: 1, unit: "day", times: ["08:00"], start: "2026-12-20" }, startAt: 0, archivedAt: null, missedAfterMin: 60 };
		const occ = occurrences(s, new Map(), "UTC", ms("2026-12-22T12:00:00Z"), ms("2026-12-20T00:00:00Z"), ms("2026-12-22T12:00:00Z"));
		expect(missedWithoutRecord(occ)).toEqual([ms("2026-12-20T08:00:00Z"), ms("2026-12-21T08:00:00Z"), ms("2026-12-22T08:00:00Z")]);
	});

	it("finds the next dose: the one due now, else the next to come", () => {
		const s: Timed = { schedule: { type: "calendar", every: 1, unit: "month", times: ["09:00"], start: "2026-01-15" }, startAt: ms("2026-01-01T00:00:00Z"), archivedAt: null, missedAfterMin: 120 };
		expect(nextDose(s, new Map(), "UTC", ms("2026-12-20T00:00:00Z"))).toMatchObject({ dueAt: ms("2027-01-15T09:00:00Z"), state: "upcoming" });
		expect(nextDose(s, new Map(), "UTC", ms("2026-12-15T09:30:00Z"))).toMatchObject({ dueAt: ms("2026-12-15T09:00:00Z"), state: "due", windowEnd: ms("2026-12-15T11:00:00Z") });
		expect(nextDose({ ...s, archivedAt: ms("2026-06-01T00:00:00Z") }, new Map(), "UTC", ms("2026-12-20T00:00:00Z"))).toBeNull();
	});
});

describe("parseSchedule", () => {
	it("accepts both kinds and sorts the times", () => {
		expect(parseSchedule({ type: "calendar", every: 2, unit: "week", times: ["20:00", "08:00", "08:00"], start: "2026-12-20" })).toEqual({ type: "calendar", every: 2, unit: "week", times: ["08:00", "20:00"], start: "2026-12-20" });
		expect(parseSchedule({ type: "interval", everyMinutes: 480, from: "taken", first: 1 })).toEqual({ type: "interval", everyMinutes: 480, from: "taken", first: 1 });
	});

	it("says what is wrong", () => {
		for (const bad of [
			null,
			{ type: "daily" },
			{ type: "calendar", every: 0, unit: "day", times: ["08:00"], start: "2026-12-20" },
			{ type: "calendar", every: 1, unit: "year", times: ["08:00"], start: "2026-12-20" },
			{ type: "calendar", every: 1, unit: "day", times: [], start: "2026-12-20" },
			{ type: "calendar", every: 1, unit: "day", times: ["8:00"], start: "2026-12-20" },
			{ type: "calendar", every: 1, unit: "day", times: ["25:00"], start: "2026-12-20" },
			{ type: "calendar", every: 1, unit: "day", times: ["08:00"], start: "2026-02-30" },
			{ type: "interval", everyMinutes: 1, from: "taken", first: 1 },
			{ type: "interval", everyMinutes: 60, from: "never", first: 1 },
			{ type: "interval", everyMinutes: 60, from: "clock", first: -1 },
		]) {
			expect(typeof parseSchedule(bad), JSON.stringify(bad)).toBe("string");
		}
	});
});
