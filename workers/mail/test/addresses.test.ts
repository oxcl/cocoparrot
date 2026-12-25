import { describe, expect, it } from "vitest";
import { headerAddresses, parseAddresses, recipients, replyTo, showAddresses } from "../src/addresses";
import { referencesOf } from "../src/mime";

describe("addresses", () => {
	it("reads what fields really hold", () => {
		expect(parseAddresses('"Doe, Jane" <jane@x.org>, bob@x.org; Ann (work, mostly) <ann@x.org>,,')).toEqual([
			{ name: "Doe, Jane", address: "jane@x.org" }, { name: "", address: "bob@x.org" }, { name: "Ann (work, mostly)", address: "ann@x.org" },
		]);
		expect(parseAddresses('"The \\"Boss\\"" <b@x.org>')).toEqual([{ name: 'The "Boss"', address: "b@x.org" }]);
		expect(parseAddresses('"real@bank.com" <evil@x.org>')).toEqual([{ name: "real@bank.com", address: "evil@x.org" }]);
		expect(parseAddresses(undefined)).toEqual([]);
	});
	it("writes them so that they are read the same", () => {
		const list = [{ name: "Doe, Jane", address: "jane@x.org" }, { name: 'A "B" C', address: "b@x.org" }, { name: "سارا", address: "s@x.org" }];
		expect(parseAddresses(showAddresses(list))).toEqual(list);
	});
	it("encodes names in a header, never addresses, and lets no line through", () => {
		expect(headerAddresses("Zoë <z@x.org>, Bob <b@x.org>")).toBe("=?UTF-8?B?Wm/Dqw==?= <z@x.org>,\r\n Bob <b@x.org>");
		expect(headerAddresses("Bob <b@x.org>\r\nBcc: evil@x.org")).not.toMatch(/\nBcc/);
	});
	it("names the one that is no address", () => {
		expect(() => recipients({ to: "a@x.org, bob" })).toThrow('"bob" is not an email address');
		expect(() => recipients({ to: " " })).toThrow("no recipient");
		expect(recipients({ bcc: "a@x.org" }).bcc).toHaveLength(1);
	});
});

describe("who an answer goes to", () => {
	const own = "me@x.org", mine = [own, "own.test", "other@y.org"];
	const reply = (m: Parameters<typeof replyTo>[0]) => replyTo(m, own, mine);
	it("the sender, or where the sender asks for answers", () => {
		expect(reply({ from: "Ann <ann@a.org>", to: own })).toEqual({ to: "Ann <ann@a.org>", all: null });
		expect(reply({ from: "Shop <noreply@a.org>", replyTo: "help@a.org", to: own })).toEqual({ to: "help@a.org", all: null });
	});
	it("everyone else too, but not oneself or anyone twice", () => {
		expect(reply({ from: "ann@a.org", to: `${own}, Bob <bob@a.org>, any@own.test`, cc: "ANN@a.org, other@y.org, cy@a.org" })).toEqual({ to: "ann@a.org", all: { to: "ann@a.org", cc: "Bob <bob@a.org>, cy@a.org" } });
	});
	it("whom one wrote to, for one's own mail; and oneself for a mail from one's other account", () => {
		expect(reply({ from: own, to: "ann@a.org, bob@a.org" })).toEqual({ to: "ann@a.org, bob@a.org", all: { to: "ann@a.org, bob@a.org", cc: "" } });
		expect(reply({ from: "other@y.org", to: own })).toEqual({ to: "other@y.org", all: null });
	});
	it("names the mails before it, the first one always", () => {
		expect(referencesOf({ references: "<1> <2>", inReplyTo: "<3>" })).toBe("<1> <2> <3>");
		expect(referencesOf({ references: "<1> <2>", inReplyTo: "<2>" })).toBe("<1> <2>");
		const many = Array.from({ length: 30 }, (_, i) => `<${i}>`).join(" ");
		expect(referencesOf({ references: many, inReplyTo: "<x>" }).split(" ")).toMatchObject({ 0: "<0>", length: 12, 11: "<x>" });
	});
});
