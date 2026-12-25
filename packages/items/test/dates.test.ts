import { describe, expect, it } from "vitest";
import { dateRange, dayStart, formatQuery, highlights, isTimeZone, normalize, parse } from "../src";
import queryCases from "../fixtures/query.json";

const iso = (ms: number) => new Date(ms).toISOString();

describe("days of after: and before:", () => {
	it("start where the person's time zone starts them", () => {
		expect(iso(dayStart("2026-03-01", "UTC"))).toBe("2026-03-01T00:00:00.000Z");
		expect(iso(dayStart("2026-03-01", "Asia/Tehran"))).toBe("2026-02-28T20:30:00.000Z");
		expect(iso(dayStart("2026-07-01", "America/New_York"))).toBe("2026-07-01T04:00:00.000Z");
		expect(iso(dayStart("2026-03-29", "Europe/Berlin"))).toBe("2026-03-28T23:00:00.000Z"); // the day clocks change
		expect(iso(dayStart("2026-03-30", "Europe/Berlin"))).toBe("2026-03-29T22:00:00.000Z");
		expect(iso(dayStart("2026-01-01", "Pacific/Kiritimati"))).toBe("2025-12-31T10:00:00.000Z");
	});

	it("a day whose midnight is skipped starts at the jump", () => {
		// Santiago springs forward at 00:00 on the first Sunday of September.
		expect(iso(dayStart("2026-09-06", "America/Santiago"))).toBe("2026-09-06T04:00:00.000Z");
	});

	it("a range is from the start of after up to the start of before", () => {
		expect(dateRange(parse("after:2026-01-02 before:2026-01-03"), "UTC")).toEqual({ from: Date.UTC(2026, 0, 2), to: Date.UTC(2026, 0, 3) });
		expect(dateRange(parse("x"), "UTC")).toEqual({ from: null, to: null });
	});

	it("knows time zones", () => {
		expect(isTimeZone("Europe/Berlin")).toBe(true);
		expect(isTimeZone("UTC")).toBe(true);
		for (const bad of ["", "Mars/Base", "Europe/Berlin; DROP", "x".repeat(200)]) expect(isTimeZone(bad), bad).toBe(false);
	});
});

describe("formatQuery", () => {
	it("parses back to the same query", () => {
		for (const c of queryCases.cases) {
			const extraKeys = "extraKeys" in c ? (c.extraKeys as string[]) : [];
			const q = parse(c.input, extraKeys);
			expect(parse(formatQuery(q), extraKeys), c.input).toEqual(q);
		}
	});
});

describe("highlights", () => {
	it("maps folded matches back to the original text, in UTF-16 units", () => {
		expect(highlights("Café café", [normalize("CAFE")])).toEqual([[0, 4], [5, 9]]);
		expect(highlights("Cafe\u0301 bar", ["cafe"])).toEqual([[0, 4]]);
		expect(highlights("😀 ﬁsh می‌خواهم", ["fish", "میخواهم"])).toEqual([[3, 6], [7, 15]]);
		expect(highlights("abcd", ["abc", "bcd"])).toEqual([[0, 4]]);
		expect(highlights("abc", ["x", ""])).toEqual([]);
	});
});
