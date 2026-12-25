import { parse } from "@coco/items";
import { describe, expect, it } from "vitest";
import { dateLabel, filterParams, Highlighted, NO_FILTERS, readFilters, today, wireQuery } from "../src";

const now = { y: 2026, m: 10, d: 5 };
const read = (s: string) => readFilters(new URLSearchParams(s));

describe("search filters", () => {
	it("keeps only usable parameters", () => {
		expect(read("date=never&is=both&unread=0")).toEqual(NO_FILTERS);
		expect(read("date=custom&from=2026-02-30")).toEqual(NO_FILTERS);
		expect(read("date=custom&from=2026-10-05&until=2026-10-01")).toMatchObject({ from: "2026-10-01", until: "2026-10-05" });
		expect(filterParams(read("date=7d&with=+Sara+&unread=1"))).toEqual({ date: "7d", with: "Sara", unread: "1" });
	});

	it("takes Shamsi days, ending a month that is too short on its last day", () => {
		expect(read("date=custom&cal=jalali&sy=1405&sm=7&sd=9")).toMatchObject({ from: "2026-10-01", until: "" });
		expect(read("date=custom&cal=jalali&ey=1404&em=12&ed=31").until).toBe(read("date=custom&cal=jalali&ey=1404&em=12&ed=29").until);
	});

	it("combines the words and the chips into the wire query", () => {
		const q = wireQuery(" flight from:bank ", read("date=7d&with=Sara Lee&is=received&unread=1"), now);
		expect(q).toBe('flight from:bank with:"Sara Lee" is:unread is:received after:2026-09-29');
		expect(parse(q)).toMatchObject({ terms: ["flight"], with: ["sara lee"], received: true, after: "2026-09-29" });
		expect(wireQuery("", read("date=custom&from=2026-10-01&until=2026-10-31"), now)).toBe("after:2026-10-01 before:2026-11-01");
		expect(wireQuery("", read("date=year"), now)).toBe("after:2026-01-01");
	});

	it("counts today in the person's zone", () => {
		const at = new Date("2026-10-05T22:30:00Z");
		expect(today("UTC", at)).toEqual(now);
		expect(today("Asia/Tehran", at)).toEqual({ ...now, d: 6 });
	});

	it("says a range in both calendars", () => {
		expect(dateLabel(read("date=custom&from=2026-10-01&until=2026-10-05"))).toBe("1 – 5 October 2026 · 9 – 13 Mehr 1405");
		expect(dateLabel(read("date=custom&from=2026-10-01"))).toBe("From 1 October 2026 · 9 Mehr 1405");
		expect(dateLabel(read("date=30d"))).toBe("Last 30 days");
	});

	it("marks only ranges that fit the preview", () => {
		expect(String(<Highlighted text="a <b> c" ranges={[[2, 5], [3, 4], [6, 99]]} />)).toBe("a <mark>&lt;b&gt;</mark> c");
	});
});
