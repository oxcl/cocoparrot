import { describe, expect, it } from "vitest";
import fixtures from "../fixtures/calendar.json";
import { convert, daysInMonth, daysUntil, formatDate, fromDayNumber, isLeap, maxDaysInMonth, monthName, nextOccurrence, occurrenceIn, parseIso, toDayNumber, toIso, validMonthDay, type CalDate } from "../src";

const ymd = ([y, m, d]: number[]): CalDate => ({ y, m, d });

describe("the fixtures shared with Kotlin", () => {
	for (const a of fixtures.anchors) {
		it(`${a.name}: ${a.jalali.join("-")} is ${a.gregorian.join("-")}`, () => {
			expect(convert(ymd(a.jalali), "jalali", "gregorian")).toEqual(ymd(a.gregorian));
			expect(convert(ymd(a.gregorian), "gregorian", "jalali")).toEqual(ymd(a.jalali));
		});
	}

	it("knows which Jalali years are leap years", () => {
		for (const y of fixtures.leapJalali) expect(isLeap("jalali", y), `${y}`).toBe(true);
		for (const y of fixtures.commonJalali) expect(isLeap("jalali", y), `${y}`).toBe(false);
	});

	for (const c of fixtures.nextOccurrence) {
		it(`next ${c.d}/${c.m} (${c.calendar}) from ${c.today.join("-")}`, () => {
			const today = ymd(c.today);
			const o = nextOccurrence(c.calendar as "gregorian" | "jalali", c.m, c.d, today);
			expect(o.date).toEqual(ymd(c.date));
			expect(fromDayNumber("gregorian", o.dayNumber)).toEqual(ymd(c.gregorian));
			expect(daysUntil(today, o.dayNumber)).toBe(c.daysAway);
		});
	}
});

describe("conversion", () => {
	it("round-trips every day for two centuries", () => {
		const start = toDayNumber("gregorian", { y: 1950, m: 1, d: 1 });
		for (let n = start; n < start + 366 * 200; n++) {
			const j = fromDayNumber("jalali", n);
			expect(j.m >= 1 && j.m <= 12 && j.d >= 1 && j.d <= daysInMonth("jalali", j.y, j.m)).toBe(true);
			expect(toDayNumber("jalali", j)).toBe(n);
			expect(toDayNumber("gregorian", fromDayNumber("gregorian", n))).toBe(n);
		}
	});

	it("steps one day at a time through year ends", () => {
		expect(fromDayNumber("jalali", toDayNumber("jalali", { y: 1403, m: 12, d: 30 }) + 1)).toEqual({ y: 1404, m: 1, d: 1 });
		expect(fromDayNumber("jalali", toDayNumber("jalali", { y: 1404, m: 12, d: 29 }) + 1)).toEqual({ y: 1405, m: 1, d: 1 });
		expect(fromDayNumber("gregorian", toDayNumber("gregorian", { y: 2024, m: 2, d: 28 }) + 1)).toEqual({ y: 2024, m: 2, d: 29 });
		expect(fromDayNumber("gregorian", toDayNumber("gregorian", { y: 1900, m: 2, d: 28 }) + 1)).toEqual({ y: 1900, m: 3, d: 1 });
	});

	it("is the identity within one calendar", () => {
		expect(convert({ y: 2026, m: 12, d: 20 }, "gregorian", "gregorian")).toEqual({ y: 2026, m: 12, d: 20 });
	});

	it("handles years before 100", () => {
		expect(fromDayNumber("gregorian", toDayNumber("gregorian", { y: 50, m: 6, d: 1 }))).toEqual({ y: 50, m: 6, d: 1 });
	});
});

describe("months and validation", () => {
	it("has the right month lengths", () => {
		expect([1, 6, 7, 11].map((m) => daysInMonth("jalali", 1404, m))).toEqual([31, 31, 30, 30]);
		expect([daysInMonth("jalali", 1404, 12), daysInMonth("jalali", 1403, 12)]).toEqual([29, 30]);
		expect([daysInMonth("gregorian", 2026, 2), daysInMonth("gregorian", 2028, 2)]).toEqual([28, 29]);
	});

	it("accepts only dates that exist in some year", () => {
		expect(validMonthDay("jalali", 12, 30)).toBe(true);
		expect(validMonthDay("jalali", 12, 31)).toBe(false);
		expect(validMonthDay("jalali", 6, 31)).toBe(true);
		expect(validMonthDay("jalali", 7, 31)).toBe(false);
		expect(validMonthDay("gregorian", 2, 29)).toBe(true);
		expect(validMonthDay("gregorian", 2, 30)).toBe(false);
		expect(validMonthDay("gregorian", 13, 1)).toBe(false);
		expect(validMonthDay("gregorian", 1.5, 1)).toBe(false);
		expect(maxDaysInMonth("jalali", 12)).toBe(30);
	});

	it("moves a leap day to the month's last day in other years", () => {
		expect(occurrenceIn("gregorian", 2027, 2, 29)).toEqual({ y: 2027, m: 2, d: 28 });
		expect(occurrenceIn("gregorian", 2028, 2, 29)).toEqual({ y: 2028, m: 2, d: 29 });
		expect(occurrenceIn("jalali", 1404, 12, 30)).toEqual({ y: 1404, m: 12, d: 29 });
		expect(occurrenceIn("jalali", 1403, 12, 30)).toEqual({ y: 1403, m: 12, d: 30 });
	});
});

describe("text", () => {
	it("names months in both languages", () => {
		expect(monthName("jalali", 9)).toBe("Azar");
		expect(monthName("jalali", 1, "fa")).toBe("فروردین");
		expect(monthName("gregorian", 12)).toBe("December");
		expect(monthName("gregorian", 12, "fa")).toBe("دسامبر");
	});

	it("formats and parses", () => {
		expect(formatDate("jalali", { y: 1405, m: 9, d: 29 })).toBe("29 Azar 1405");
		expect(formatDate("gregorian", { y: 2026, m: 12, d: 20 }, { year: false })).toBe("20 December");
		expect(toIso({ y: 2026, m: 3, d: 4 })).toBe("2026-03-04");
		expect(parseIso("2026-03-04")).toEqual({ y: 2026, m: 3, d: 4 });
		expect(parseIso("2026-3-4")).toBeNull();
	});
});
