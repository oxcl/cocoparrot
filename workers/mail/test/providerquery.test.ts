// The filters in each provider's own search language.
import { dateRange, parse } from "@coco/items";
import { describe, expect, it } from "vitest";
import { gmailQuery, graphSearch, imapCriteria, imapFoldersFor } from "../src/providerquery";

const read = (raw: string, tz = "UTC") => {
	const q = parse(raw, [], { fold: false });
	return [q, dateRange(q, tz)] as const;
};

describe("provider queries", () => {
	it("Gmail: every filter, dates as epoch seconds", () => {
		expect(gmailQuery(...read('flight "boarding pass" from:ann with:"Bo Li" is:unread is:received after:2026-03-01 before:2026-04-01'))).toBe(
			`flight "boarding pass" from:ann {from:"Bo Li" to:"Bo Li"} is:unread -in:sent -in:draft after:${Date.UTC(2026, 2, 1) / 1000 - 1} before:${Date.UTC(2026, 3, 1) / 1000}`,
		);
		expect(gmailQuery(...read("is:sent"))).toBe("in:sent");
	});

	it("Graph: KQL with words, $filter with filters only", () => {
		expect(graphSearch(...read("flight with:ann@x.test after:2026-03-01 before:2026-04-01"))).toEqual({
			path: "/me/messages",
			params: { $search: '"flight AND participants:ann@x.test AND received>=2026-03-01 AND received<=2026-04-01"' },
		});
		expect(graphSearch(...read("is:sent x")).path).toBe("/me/mailFolders/sentitems/messages");
		expect(graphSearch(...read("after:2026-03-01 is:unread"))).toEqual({
			path: "/me/messages",
			params: { $filter: "receivedDateTime ge 2026-03-01T00:00:00.000Z and isRead eq false", $orderby: "receivedDateTime desc" },
		});
		expect(graphSearch(...read("is:received")).params.$filter).toBe("receivedDateTime ge 1970-01-01T00:00:00.000Z");
		// an account alone (its filter isn't the provider's): the newest
		expect(graphSearch(...read("in:work")).params.$orderby).toBe("receivedDateTime desc");
	});

	it("IMAP: whole days, widened, and the folders by direction", () => {
		expect(imapCriteria(...read("x with:ann after:2026-03-01 before:2026-04-01"))).toBe('TEXT "x" OR FROM "ann" TO "ann" SINCE 28-Feb-2026 BEFORE 2-Apr-2026');
		expect(imapCriteria(...read("is:sent"))).toBe("ALL");
		expect(imapCriteria(...read("is:received"))).toBe("ALL");
		expect(imapCriteria(...read("in:work"))).toBe("ALL");
		expect(imapFoldersFor(read("is:sent")[0])).toEqual(["SENT"]);
		expect(imapFoldersFor(read("is:received")[0])).toEqual(["INBOX", "ARCHIVE"]);
		expect(imapFoldersFor(read("x")[0])).toEqual(["INBOX", "ARCHIVE", "SENT"]);
	});
});
