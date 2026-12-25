import { describe, expect, it } from "vitest";
import { localDate, validTimeZone } from "../src/dates";

describe("dates", () => {
	it("reads the local date in a time zone", () => {
		const at = Date.UTC(2026, 11, 19, 23, 30);
		expect(localDate(at, "UTC")).toEqual({ y: 2026, m: 12, d: 19 });
		expect(localDate(at, "Asia/Tehran")).toEqual({ y: 2026, m: 12, d: 20 });
	});

	it("checks time zone names", () => {
		expect(validTimeZone("Europe/Berlin")).toBe(true);
		expect(validTimeZone("Mars/Base")).toBe(false);
		expect(validTimeZone("")).toBe(false);
		expect(validTimeZone(5)).toBe(false);
	});
});
