import { describe, expect, it } from "vitest";
import { epochToZoned, isTimeZone, occurrences, zonedToEpoch } from "../src";
import { buildReply, MAX_ICS_BYTES, parseIcs, writeIcs, type Alert, type IcsEvent } from "../src/ics";
import { WINDOWS_ZONES } from "../src/windowsZones";
import fixtures from "../fixtures/ics.json";
import { apple, google, outlook, thunderbird } from "./samples";

const alert = (before: number): Alert => ({ before, style: "notification", snoozeMin: 10, nagEveryMin: 10, nagMax: 6 });
const file = (...lines: string[]) => ["BEGIN:VCALENDAR", "VERSION:2.0", ...lines, "END:VCALENDAR", ""].join("\r\n");
const event = (...lines: string[]) => file("BEGIN:VEVENT", "UID:u1", "SUMMARY:Test", ...lines, "END:VEVENT");
const first = (text: string, options = {}) => parseIcs(text, options).events[0];
/** Length in UTF-8; throws on half a character. */
const octets = (s: string) => encodeURIComponent(s).replace(/%../g, "x").length;
const make = (parts: Partial<IcsEvent> = {}): IcsEvent => ({
	uid: "u1",
	title: "Test",
	location: "",
	notes: "",
	url: "",
	allDay: false,
	start: "2027-01-11T10:00",
	end: "2027-01-11T11:00",
	timeZone: "Europe/Berlin",
	color: null,
	rrule: null,
	exdates: [],
	seriesId: null,
	originalStart: null,
	alerts: null,
	status: "confirmed",
	busy: true,
	organizer: null,
	attendees: [],
	response: null,
	sequence: 0,
	...parts,
});

describe("the contract shared with Android (fixtures/ics.json)", () => {
	it.each(fixtures.parse)("reads: $name", ({ name: _, text, options, ...want }) => expect(parseIcs(text, options)).toEqual(want));
	it.each(fixtures.write)("writes: $name", ({ events, options, text }) => expect(writeIcs(events as IcsEvent[], options)).toBe(text));
});

describe("files as programs write them", () => {
	it("Google: a series with a moved occurrence", () => {
		const { method, events, notes } = parseIcs(google);
		expect(method).toBe("REQUEST");
		expect(notes).toEqual([]);
		expect(events).toEqual([
			make({
				uid: "4f3k2example@google.com",
				title: "Wöchentliches Treffen ☕",
				location: "Kaffeehaus, Hauptstraße 1",
				notes: "Agenda:\n1. Plans, dates\n2. Rest\n\nJoin: https://meet.google.com/abc-defg-hij",
				url: "https://meet.google.com/abc-defg-hij",
				end: "2027-01-11T10:45",
				rrule: "FREQ=WEEKLY;UNTIL=20270329T235900;BYDAY=MO",
				exdates: ["2027-01-25T10:00"],
				alerts: [alert(30)],
				organizer: { name: "Ada Example", email: "ada@example.com" },
				attendees: [
					{ name: "Ada Example", email: "ada@example.com", status: "accepted", self: false },
					{ name: "", email: "bo@example.com", status: "needs-action", self: false },
				],
				sequence: 2,
			}),
			make({
				uid: "4f3k2example@google.com",
				title: "Wöchentliches Treffen (verschoben)",
				start: "2027-02-02T14:30",
				end: "2027-02-02T15:15",
				originalStart: "2027-02-01T10:00",
				sequence: 3,
			}),
		]);
	});

	it("Outlook: Windows zone names, quoted names, MAILTO in capitals", () => {
		const { method, events, notes } = parseIcs(outlook);
		expect([method, notes]).toEqual(["REQUEST", []]);
		expect(events).toEqual([
			make({
				uid: "040000008200E00074C5B7101A82E00800000000EXAMPLE",
				title: "Budget; quarter 1",
				location: "Room 4; second floor",
				notes: "Line one\nLine two",
				url: "https://teams.microsoft.com/l/meetup-join/example",
				start: "2027-07-07T14:00",
				end: "2027-07-07T15:00",
				alerts: [alert(15)],
				organizer: { name: "Example, Cleo", email: "Cleo.Example@example.com" },
				attendees: [
					{ name: "Dee: the second", email: "dee@example.com", status: "needs-action", self: false },
					{ name: "Eli", email: "eli@example.com", status: "tentative", self: false },
				],
			}),
		]);
	});

	it("Apple: all-day events, DURATION, its placeholder alarm", () => {
		const { method, events, notes } = parseIcs(apple);
		expect([method, notes]).toEqual(["PUBLISH", []]);
		expect(events[0]).toMatchObject({ title: "Holiday", allDay: true, start: "2027-08-01", end: "2027-08-16", busy: false, alerts: [alert(900)] });
		expect(events[1]).toMatchObject({ start: "2027-03-01T18:00", end: "2027-03-01T19:30", timeZone: "America/New_York", rrule: "FREQ=YEARLY;COUNT=3", alerts: null });
	});

	it("Thunderbird: zone paths, tasks, and what is not supported as notes", () => {
		const { events, notes } = parseIcs(thunderbird);
		expect(events).toHaveLength(1);
		expect(events[0]).toMatchObject({ title: "Choir", timeZone: "Europe/Berlin", status: "tentative", rrule: "FREQ=MONTHLY;BYDAY=2TU", exdates: ["2027-02-09T19:00"], alerts: null });
		expect(notes).toEqual([
			'"Choir" has extra dates (RDATE), which are not supported; they are left out',
			'"Choir" has a reminder of the kind EMAIL that is left out',
			'"Choir" has a reminder that is not counted from the start, or too far from it; it is left out',
			"1 task left out: only events are read",
		]);
	});

	it("reads them the same with CRLF, CR, a BOM and blank lines", () => {
		for (const text of [google, outlook, apple, thunderbird]) {
			const want = parseIcs(text);
			expect(parseIcs(`\uFEFF${text.replace(/\n/g, "\r\n")}`)).toEqual(want);
			expect(parseIcs(text.replace(/\n/g, "\r"))).toEqual(want);
			expect(parseIcs(text.replace(/\n/g, "\r\n\r\n"))).toEqual(want);
		}
	});
});

describe("times", () => {
	it("UTC, floating and named times", () => {
		expect(first(event("DTSTART:20270111T090000Z", "DTEND:20270111T100000Z"))).toMatchObject({ start: "2027-01-11T09:00", end: "2027-01-11T10:00", timeZone: "UTC" });
		expect(first(event("DTSTART:20270111T090000"), { timeZone: "Asia/Tehran" })).toMatchObject({ start: "2027-01-11T09:00", end: "2027-01-11T09:00", timeZone: "Asia/Tehran" });
		expect(first(file("X-WR-TIMEZONE:Europe/Berlin", "BEGIN:VEVENT", "UID:a", "DTSTART:20270711T090000Z", "DTEND:20270711T100000Z", "END:VEVENT"))).toMatchObject({ start: "2027-07-11T11:00", end: "2027-07-11T12:00", timeZone: "Europe/Berlin" });
		expect(first(event("DTSTART;TZID=europe/berlin:20270111T090000")).timeZone).toBe("Europe/Berlin");
		expect(first(event('DTSTART;TZID="Eastern Standard Time":20270111T090000')).timeZone).toBe("America/New_York");
		expect(first(event("DTSTART;TZID=/mozilla.org/20050126_1/America/Argentina/Buenos_Aires:20270111T090000")).timeZone).toBe("America/Argentina/Buenos_Aires");
		expect(first(event('DTSTART;TZID="tzone://Microsoft/Utc":20270111T090000')).timeZone).toBe("UTC");
		expect(first(event("DTSTART;TZID=GMT+0100:20270111T090000")).timeZone).toBe("Etc/GMT-1");
	});

	it("an end in another zone (a flight) is told in the start's", () => {
		expect(first(event("DTSTART;TZID=Europe/Berlin:20270111T100000", "DTEND;TZID=America/New_York:20270111T130000"))).toMatchObject({ end: "2027-01-11T19:00", timeZone: "Europe/Berlin" });
	});

	it("missing, wrong and strange ends", () => {
		expect(first(event("DTSTART;VALUE=DATE:20270111"))).toMatchObject({ allDay: true, start: "2027-01-11", end: "2027-01-12" });
		expect(first(event("DTSTART:20270111"))).toMatchObject({ allDay: true });
		expect(first(event("DTSTART;VALUE=DATE:20270111", "DTEND;VALUE=DATE:20270111")).end).toBe("2027-01-12");
		expect(first(event("DTSTART;VALUE=DATE:20270111", "DURATION:P3D")).end).toBe("2027-01-14");
		expect(first(event("DTSTART:20270111T100000Z", "DTEND:20270111T090000Z")).end).toBe("2027-01-11T10:00");
		expect(first(event("DTSTART:20270111T000000", "DTEND:20270112T000000", "X-MICROSOFT-CDO-ALLDAYEVENT:TRUE"))).toMatchObject({ allDay: true, start: "2027-01-11", end: "2027-01-12" });
	});

	const zone = (tzid: string, ...parts: string[]) => ["BEGIN:VTIMEZONE", `TZID:${tzid}`, ...parts, "END:VTIMEZONE"];
	const part = (kind: string, start: string, from: string, to: string, ...more: string[]) => [`BEGIN:${kind}`, `DTSTART:${start}`, `TZOFFSETFROM:${from}`, `TZOFFSETTO:${to}`, ...more, `END:${kind}`];
	const at = (...lines: string[]) => ["BEGIN:VEVENT", "UID:u1", "SUMMARY:Test", ...lines, "END:VEVENT"];

	it("an unknown name is found by its VTIMEZONE's offsets", () => {
		const berlin = zone("Customized Time Zone", ...part("STANDARD", "16010101T030000", "+0200", "+0100", "RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10"), ...part("DAYLIGHT", "16010101T020000", "+0100", "+0200", "RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=3"));
		// The zone may come after the event.
		expect(first(file(...at("DTSTART;TZID=Customized Time Zone:20270711T090000"), ...berlin))).toMatchObject({ start: "2027-07-11T09:00", timeZone: "Europe/Berlin" });
		const newYork = zone("My Office", ...part("STANDARD", "20071104T020000", "-0400", "-0500", "RRULE:FREQ=YEARLY;BYDAY=1SU;BYMONTH=11"), ...part("DAYLIGHT", "20070311T020000", "-0500", "-0400", "RRULE:FREQ=YEARLY;BYDAY=2SU;BYMONTH=3"));
		expect(first(file(...newYork, ...at("DTSTART;TZID=My Office:20270711T090000"))).timeZone).toBe("America/New_York");
		const tehran = zone("Somewhere", ...part("STANDARD", "19700101T000000", "+0330", "+0330"));
		expect(first(file(...tehran, ...at("DTSTART;TZID=Somewhere:20270711T090000"))).timeZone).toBe("Asia/Tehran");
		const named = zone("X1", "X-LIC-LOCATION:Asia/Tokyo", ...part("STANDARD", "19700101T000000", "+0900", "+0900"));
		expect(first(file(...named, ...at("DTSTART;TZID=X1:20270711T090000"))).timeZone).toBe("Asia/Tokyo");
	});

	it("a VTIMEZONE with outdated rules gives a zone with the same summer time, but never the wrong moment", () => {
		const old = zone("Old Eastern", ...part("STANDARD", "19671029T020000", "-0400", "-0500", "RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10"), ...part("DAYLIGHT", "19870405T020000", "-0500", "-0400", "RRULE:FREQ=YEARLY;BYDAY=1SU;BYMONTH=4"));
		const { events } = parseIcs(file(...old, ...at("DTSTART;TZID=Old Eastern:20270711T090000"), ...at("DTSTART;TZID=Old Eastern:20270320T090000").map((l) => (l === "UID:u1" ? "UID:u2" : l))));
		expect(events.map((e) => [e.start, e.timeZone])).toEqual([["2027-07-11T09:00", "America/New_York"], ["2027-03-20T09:00", "Etc/GMT+5"]]);
	});

	it("offsets no zone has still give the right moment", () => {
		const odd = zone("Odd", ...part("STANDARD", "20200101T000000", "+0115", "+0115"));
		expect(first(file(...odd, ...at("DTSTART;TZID=Odd:20270711T090000", "DTEND;TZID=Odd:20270711T100000")))).toMatchObject({ start: "2027-07-11T07:45", end: "2027-07-11T08:45", timeZone: "UTC" });
		// Summer time in January only: whole hours keep the wall clock.
		const winter = zone("Winter", ...part("DAYLIGHT", "20200101T000000", "+0100", "+0200", "RRULE:FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1"), ...part("STANDARD", "20200201T000000", "+0200", "+0100", "RRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=1"));
		expect(first(file(...winter, ...at("DTSTART;TZID=Winter:20270111T090000")))).toMatchObject({ start: "2027-01-11T09:00", timeZone: "Etc/GMT-2" });
		expect(first(file(...winter, ...at("DTSTART;TZID=Winter:20270711T090000")))).toMatchObject({ timeZone: "Etc/GMT-1" });
	});

	it("a zone nobody knows is read as the user's, with a note", () => {
		const { events, notes } = parseIcs(event("DTSTART;TZID=Atlantis:20270111T090000"), { timeZone: "Europe/Berlin" });
		expect(events[0].timeZone).toBe("Europe/Berlin");
		expect(notes).toEqual(['The time zone "Atlantis" is unknown; its times are read as Europe/Berlin']);
	});

	it("every Windows zone is one we know", () => {
		expect(WINDOWS_ZONES.size).toBeGreaterThan(130);
		for (const zone of WINDOWS_ZONES.values()) expect(isTimeZone(zone), zone).toBe(true);
	});
});

describe("repeating events", () => {
	it("exceptions take the form of their series", () => {
		const { events } = parseIcs(
			file(
				...["BEGIN:VEVENT", "UID:u1", "DTSTART;TZID=Europe/Berlin:20270111T100000", "RRULE:FREQ=DAILY", "EXDATE;VALUE=DATE:20270112,20270113", "EXDATE:20270114T090000Z", "EXDATE;TZID=Europe/Berlin:20270115T100000", "END:VEVENT"],
				...["BEGIN:VEVENT", "UID:u1", "RECURRENCE-ID:20270115T090000Z", "DTSTART:20270115T120000Z", "END:VEVENT"],
			),
		);
		// The 15th is both excluded and replaced: the replacement counts.
		expect(events[0].exdates).toEqual(["2027-01-12T10:00", "2027-01-13T10:00", "2027-01-14T10:00"]);
		expect(events[1]).toMatchObject({ originalStart: "2027-01-15T10:00", seriesId: null, start: "2027-01-15T12:00", timeZone: "UTC" });
	});

	it("one occurrence without its series, and one of an all-day series", () => {
		expect(first(event("RECURRENCE-ID:20270115T090000Z", "DTSTART;TZID=Europe/Berlin:20270115T120000")).originalStart).toBe("2027-01-15T10:00");
		const { events } = parseIcs(file("BEGIN:VEVENT", "UID:a", "RECURRENCE-ID;VALUE=DATE:20270112", "DTSTART:20270112T100000Z", "END:VEVENT", "BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20270111", "RRULE:FREQ=DAILY", "END:VEVENT"));
		expect(events[0]).toMatchObject({ allDay: false, originalStart: "2027-01-12" });
	});

	it("a rule that is not supported gives the first occurrence and a note", () => {
		const { events, notes } = parseIcs(event("DTSTART:20270111T100000Z", "RRULE:FREQ=DAILY;BYHOUR=10,12", "EXDATE:20270112T100000Z"));
		expect(events[0]).toMatchObject({ rrule: null, exdates: [] });
		expect(notes).toEqual(['"Test" repeats in a way that is not supported (BYHOUR is not supported); only the first time is read']);
	});

	it("Shamsi rules", () => {
		expect(first(event("DTSTART;VALUE=DATE:20270321", "RRULE:RSCALE=PERSIAN;FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1")).rrule).toBe("RSCALE=PERSIAN;FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1");
	});

	it("the newest of several versions", () => {
		const v = (n: number) => ["BEGIN:VEVENT", "UID:a", `SEQUENCE:${n}`, `SUMMARY:v${n}`, "DTSTART:20270111T100000Z", "END:VEVENT"];
		const { events, notes } = parseIcs(file(...v(1), ...v(3), ...v(2)));
		expect(events.map((e) => e.title)).toEqual(["v3"]);
		expect(notes).toEqual(["2 older versions of events in the file left out"]);
	});
});

describe("other properties", () => {
	it("CANCEL, TRANSP, STATUS and several calendars in one file", () => {
		const { method, events } = parseIcs(file("METHOD:CANCEL", "BEGIN:VEVENT", "UID:a", "DTSTART:20270111T100000Z", "END:VEVENT") + event("DTSTART:20270111T100000Z", "TRANSP:TRANSPARENT", "STATUS:CANCELLED") + event("DTSTART:20270111T100000Z", "SEQUENCE:1"));
		expect(method).toBe("CANCEL");
		expect(events.map((e) => [e.uid, e.status, e.busy])).toEqual([["a", "cancelled", true], ["u1", "confirmed", true]]);
	});

	it("only web links, and people with an address", () => {
		const e = first(event("DTSTART:20270111T100000Z", "URL:javascript:alert(1)", "ORGANIZER;CN=Nobody:invalid:nomail", "ATTENDEE;CN=Fay;EMAIL=fay@example.com:urn:uuid:1", "ATTENDEE;PARTSTAT=declined;CN=Gus: G:mailto:gus%2Bx@example.com", "ATTENDEE:mailto:GUS+x@example.com", "ATTENDEE:nobody"));
		expect(e.url).toBe("");
		expect(e.organizer).toBeNull();
		expect(e.attendees).toEqual([
			{ name: "Fay", email: "fay@example.com", status: "needs-action", self: false },
			{ name: "Gus", email: "gus+x@example.com", status: "declined", self: false },
		]);
	});

	it("reminders: before, at and after the start, each once", () => {
		const alarm = (trigger: string) => ["BEGIN:VALARM", "ACTION:DISPLAY", `TRIGGER${trigger}`, "END:VALARM"];
		expect(first(event("DTSTART;VALUE=DATE:20270111", ...alarm(":PT9H"), ...alarm(":PT0S"), ...alarm(":-P1W"), ...alarm(";RELATED=START:-P7D"), ...alarm(":-P1DT6H"))).alerts).toEqual([alert(-540), alert(0), alert(10080), alert(1800)]);
	});

	it("an event without a UID gets the same one each time", () => {
		const text = file("BEGIN:VEVENT", "SUMMARY:x", "DTSTART:20270111T100000Z", "END:VEVENT");
		expect(first(text).uid).toMatch(/^[0-9a-f]{16}@ics\.coco$/);
		expect(first(text).uid).toBe(first(text).uid);
		expect(first(text).uid).not.toBe(first(text.replace(":x", ":y")).uid);
	});
});

describe("hostile and broken input", () => {
	it("is no calendar, or too big", () => {
		for (const text of ["", "hello", "BEGIN:VEVENT\nDTSTART:20270111\nEND:VEVENT", "\0\0", ":::;;;===", '"']) expect(parseIcs(text)).toEqual({ method: "PUBLISH", events: [], notes: ["This is not a calendar file"] });
		for (const text of [`${google}${"x".repeat(MAX_ICS_BYTES)}`, google + "é".repeat(MAX_ICS_BYTES / 2)]) expect(parseIcs(text)).toEqual({ method: "PUBLISH", events: [], notes: ["The file is larger than 1 MB"] });
	});

	it("events that can't be read are left out, the others stay", () => {
		const { events, notes } = parseIcs(file("BEGIN:VEVENT", "SUMMARY:No start", "END:VEVENT", "BEGIN:VEVENT", "SUMMARY:Bad", "DTSTART:20270230T100000", "END:VEVENT", "BEGIN:VEVENT", "UID:ok", "DTSTART:20270111T100000Z", "END:VEVENT"));
		expect(events.map((e) => e.uid)).toEqual(["ok"]);
		expect(notes).toEqual(['"No start" has no start that can be read; it is left out', '"Bad" has no start that can be read; it is left out']);
	});

	it("missing ENDs and a file cut short", () => {
		const { events, notes } = parseIcs("BEGIN:VCALENDAR\nBEGIN:VTODO\nSUMMARY:x\nBEGIN:VEVENT\nUID:a\nDTSTART:20270111T100000Z\nBEGIN:VALARM\nBEGIN:VEVENT\nUID:b\nDTSTART:20270111T100000Z\nSUMM");
		expect(events.map((e) => e.uid)).toEqual(["a", "b"]);
		expect(notes).toContain("The file ends in the middle; something may be missing");
	});

	it("long texts and lists are cut, characters are not", () => {
		const people = Array.from({ length: 300 }, (_, i) => `ATTENDEE:mailto:p${i}@example.com`);
		const { events, notes } = parseIcs(event("DTSTART:20270111T100000Z", `LOCATION:${"😀".repeat(600)}`, `DESCRIPTION:a${"😀".repeat(12_000)}`, ...people));
		expect(events[0].attendees).toHaveLength(200);
		expect(events[0].location).toBe("😀".repeat(500));
		expect(events[0].notes).toBe(`a${"😀".repeat(9999)}`);
		expect(notes).toHaveLength(3);
	});

	it("keeps to the number of events", () => {
		const many = Array.from({ length: 3000 }, (_, i) => ["BEGIN:VEVENT", `UID:${i}`, "DTSTART:20270111T100000Z", "END:VEVENT"]).flat();
		expect(parseIcs(file(...many)).events).toHaveLength(2000);
		const few = parseIcs(file(...many), { maxEvents: 20 });
		expect(few.events).toHaveLength(20);
		expect(few.notes).toEqual(["The file has 3000 events; only the first 20 are read"]);
	});

	it("a huge text that many notes quote is cut once", () => {
		const huge = "Z\u0001".repeat(200_000);
		const start = "DTSTART:20270111T100000Z";
		const times = Array.from({ length: 2000 }, () => "20270112T100000").join(",");
		const alarm = ["BEGIN:VALARM", "ACTION:EMAIL", "END:VALARM"];
		for (const [name, text] of Object.entries({
			"time zone": event(start, "RRULE:FREQ=DAILY", `EXDATE;TZID=${huge}:${times}`),
			title: file("BEGIN:VEVENT", `SUMMARY:${huge}`, start, ...Array.from({ length: 3000 }, () => alarm).flat(), "END:VEVENT"),
		})) {
			expect(text.length, name).toBeLessThan(600_000);
			const begin = Date.now();
			expect(parseIcs(text).events, name).toHaveLength(1);
			expect(Date.now() - begin, name).toBeLessThan(500);
		}
	});

	it("nothing takes long", () => {
		const mb = (s: string) => s.repeat(Math.floor((MAX_ICS_BYTES - 5000) / s.length));
		const observance = (i: number) => `BEGIN:DAYLIGHT\nDTSTART:16010101T0${i % 9}0000\nTZOFFSETFROM:+0100\nTZOFFSETTO:+0${i % 7}15\nRRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=30;COUNT=999999\nEND:DAYLIGHT\n`;
		const zone = (i: number) => `BEGIN:VTIMEZONE\nTZID:z${i}\n${Array.from({ length: 100 }, (_, n) => observance(n)).join("")}END:VTIMEZONE\n`;
		const hostile = {
			"line breaks": mb("\r"),
			"mixed breaks": mb("\r\r\n"),
			"folds": `BEGIN:VCALENDAR\nX:${mb("\n x")}`,
			"backslashes": event(`DESCRIPTION:${mb("\\")}`),
			"spaces": event(`SUMMARY:x${mb(" ")}y`, "DTSTART:20270111"),
			"quotes": event(`ATTENDEE;CN=${mb('"')}`),
			"parameters": event(`DTSTART${mb(";a=b")}:20270111`),
			"dots": `BEGIN:VCALENDAR\n${mb(".")}:x`,
			"nesting": `BEGIN:VCALENDAR\nBEGIN:VEVENT\n${mb("BEGIN:VALARM\n")}${"END:STANDARD\n".repeat(300)}`,
			"unknown nesting": `BEGIN:VCALENDAR\n${mb("BEGIN:X\n")}`,
			"digits": event(`DTSTART:${mb("2")}`, `DURATION:P${mb("1").slice(0, 1000)}`),
			"@": event("DTSTART:20270111", `ORGANIZER:mailto:${mb("@")}`),
			"%": event("DTSTART:20270111", `ORGANIZER:mailto:${mb("%")}`),
			"excluded dates": event("DTSTART:20270111T100000Z", "RRULE:FREQ=DAILY", `EXDATE:${mb("20270111T100000Z,")}`),
			"rules": event("DTSTART:20270111T100000Z", `RRULE:FREQ=DAILY;BYMONTHDAY=${mb("1,")}`),
			"zones": file(Array.from({ length: 50 }, (_, i) => zone(i)).join("") + Array.from({ length: 1900 }, (_, i) => `BEGIN:VEVENT\nUID:${i}\nDTSTART;TZID=z${i % 50}:${1600 + (i % 1300)}0101T000000\nEND:VEVENT\n`).join("")),
		};
		for (const [name, text] of Object.entries(hostile)) {
			const begin = Date.now();
			const { notes } = parseIcs(text);
			expect(notes.length, name).toBeLessThanOrEqual(50);
			expect(Date.now() - begin, name).toBeLessThan(3000);
		}
	});
});

describe("writing", () => {
	const rich = make({
		uid: "a;b,c",
		title: "Größe, 100 %; \\ „ok“ 🎉".repeat(6),
		location: "Zeile 1\nZeile 2",
		notes: "متن فارسی برای آزمایش تا شدن خط‌ها در فایل تقویم ".repeat(5).trim(),
		url: "https://example.com/?a=1,2;3",
		rrule: "FREQ=WEEKLY;UNTIL=20270329T100000;BYDAY=MO",
		exdates: ["2027-01-18T10:00", "2027-01-25T10:00"],
		alerts: [alert(10), alert(0), alert(-30)],
		status: "tentative",
		busy: false,
		organizer: { name: 'Ada "the, first": E^x', email: "ada@example.com" },
		attendees: [
			{ name: "Bo", email: "bo@example.com", status: "declined", self: false },
			{ name: "", email: "cy@example.com", status: "accepted", self: false },
		],
		sequence: 4,
	});
	const moved = make({ uid: "a;b,c", originalStart: "2027-02-01T10:00", start: "2027-02-01T20:00", end: "2027-02-01T21:00", timeZone: "America/New_York" });
	const allDay = make({ uid: "d", allDay: true, start: "2027-03-21", end: "2027-03-22", rrule: "RSCALE=PERSIAN;FREQ=YEARLY;SKIP=BACKWARD;UNTIL=20400101;BYMONTH=1;BYMONTHDAY=1", exdates: ["2028-03-20"], alerts: [alert(-540)], timeZone: "UTC" });

	it("comes back the same", () => {
		const utc = make({ uid: "e", timeZone: "UTC", rrule: "FREQ=DAILY;COUNT=3" });
		const { method, events, notes } = parseIcs(writeIcs([rich, moved, allDay, utc]));
		expect([method, notes]).toEqual(["PUBLISH", []]);
		expect(events).toEqual([rich, moved, allDay, utc]);
	});

	it("what the samples hold comes back the same", () => {
		for (const text of [google, outlook, apple, thunderbird]) {
			const { events } = parseIcs(text);
			expect(parseIcs(writeIcs(events, { method: "REQUEST" }))).toEqual({ method: "REQUEST", events, notes: [] });
		}
	});

	it("folds at 75 octets, ends lines with CRLF and never cuts a character", () => {
		const text = writeIcs([rich]);
		const lines = text.split("\r\n");
		expect(lines.pop()).toBe("");
		for (const line of lines) {
			expect(octets(line)).toBeLessThanOrEqual(75);
			expect(line).not.toMatch(/[\r\n]|[\ud800-\udbff]$|^ ?[\udc00-\udfff]/);
		}
		expect(lines.some((l) => octets(l) > 72)).toBe(true);
	});

	it("writes what others expect", () => {
		const text = writeIcs([make({ rrule: "FREQ=WEEKLY;UNTIL=20270405T100000", exdates: ["2027-01-18T10:00"], alerts: [{ ...alert(10), style: "alarm", nagEveryMin: 5, nagMax: 3 }] })], { now: Date.parse("2026-12-23T08:00:00Z"), name: "Coco" });
		expect(text.split("\r\n")).toEqual([
			"BEGIN:VCALENDAR",
			"VERSION:2.0",
			"PRODID:-//Coco//Coco Calendar//EN",
			"CALSCALE:GREGORIAN",
			"METHOD:PUBLISH",
			"X-WR-CALNAME:Coco",
			"BEGIN:VTIMEZONE",
			"TZID:Europe/Berlin",
			"BEGIN:STANDARD",
			"DTSTART:20270101T000000",
			"TZOFFSETFROM:+0100",
			"TZOFFSETTO:+0100",
			"END:STANDARD",
			"BEGIN:DAYLIGHT",
			"DTSTART:20270328T020000",
			"TZOFFSETFROM:+0100",
			"TZOFFSETTO:+0200",
			"RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU",
			"END:DAYLIGHT",
			"BEGIN:STANDARD",
			"DTSTART:20271031T030000",
			"TZOFFSETFROM:+0200",
			"TZOFFSETTO:+0100",
			"RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU",
			"END:STANDARD",
			"END:VTIMEZONE",
			"BEGIN:VEVENT",
			"UID:u1",
			"DTSTAMP:20261223T080000Z",
			"SEQUENCE:0",
			"DTSTART;TZID=Europe/Berlin:20270111T100000",
			"DTEND;TZID=Europe/Berlin:20270111T110000",
			"RRULE:FREQ=WEEKLY;UNTIL=20270405T080000Z",
			"EXDATE;TZID=Europe/Berlin:20270118T100000",
			"SUMMARY:Test",
			"STATUS:CONFIRMED",
			"TRANSP:OPAQUE",
			"BEGIN:VALARM",
			"ACTION:AUDIO",
			"TRIGGER:-PT10M",
			"REPEAT:3",
			"DURATION:PT5M",
			"END:VALARM",
			"END:VEVENT",
			"END:VCALENDAR",
			"",
		]);
	});

	it("its VTIMEZONEs alone give the right moments, also for zones that changed their rules", () => {
		for (const [zone, year] of [["Europe/Berlin", 2020], ["America/New_York", 2005], ["Asia/Tehran", 2019], ["Asia/Tehran", 2027], ["Africa/Casablanca", 2026], ["Australia/Sydney", 2026], ["Asia/Jerusalem", 2026], ["Asia/Kolkata", 2026]] as const) {
			const rrule = "FREQ=DAILY;INTERVAL=5;COUNT=500";
			const series = make({ start: `${year}-01-02T09:00`, end: `${year}-01-02T10:00`, timeZone: zone, rrule });
			// Under a name nobody knows, only the offsets are left to go by.
			const text = writeIcs([series]).replaceAll(zone, "Nowhere");
			const days = occurrences(series, [], -Infinity, Infinity, "UTC");
			expect(days).toHaveLength(500);
			// Each occurrence as an event of its own in that VTIMEZONE.
			const table = text.slice(text.indexOf("BEGIN:VTIMEZONE"), text.indexOf("BEGIN:VEVENT"));
			const singles = days.slice(0, 400).map((o, i) => `BEGIN:VEVENT\r\nUID:${i}\r\nDTSTART;TZID=Nowhere:${o.start.replace(/[-:]/g, "")}00\r\nEND:VEVENT\r\n`);
			const read = parseIcs(`BEGIN:VCALENDAR\r\n${table}${singles.join("")}END:VCALENDAR\r\n`).events;
			for (const [i, e] of read.entries()) expect(epochToZoned(zonedToEpoch(e.start, e.timeZone), "UTC"), `${zone} ${days[i].start}`).toBe(epochToZoned(days[i].startAt, "UTC"));
		}
	});

	it("can't be tricked into more lines", () => {
		const evil = "x\r\nATTENDEE:mailto:evil@example.com\r\nEND:VEVENT";
		const text = writeIcs([make({ uid: evil, title: evil, location: evil, notes: evil, url: `https://example.com/${evil}`, organizer: { name: evil, email: evil }, attendees: [{ name: evil, email: evil, status: "accepted", self: false }] })], { method: evil, prodId: evil, name: evil });
		const lines = text.replace(/\r\n /g, "").split("\r\n");
		expect(lines.filter((l) => l.startsWith("ATTENDEE"))).toHaveLength(1);
		expect(lines.filter((l) => l === "END:VEVENT")).toHaveLength(1);
	});
});

describe("answering an invitation", () => {
	it("names the event and only the one who answers", () => {
		const invite = first(google);
		const lines = buildReply(invite, { name: "Bo", email: "bo@example.com" }, "accepted", { now: 0 }).replace(/\r\n /g, "").split("\r\n");
		expect(lines).toContain("METHOD:REPLY");
		expect(lines.slice(lines.indexOf("BEGIN:VEVENT"))).toEqual([
			"BEGIN:VEVENT",
			"UID:4f3k2example@google.com",
			"DTSTAMP:19700101T000000Z",
			"SEQUENCE:2",
			"DTSTART;TZID=Europe/Berlin:20270111T100000",
			"DTEND;TZID=Europe/Berlin:20270111T104500",
			"SUMMARY:Wöchentliches Treffen ☕",
			"ORGANIZER;CN=Ada Example:mailto:ada@example.com",
			"ATTENDEE;PARTSTAT=ACCEPTED;CN=Bo:mailto:bo@example.com",
			"END:VEVENT",
			"END:VCALENDAR",
			"",
		]);
	});

	it("answers for one occurrence in the series' form", () => {
		const series = make({ rrule: "FREQ=WEEKLY" });
		const one = make({ originalStart: "2027-01-18T10:00", start: "2027-01-18T15:00", end: "2027-01-18T16:00", timeZone: "America/New_York" });
		expect(buildReply(one, { name: "", email: "bo@example.com" }, "declined", { series })).toContain("\r\nRECURRENCE-ID;TZID=Europe/Berlin:20270118T100000\r\n");
	});
});
