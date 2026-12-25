// The web app's invitation card (public/invite.js): when it is, which buttons there are, that nothing in it is markup, and what a tap does.
import { describe, expect, it, vi } from "vitest";
import { script } from "../../../../packages/web-ui/src/client";

new Function(`${script}\nglobalThis.coco = coco;`)();
const { dayText, inviteActions, inviteCard, whenLines } = await import("../../public/invite.js");

const HOUR = 3_600_000;
const start = Date.UTC(2026, 11, 24, 17, 30);
const event = { title: "Dinner", location: "", url: "", allDay: false, startAt: start, endAt: start + 2 * HOUR, repeats: false, repeatText: null, organizer: null, attendees: [], calendar: null, eventId: null, response: null, outdated: false };
const invite = (e = {}, i = {}) => ({ method: "REQUEST", events: [{ ...event, ...e }], notes: [], canRespond: false, more: 0, ...i });
const all = ["read", "send", "organize"];
const texts = (i, scopes = all) => inviteActions(i, scopes).map((a) => a.text);

describe("when", () => {
	it("is in the given zone, with both calendars", () => {
		expect(whenLines(event, "Europe/Berlin")).toEqual(["Thu, 24 December 2026 · 3 Dey 1405", "18:30 – 20:30"]);
		expect(whenLines(event, "Asia/Tokyo")).toEqual(["Fri, 25 December 2026 · 4 Dey 1405", "02:30 – 04:30"]);
		expect(whenLines({ ...event, endAt: start + 8 * HOUR }, "Europe/Berlin")).toEqual(["Thu, 24 December 2026 · 3 Dey 1405, 18:30 –", "Fri, 25 December 2026 · 4 Dey 1405, 02:30"]);
		expect(whenLines({ ...event, endAt: start }, "Europe/Berlin")[1]).toBe("18:30");
		expect(dayText(Date.UTC(2026, 2, 21, 12), "UTC")).toBe("Sat, 21 March 2026 · 1 Farvardin 1405");
	});

	it("all-day events end on their last day", () => {
		const day = Date.UTC(2026, 0, 10);
		expect(whenLines({ allDay: true, startAt: day, endAt: day + 24 * HOUR }, "America/New_York")).toEqual(["Sat, 10 January 2026 · 20 Dey 1404", "All day"]);
		expect(whenLines({ allDay: true, startAt: day, endAt: day + 48 * HOUR })).toEqual(["Sat, 10 January 2026 · 20 Dey 1404 –", "Sun, 11 January 2026 · 21 Dey 1404", "All day"]);
	});
});

describe("buttons", () => {
	it("follow the invitation, the calendar and the permissions", () => {
		const mine = { eventId: "1", calendar: { id: "c", name: "Calendar", external: false } };
		const external = { eventId: "x", calendar: { id: "g", name: "Work", external: true }, outdated: true };
		const answered = inviteActions(invite({ response: "tentative" }, { canRespond: true }), all);
		expect(answered.map((a) => [a.text, a.on])).toEqual([["Yes", false], ["Maybe", true], ["No", false]]);
		expect(texts(invite())).toEqual(["Add to calendar"]);
		expect(texts(invite({}, { more: 4 }))).toEqual(["Add all 5 events to calendar"]);
		expect(texts(invite(mine))).toEqual([]);
		expect(texts(invite({ ...mine, outdated: true }))).toEqual(["Update"]);
		expect(texts(invite(external))).toEqual([]);
		expect(texts(invite(mine, { method: "CANCEL" }))).toEqual(["Remove from calendar"]);
		for (const e of [{}, external]) expect(texts(invite(e, { method: "CANCEL" }))).toEqual([]);
		expect(texts(invite({}, { method: "REPLY" }))).toEqual([]);
		expect(texts(invite({}, { canRespond: true }), ["read", "organize"])).toEqual(["Add to calendar"]);
		expect(texts(invite({}, { canRespond: true }), ["read"])).toEqual([]);
	});
});

describe("the card", () => {
	const card = (i, post = vi.fn(), scopes = all) => inviteCard({ invite: i }, scopes, post);
	const buttons = (c) => [...c.querySelectorAll("button")].map((b) => [b.textContent, b.getAttribute("aria-pressed"), b.disabled]);

	it("shows every text as text and links only to web addresses", () => {
		const evil = '<img src=x onerror=alert(1)>"';
		const who = { name: evil, email: `${evil}@x` };
		const c = card(invite({ title: evil, location: evil, url: `javascript:alert(1)${evil}`, repeats: true, repeatText: evil, organizer: who, attendees: [{ ...who, status: evil, self: true }], calendar: { id: evil, name: evil, external: false } }, { method: evil, notes: [evil], canRespond: true }));
		expect(c.querySelector("img")).toBeNull();
		expect(c.textContent).toContain(evil);
		expect([...c.querySelectorAll("a")].map((a) => a.getAttribute("href"))).toEqual(["https://calendar.cocoparrot.com"]);
		expect(card(invite({ url: "https://x.test/meet" })).querySelector("a").getAttribute("href")).toBe("https://x.test/meet");
	});

	it("says who answered what and where the event is", () => {
		const c = card(invite({ attendees: [{ name: "Ann", email: "ann@x.test", status: "accepted" }, { name: "", email: "me@x.test", status: "needs-action", self: true }], calendar: { id: "c", name: "Private", external: false }, eventId: "1" }));
		expect([...c.querySelectorAll("li")].map((li) => li.textContent)).toEqual(["Ann ann@x.test: Yes", "me@x.test (you): no answer yet"]);
		expect(c.textContent).toContain("In your calendar “Private”");
	});

	it("shows an answer at once and keeps what the server says", async () => {
		const answered = invite({ response: "accepted" }, { canRespond: true });
		const post = vi.fn(async () => answered);
		const message = { invite: invite({}, { canRespond: true }) };
		const c = inviteCard(message, all, post);
		c.querySelector('[data-invite="accepted"]').click();
		expect(buttons(c)).toEqual([["Yes", "true", true], ["Maybe", "false", true], ["No", "false", true]]);
		await vi.waitFor(() => expect(buttons(c)[0]).toEqual(["Yes", "true", false]));
		expect(post).toHaveBeenCalledWith("respond", { response: "accepted" });
		expect(message.invite).toBe(answered);
	});

	it("puts the old answer back and says why when it fails", async () => {
		const c = card(invite({ response: "declined" }, { canRespond: true }), vi.fn(async () => { throw new Error("Google said no"); }));
		c.querySelector('[data-invite="accepted"]').click();
		await vi.waitFor(() => expect(buttons(c)).toEqual([["Yes", "false", false], ["Maybe", "false", false], ["No", "true", false]]));
		expect(document.body.textContent).toContain("Google said no");
	});

	it("adds to the calendar", async () => {
		const post = vi.fn(async () => invite({ eventId: "1", calendar: { id: "c", name: "Private", external: false } }));
		const c = card(invite(), post);
		c.querySelector("button").click();
		await vi.waitFor(() => expect(buttons(c)).toEqual([]));
		expect(post).toHaveBeenCalledWith("import", {});
		expect(c.textContent).toContain("In your calendar “Private”");
	});
});
