import { describe, expect, it } from "vitest";
import fixtures from "../fixtures/recurrence.json";
import {
	dayOf,
	describeRule,
	epochToZoned,
	expand,
	formatRule,
	fromDayNumber,
	isOccurrence,
	isTimeZone,
	localRule,
	newRule,
	occurrences,
	parseRule,
	rulePresets,
	ruleProblem,
	splitRule,
	toIso,
	transitions,
	zonedToEpoch,
} from "../src";

const iso = (day: number) => toIso(fromDayNumber("gregorian", day));
const at = (s: string) => Date.parse(s);
const utc = (ms: number) => `${epochToZoned(ms, "UTC")}Z`;

describe("the fixtures shared with Kotlin", () => {
	for (const c of fixtures.expand as { name: string; rrule: string; start: string; from: string; to: string; limit?: number; dates: string[] }[]) {
		it(`expand: ${c.name}`, () => {
			expect([...expand(parseRule(c.rrule)!, c.start, dayOf(c.from), dayOf(c.to), c.limit)].map(iso)).toEqual(c.dates);
		});
	}

	it("writes rules one way", () => {
		for (const c of fixtures.format) {
			expect(formatRule(parseRule(c.in)!), c.in).toBe(c.out);
			expect(formatRule(parseRule(c.out)!), c.out).toBe(c.out);
		}
	});

	it("says why a rule is not supported", () => {
		for (const c of fixtures.unsupported) {
			expect(parseRule(c.rrule), c.rrule).toBeNull();
			expect(ruleProblem(c.rrule), c.rrule).toBe(c.why);
		}
		expect(ruleProblem("FREQ=DAILY")).toBeNull();
	});

	it("describes rules", () => {
		for (const c of fixtures.describe) expect(describeRule(parseRule(c.rrule)!, c.start ?? undefined), c.rrule).toBe(c.text);
	});

	for (const c of fixtures.zones) {
		it(`${c.local} in ${c.zone}`, () => {
			expect(utc(zonedToEpoch(c.local, c.zone))).toBe(c.epoch);
			expect(epochToZoned(at(c.epoch), c.zone)).toBe(c.back);
		});
	}

	for (const c of fixtures.occurrences) {
		it(`occurrences: ${c.name}`, () => {
			const got = occurrences(c.event, c.replacing, at(c.from), c.to === null ? Infinity : at(c.to), c.allDayZone, (c as { limit?: number }).limit);
			expect(
				got.map((o) => ({ start: o.start, startAt: utc(o.startAt), endAt: utc(o.endAt), ...(o.replacing && { replacing: (c.replacing as unknown[]).indexOf(o.replacing) }) })),
			).toEqual(c.expect);
		});
	}

	it("offers presets", () => {
		for (const c of fixtures.presets) expect(rulePresets(c.start), c.start).toEqual(c.presets);
	});

	for (const c of fixtures.split) {
		it(`split: ${c.name}`, () => {
			expect(splitRule(c.event, c.at)).toEqual(c.before === null ? null : { before: c.before, after: c.after });
		});
	}
});

describe("rules", () => {
	it("every preset has its start as an occurrence", () => {
		for (let day = dayOf("2024-01-01"); day < dayOf("2029-01-01"); day++) {
			for (const p of rulePresets(iso(day))) {
				const two = [...expand(parseRule(p.rrule)!, iso(day - 1), day, day + 1)];
				expect(two, `${iso(day)} ${p.rrule}`).toEqual([day]);
			}
		}
	});

	it("gives the same days through any window as from the start", () => {
		for (const c of fixtures.expand) {
			const rule = parseRule(c.rrule)!;
			const first = dayOf(c.start);
			const all = [...expand(rule, c.start, first, first + 5000)];
			for (const [from, to] of [[first + 1, first + 40], [first + 777, first + 1600], [first + 4000, first + 5000]])
				expect([...expand(rule, c.start, from, to)], c.name).toEqual(all.filter((d) => d >= from && d < to));
		}
	});

	it("ends by itself when nothing ever matches, and is lazy when there is no end", () => {
		for (const r of ["FREQ=DAILY;BYMONTH=2;BYMONTHDAY=30", "FREQ=MONTHLY;BYMONTH=2;BYMONTHDAY=30", "FREQ=YEARLY;BYMONTH=1;BYDAY=6MO", "FREQ=WEEKLY;BYSETPOS=9", "FREQ=DAILY;COUNT=5;BYMONTH=2;BYMONTHDAY=30"])
			expect([...expand(parseRule(r)!, "2026-01-01", dayOf("2026-01-02"))], r).toEqual([]);
		expect(expand(newRule("DAILY"), "2026-01-01").next().value).toBe(dayOf("2026-01-01"));
		expect([...expand(newRule("DAILY"), "2026-01-01", Infinity)]).toEqual([]);
		expect([...expand(newRule("YEARLY", { interval: 100 }), "2026-01-01")].length).toBe(80); // up to the year 9999
	});

	it("turns a UTC end into local time", () => {
		const rule = parseRule("FREQ=DAILY;UNTIL=20270503T220000Z")!;
		expect(localRule(rule, "Europe/Berlin").until).toBe("2027-05-04T00:00");
		expect(localRule(rule, null).until).toBe("2027-05-03");
	});

	it("knows its occurrences", () => {
		const event = { start: "2026-12-07T10:00", end: "2026-12-07T11:00", allDay: false, timeZone: "Europe/Berlin", rrule: "FREQ=WEEKLY", exdates: [] };
		expect(isOccurrence(event, "2030-12-02T10:00")).toBe(true);
		expect(isOccurrence(event, "2030-12-03T10:00")).toBe(false);
		expect(isOccurrence(event, "2030-12-02")).toBe(false);
		expect(isOccurrence({ ...event, rrule: null }, "2026-12-07T10:00")).toBe(true);
	});
});

describe("zones", () => {
	it("knows names", () => {
		expect(["Europe/Berlin", "UTC", "Asia/Tehran", "", "Mars/Olympus", "+03:30", "x".repeat(100)].map((z) => isTimeZone(z))).toEqual([true, true, true, false, false, false, false]);
	});

	it("comes back to the same moment, every 7 hours for two years", () => {
		for (const zone of ["Europe/Berlin", "America/New_York", "Asia/Tehran", "Africa/Casablanca", "Australia/Lord_Howe"]) {
			const twice = transitions(zone, at("2025-12-01T00:00Z"), at("2028-02-01T00:00Z")).filter((t) => t.after < t.before);
			for (let t = at("2026-01-01T00:00Z"); t < at("2028-01-01T00:00Z"); t += 7 * 3_600_000) {
				const again = zonedToEpoch(epochToZoned(t, zone), zone);
				const second = twice.find((x) => t >= x.at && t < x.at + x.before - x.after);
				expect(again, `${zone} ${utc(t)}`).toBe(second ? t - (second.before - second.after) : t);
			}
		}
	});

	it("finds the changes", () => {
		expect(transitions("Europe/Berlin", at("2027-01-01T00:00Z"), at("2028-01-01T00:00Z")).map((t) => utc(t.at))).toEqual(["2027-03-28T01:00Z", "2027-10-31T01:00Z"]);
		expect(transitions("Asia/Tehran", at("2027-01-01T00:00Z"), at("2028-01-01T00:00Z"))).toEqual([]);
	});
});
