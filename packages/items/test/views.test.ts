import { describe, expect, it } from "vitest";
import { group, sidebar, view } from "../src";

describe("sidebar builders", () => {
	it("build the GET /views answer", () => {
		expect(sidebar([group("g", "", [view("inbox", "Inbox", 3), view("all", "All"), view("t", "T", 0, { tier: true })])], { tiers: [] })).toEqual({
			tiers: [],
			groups: [{ id: "g", name: "", views: [{ id: "inbox", name: "Inbox", unread: 3 }, { id: "all", name: "All", unread: null }, { id: "t", name: "T", unread: 0, tier: true }] }],
		});
	});
});
