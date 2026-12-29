// Calendar invitations: finding the file in every provider's messages, the card, answering through the provider's
// calendar and by mail, importing, and files made to do harm. Coco Calendar is test/fake-calendar.js.
import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken, fakeApiKey } from "@coco/auth-sdk/testing";
import { parseIcs } from "@coco/calendar/ics";
import { base64, base64url, encryptString, fromBase64, fromBase64url } from "@coco/worker-kit";
import * as openpgp from "openpgp";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import worker from "../src";
import { parseMessage } from "../src/imap/mime";
import { isPlainAddress } from "../src/invite";
import { buildMime } from "../src/mime";
import { decryptAttachment } from "../src/proton/keys";
import { parseMime } from "../src/proton/mime";
import type { Env } from "../src/types";

const { owner, alice, robot } = FAKE_USERS;
const OWNER = fakeAccessToken(owner);
let seq = 0;
const unique = (prefix = "ev") => `${prefix}-${Date.now()}-${++seq}`;
const calendar = env.CALENDAR as unknown as { takeCalls(): Promise<unknown[][]> };
const calendarCalls = async (name: string) => (await calendar.takeCalls()).filter((c) => c[0] === name);

interface IcsOptions { method?: string | null; attendee?: string; organizer?: string | null; sequence?: number; extra?: string[]; title?: string }
const ics = (uid: string, { method = "REQUEST", attendee = "me@gmail.com", organizer = "boss@corp.test", sequence = 1, extra = [], title = "Team dinner" }: IcsOptions = {}) =>
	[
		"BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Test//EN", ...(method ? [`METHOD:${method}`] : []),
		"BEGIN:VEVENT", `UID:${uid}`, "DTSTAMP:20261201T100000Z", `SEQUENCE:${sequence}`, "DTSTART;TZID=Europe/Berlin:20261224T183000", "DTEND;TZID=Europe/Berlin:20261224T203000",
		`SUMMARY:${title}`, "LOCATION:Café Zeit\\, Berlin", ...(organizer ? [`ORGANIZER;CN=The Boss:mailto:${organizer}`] : []),
		`ATTENDEE;CN=Me;PARTSTAT=NEEDS-ACTION:mailto:${attendee}`, "ATTENDEE;CN=Ann;PARTSTAT=ACCEPTED:mailto:ann@corp.test", ...extra, "END:VEVENT", "END:VCALENDAR", "",
	].join("\r\n");

// ---------- the outside world ----------

let sent: { url: string; init: RequestInit; text: string }[];
/** Answers by URL: the first whose key is in it. */
let answers: [string, (url: string, init: RequestInit) => Response | Promise<Response>][];
let mails: { from: string; to: string }[];
const EMAIL = { send: async (m: unknown) => { mails.push(m as { from: string; to: string }); return { messageId: "sent-1@domain" }; } };

beforeEach(async () => {
	sent = [];
	mails = [];
	answers = [["oauth2.googleapis.com/token", () => Response.json({ access_token: "t", expires_in: 3600 })], ["microsoftonline.com", () => Response.json({ access_token: "t", expires_in: 3600 })]];
	vi.spyOn(console, "error").mockImplementation(() => {});
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init = {}) => {
		const url = String(input);
		sent.push({ url, init, text: typeof init.body === "string" ? init.body : "" });
		const answer = answers.find(([part]) => url.includes(part));
		return answer ? answer[1](url, init) : new Response("not mocked", { status: 404 });
	});
	await calendar.takeCalls();
});
afterEach(async () => {
	vi.restoreAllMocks();
	await env.DB.prepare("DELETE FROM mail_people").run();
	await env.DB.prepare("DELETE FROM mail_messages").run();
	await env.DB.prepare("DELETE FROM mail_accounts").run();
});

async function call(path: string, { method = "GET", token = OWNER, body }: { method?: string; token?: string; body?: unknown } = {}) {
	const ctx = createExecutionContext();
	const request = new Request(`https://mail.cocoparrot.com${path}`, { method, headers: { authorization: `Bearer ${token}`, "content-type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
	const res = await worker.fetch!(request as Request<unknown, IncomingRequestCfProperties>, { ...env, EMAIL } as unknown as Env, ctx);
	const data = (await res.json()) as any;
	await waitOnExecutionContext(ctx);
	return { status: res.status, data };
}
const read = async (account: number, id: string, token = OWNER) => {
	const r = await call(`/api/messages/${account}/${encodeURIComponent(id)}`, { token });
	expect(r.status).toBe(200);
	return r.data;
};
const respond = (account: number, id: string, response: unknown, token = OWNER) => call(`/api/messages/${account}/${encodeURIComponent(id)}/invite/respond`, { method: "POST", token, body: { response } });
const importIt = (account: number, id: string, token = OWNER) => call(`/api/messages/${account}/${encodeURIComponent(id)}/invite/import`, { method: "POST", token, body: {} });

async function account(provider: string, email: string) {
	const row = await env.DB.prepare("INSERT INTO mail_accounts (email, provider, refresh_token_enc) VALUES (?, ?, ?) RETURNING id").bind(email, provider, await encryptString(env.TOKEN_ENC_KEY, "r")).first<{ id: number }>();
	return row!.id;
}

const b64u = (s: string) => base64url(new TextEncoder().encode(s));
/** A Gmail account whose message "g1" has this payload. */
async function gmail(parts: unknown[], email = "me@gmail.com") {
	const id = await account("google", email);
	answers.unshift(
		["/messages/send", () => Response.json({ id: "out" })],
		["/messages/g1?", () => Response.json({ id: "g1", threadId: "t", labelIds: ["INBOX"], payload: { mimeType: "multipart/mixed", headers: [{ name: "Subject", value: "Invitation" }, { name: "From", value: "a@corp.test" }], parts } })],
	);
	return id;
}
const inline = (text: string) => ({ partId: "0.1", mimeType: "text/calendar", filename: "", body: { data: b64u(text), size: text.length } });
const mailsOut = () => sent.filter((s) => /messages\/send|sendMail/.test(s.url));
/** The MIME message Gmail was asked to send. */
const gmailOut = () => new TextDecoder().decode(fromBase64url(JSON.parse(mailsOut()[0].text).raw));

/** An own domain with a message as Cloudflare delivered it. */
async function domain(raw: string, alias = "shop") {
	const name = `${unique("d")}.test`;
	const id = await account("domain", name);
	const address = `${alias}@${name}`;
	await env.DB.prepare("INSERT INTO mail_aliases (account_id, address) VALUES (?, ?)").bind(id, address).run();
	await env.DB.prepare("INSERT INTO mail_messages (account_id, id, thread_id, internal_date, to_addr, labels, unread) VALUES (?, 'd1', 'd1', 1, ?, '[\"INBOX\"]', 0)").bind(id, address).run();
	await env.IMAGES.put(`mail/${id}/d1.eml`, raw.replaceAll("$ME", address));
	return { id, address };
}
const mime = (calendarHead: string, body: string) =>
	["From: a@corp.test", "To: x@y.test", "Subject: Invitation", "MIME-Version: 1.0", 'Content-Type: multipart/alternative; boundary="b"', "", "--b", "Content-Type: text/plain", "", "You are invited", "--b", calendarHead, "", body, "--b--", ""].join("\r\n");

// ---------- the card, per provider ----------

describe("finding the calendar file", () => {
	it("Gmail: an inline part without a name", async () => {
		const uid = unique();
		const id = await gmail([inline(ics(uid, { extra: ["RRULE:FREQ=WEEKLY;BYDAY=TH", "DESCRIPTION:Bring <b>cake</b>"] }))]);
		const m = await read(id, "g1");
		expect(m.calendar).toBeUndefined();
		expect(m.attachments).toEqual([]);
		expect(m.invite).toEqual({
			method: "REQUEST", attachmentId: null, notes: [], canRespond: true, more: 0,
			events: [{
				uid, sequence: 1, title: "Team dinner", location: "Café Zeit, Berlin", notes: "Bring <b>cake</b>", url: "", allDay: false,
				start: "2026-12-24T18:30", end: "2026-12-24T20:30", timeZone: "Europe/Berlin", rrule: "FREQ=WEEKLY;BYDAY=TH", repeats: true, repeatText: "Every week on Thu",
				organizer: { name: "The Boss", email: "boss@corp.test" },
				attendees: [{ name: "Me", email: "me@gmail.com", status: "needs-action", self: true }, { name: "Ann", email: "ann@corp.test", status: "accepted", self: false }],
				startAt: Date.UTC(2026, 11, 24, 17, 30), endAt: Date.UTC(2026, 11, 24, 19, 30),
				me: { email: "me@gmail.com" }, calendar: null, eventId: null, response: null, outdated: false,
			}],
		});
	});

	it("Gmail: an attachment, a big part that has to be fetched, and none in a forwarded mail", async () => {
		const text = ics(unique());
		const id = await gmail([{ partId: "1", mimeType: "application/ics", filename: "invite.ics", body: { attachmentId: "A1", size: 900 } }]);
		answers.unshift(["/attachments/A1", () => Response.json({ data: b64u(text) })]);
		const m = await read(id, "g1");
		expect(m.attachments).toHaveLength(1);
		expect(m.invite).toMatchObject({ attachmentId: "1", canRespond: true });

		const big = await gmail([{ partId: "2", mimeType: "text/calendar", filename: "", body: { attachmentId: "A1", size: 90_000 } }], "me2@gmail.com");
		expect((await read(big, "g1")).invite).toMatchObject({ attachmentId: null, events: [{ title: "Team dinner" }] });

		const forwarded = await gmail([{ mimeType: "message/rfc822", filename: "fwd.eml", body: { attachmentId: "F" }, parts: [inline(text)] }], "me3@gmail.com");
		expect((await read(forwarded, "g1")).invite).toBeNull();
	});

	it("Gmail: an attached mail without a name is listed, or else shown; its calendar is not this mail's", async () => {
		const text = ics(unique());
		const listed = await gmail([{ partId: "1", mimeType: "message/rfc822", filename: "", body: { attachmentId: "F", size: 500 }, parts: [inline(text)] }]);
		const a = await read(listed, "g1");
		expect(a.attachments).toMatchObject([{ filename: "message.eml", mimeType: "message/rfc822", attachmentId: "1" }]);
		expect(a.invite).toBeNull();

		const inner = [
			{ partId: "1.0", mimeType: "text/plain", body: { data: b64u("forwarded words") } },
			inline(text),
			{ partId: "1.2", mimeType: "application/pdf", filename: "a.pdf", body: { attachmentId: "P", size: 5 } },
			{ partId: "1.3", mimeType: "application/ics", filename: "i.ics", body: { attachmentId: "I", size: 5 } },
		];
		const walked = await gmail([{ partId: "1", mimeType: "message/rfc822", filename: "", body: {}, parts: inner }], "me2@gmail.com");
		const b = await read(walked, "g1");
		expect(b.text).toBe("forwarded words");
		expect(b.attachments.map((x: { filename: string }) => x.filename)).toEqual(["a.pdf", "i.ics"]);
		expect(b.invite).toBeNull();
	});

	it("Microsoft: an event message, from its MIME content, and an .ics attachment", async () => {
		const id = await account("microsoft", "me@outlook.test");
		const raw = mime("Content-Type: text/calendar; charset=utf-8; method=REQUEST\r\nContent-Transfer-Encoding: base64", base64(ics(unique(), { attendee: "ME@Outlook.test" })));
		const message = { id: "ms1", subject: "Invitation", body: { contentType: "text", content: "hi" } };
		answers.unshift(
			["/$value", () => new Response(raw)],
			["/me/messages/ms1?", () => Response.json({ ...message, "@odata.type": "#microsoft.graph.eventMessageRequest" })],
			["/ms2/attachments?", () => Response.json({ value: [{ id: "att", name: "Plan.ICS", contentType: "application/octet-stream", size: 500, isInline: false }] })],
			["/ms2/attachments/att", () => Response.json({ name: "Plan.ICS", contentType: "application/octet-stream", contentBytes: base64(ics(unique(), { method: null })) })],
			["/me/messages/ms2?", () => Response.json({ ...message, id: "ms2", hasAttachments: true })],
			["/me/mailFolders/", () => Response.json({ id: "f" })],
		);
		expect((await read(id, "ms1")).invite).toMatchObject({ method: "REQUEST", attachmentId: null, canRespond: true, events: [{ location: "Café Zeit, Berlin", me: { email: "ME@Outlook.test" } }] });
		expect((await read(id, "ms2")).invite).toMatchObject({ method: "PUBLISH", attachmentId: "att", canRespond: false });
	});

	it("IMAP and own domains: a part of the message, or a file", async () => {
		const quoted = ics("q1", { title: "Caf=C3=A9" }).replaceAll("Café", "Caf=C3=A9").replace(/(ORGANIZER.*|ATTENDEE.*|DT(?:START|END).*)/g, (l) => l.replaceAll("=", "=3D"));
		const part = parseMessage(new TextEncoder().encode(mime("Content-Type: text/calendar; method=REQUEST; charset=UTF-8\r\nContent-Transfer-Encoding: quoted-printable", quoted)));
		expect(part.attachments).toEqual([]); // not a file somebody attached
		expect(part.text).toBe("You are invited");
		expect(parseIcs((part.calendar as { text: string }).text).events[0]).toMatchObject({ title: "Café", organizer: { email: "boss@corp.test" } });

		const file = await domain(mime('Content-Type: application/octet-stream; name="x.ics"\r\nContent-Disposition: attachment; filename="x.ics"', ics(unique(), { attendee: "$ME" })));
		const m = await read(file.id, "d1");
		expect(m.attachments).toHaveLength(1);
		expect(m.invite).toMatchObject({ attachmentId: m.attachments[0].attachmentId, canRespond: true, events: [{ me: { email: file.address } }] });
	});

	it("own domains: the alias the mail was delivered to is me, not another one in the list", async () => {
		const other = await domain(mime("Content-Type: text/calendar; method=REQUEST", ics(unique(), { attendee: "someone-else@d.test" })));
		expect((await read(other.id, "d1")).invite).toMatchObject({ canRespond: false, events: [{ me: null }] });
	});

	it("Proton: inside the decrypted message, or an attachment", async () => {
		const parsed = parseMime(mime("Content-Type: text/calendar; method=REQUEST\r\nContent-Transfer-Encoding: base64", base64(ics("p1"))));
		expect(parsed.text.trim()).toBe("You are invited");
		expect(parseIcs(parsed.calendar!).events[0].uid).toBe("p1");
		const p = await proton(ics(unique(), { attendee: "me@proton.test" }));
		expect((await read(p.id, "p1")).invite).toMatchObject({ attachmentId: "patt", canRespond: true, events: [{ title: "Team dinner" }] });
	});

	it("is null for other mails, and when the file can't be fetched the mail still opens", async () => {
		const plain = await gmail([{ partId: "0", mimeType: "text/plain", body: { data: b64u("hello") } }]);
		expect(await read(plain, "g1")).toMatchObject({ text: "hello", invite: null });
		const broken = await gmail([{ partId: "1", mimeType: "text/calendar", filename: "a.ics", body: { attachmentId: "gone", size: 9 } }], "me2@gmail.com");
		expect((await read(broken, "g1")).invite).toBeNull();
	});
});

describe("the card", () => {
	it("knows me by Gmail's other spellings, but not another person's address", async () => {
		const canRespond = async (email: string, attendee: string) => (await read(await gmail([inline(ics(unique(), { attendee }))], email), "g1")).invite.canRespond;
		expect(await canRespond("john.doe@gmail.com", "JohnDoe+news@googlemail.com")).toBe(true);
		expect(await canRespond("a.b@work.test", "A.B+x@work.test")).toBe(true); // Google's mail on an own domain
		expect(await canRespond("ab@work.test", "a.b@work.test")).toBe(false);
		expect(await canRespond("john@gmail.com", "johnny@gmail.com")).toBe(false);
	});

	it("can't answer my own invitation, one without organizer, a cancellation, or a file with several events", async () => {
		for (const o of [{ organizer: null }, { method: "CANCEL" }, { method: "PUBLISH" }] as IcsOptions[]) {
			const id = await gmail([inline(ics(unique(), o))]);
			expect((await read(id, "g1")).invite.canRespond, JSON.stringify(o)).toBe(false);
			await env.DB.prepare("DELETE FROM mail_accounts WHERE id=?").bind(id).run();
		}
		const own = await gmail([inline(ics(unique(), { organizer: "me@gmail.com" }))]);
		expect((await read(own, "g1")).invite).toMatchObject({ canRespond: false, events: [{ me: { email: "me@gmail.com" } }] });
		await env.DB.prepare("DELETE FROM mail_accounts WHERE id=?").bind(own).run();
		const two = ics("one").replace("END:VCALENDAR\r\n", ics("two").split("\r\n").slice(4).join("\r\n"));
		const several = await gmail([inline(two)]);
		expect((await read(several, "g1")).invite).toMatchObject({ canRespond: false, events: [{ uid: "one" }, { uid: "two" }] });
		expect((await respond(several, "g1", "accepted")).status).toBe(400);
	});

	it("shows a series once, 20 events at most, and all-day events at midnight UTC", async () => {
		const event = (i: number, extra = "") => `BEGIN:VEVENT\r\nUID:many-${i}\r\nDTSTART;VALUE=DATE:20260110\r\nDTEND;VALUE=DATE:20260112\r\n${extra}END:VEVENT\r\n`;
		const text = `BEGIN:VCALENDAR\r\n${event(0, "RRULE:FREQ=DAILY\r\n")}${event(0, "RECURRENCE-ID;VALUE=DATE:20260111\r\n")}${Array.from({ length: 24 }, (_, i) => event(i + 1)).join("")}END:VCALENDAR\r\n`;
		const { invite } = await read(await gmail([inline(text)]), "g1");
		expect(invite.events).toHaveLength(20);
		expect(invite.more).toBe(5);
		expect(invite.events.filter((e: { uid: string }) => e.uid === "many-0")).toHaveLength(1);
		expect(invite.events[0]).toMatchObject({ allDay: true, startAt: Date.UTC(2026, 0, 10), endAt: Date.UTC(2026, 0, 12) });
	});

	it("still shows when the calendar worker fails or hangs", async () => {
		for (const prefix of ["down", "hang"]) {
			const id = await gmail([inline(ics(unique(prefix)))], `me@${prefix}.test`);
			expect((await read(id, "g1")).invite, prefix).toMatchObject({ events: [{ title: "Team dinner", calendar: null, eventId: null, response: null }] });
		}
	}, 15_000);

	it("a file that can't be read or is far too big has a note", async () => {
		const id = await gmail([{ partId: "1", mimeType: "text/calendar", filename: "a.ics", body: { attachmentId: "X", size: 9_000_000 } }]);
		expect((await read(id, "g1")).invite).toMatchObject({ events: [], notes: [expect.stringContaining("1 MB")], canRespond: false });
		expect(sent.some((s) => s.url.includes("/attachments/"))).toBe(false);
		expect((await importIt(id, "g1")).status).toBe(400);
	});
});

// ---------- answering ----------

describe("respond", () => {
	it("goes through the provider's calendar when that has the event, and sends no mail", async () => {
		const uid = unique("ext");
		const id = await gmail([inline(ics(uid))]);
		await calendar.takeCalls();
		const r = await respond(id, "g1", "tentative");
		expect(r).toMatchObject({ status: 200, data: { events: [{ response: "tentative", calendar: { name: "Work", external: true } }] } });
		const calls = await calendar.takeCalls();
		expect(calls.filter((c) => c[0] === "respondExternal")).toEqual([["respondExternal", owner, id, uid, null, "tentative"]]);
		expect(calls.some((c) => c[0] === "importIcs")).toBe(false);
		expect(mailsOut()).toEqual([]);
	});

	it("names the occurrence an invitation is about, and none for the whole series", async () => {
		const uid = unique("ext");
		const one = await gmail([inline(ics(uid, { extra: ["RECURRENCE-ID:20261224T173000Z"] }))]);
		await calendar.takeCalls();
		expect((await respond(one, "g1", "accepted")).status).toBe(200);
		const occurrence = { originalStart: "2026-12-24T18:30", timeZone: "Europe/Berlin" };
		const calls = await calendar.takeCalls();
		expect(calls.filter((c) => c[0] === "respondExternal")).toEqual([["respondExternal", owner, one, uid, occurrence, "accepted"]]);
		expect(calls.find((c) => c[0] === "eventStatus")![2]).toEqual([{ uid, sequence: 1, occurrence }]);

		// The series with one changed time: a request for the series.
		const series = ics(uid, { extra: ["RRULE:FREQ=WEEKLY"] }).replace("END:VCALENDAR\r\n", ics(uid, { extra: ["RECURRENCE-ID;TZID=Europe/Berlin:20261231T183000"] }).split("\r\n").slice(4).join("\r\n"));
		const whole = await gmail([inline(series)], "me@gmail.com".replace("me", "m.e"));
		await calendar.takeCalls();
		expect((await respond(whole, "g1", "accepted")).status).toBe(200);
		expect((await calendarCalls("respondExternal"))[0].slice(3)).toEqual([uid, null, "accepted"]);
	});

	it("else mails the organizer an iMIP reply and adds the event to the own calendar", async () => {
		const uid = unique();
		const text = ics(uid);
		const id = await gmail([inline(text)]);
		const r = await respond(id, "g1", "accepted");
		expect(r).toMatchObject({ status: 200, data: { notes: [], events: [{ eventId: `e-${uid}`, response: "accepted", calendar: { name: "Calendar", external: false } }] } });
		expect(await calendarCalls("importIcs")).toEqual([["importIcs", owner, text, { response: "accepted" }]]);
		expect(mailsOut()).toHaveLength(1);
		const out = gmailOut();
		expect(out).toMatch(/^From: me@gmail\.com\r\nTo: boss@corp\.test\r\nSubject: Accepted: Team dinner\r\n/);
		expect(out).not.toMatch(/^(cc|bcc):/im);
		expect(out).toContain("multipart/alternative");
		expect(out).toMatch(/Content-Type: text\/calendar; charset="UTF-8"; method=REPLY/);
		const parts = parseMessage(new TextEncoder().encode(out));
		expect(parts.text).toBe("Me <me@gmail.com> has accepted this invitation:\n\nTeam dinner\n24 December 2026, 18:30 (Europe/Berlin)\n");
		const reply = parseIcs((parts.calendar as { text: string }).text);
		expect(reply).toMatchObject({ method: "REPLY", events: [{ uid, sequence: 1, organizer: { email: "boss@corp.test" }, attendees: [{ email: "me@gmail.com", status: "accepted" }] }] });
		expect(reply.events[0].attendees).toHaveLength(1);
	});

	it("declined: the organizer is told and the event leaves the own calendar", async () => {
		const id = await gmail([inline(ics(unique()))]);
		await respond(id, "g1", "accepted");
		const r = await respond(id, "g1", "declined");
		expect(r.data.events[0]).toMatchObject({ calendar: null, eventId: null, response: "declined" });
		expect(mailsOut()).toHaveLength(2);
	});

	it("answers as the address that was invited", async () => {
		const id = await gmail([inline(ics(unique(), { attendee: "m.e+work@gmail.com" }))]);
		await respond(id, "g1", "accepted");
		const reply = parseMessage(new TextEncoder().encode(gmailOut())).calendar as { text: string };
		expect(parseIcs(reply.text).events[0].attendees[0].email).toBe("m.e+work@gmail.com");
	});

	it("Outlook sends the finished MIME message", async () => {
		const id = await account("microsoft", "me@outlook.test");
		answers.unshift(
			["/$value", () => new Response(mime("Content-Type: text/calendar; method=REQUEST", ics(unique(), { attendee: "me@outlook.test" })))],
			["/me/sendMail", () => new Response(null, { status: 202 })],
			["/me/messages/ms1?", () => Response.json({ id: "ms1", "@odata.type": "#microsoft.graph.eventMessage" })],
			["/me/mailFolders/", () => Response.json({ id: "f" })],
		);
		expect((await respond(id, "ms1", "accepted")).status).toBe(200);
		const [out] = mailsOut();
		expect(new Headers(out.init.headers).get("content-type")).toBe("text/plain");
		const m = parseMessage(fromBase64(out.text));
		expect(m.headers).toMatchObject({ from: "me@outlook.test", to: "boss@corp.test" });
		expect(parseIcs((m.calendar as { text: string }).text).method).toBe("REPLY");
	});

	it("an own domain answers from the alias, and keeps the mail under Sent", async () => {
		const d = await domain(mime("Content-Type: text/calendar; method=REQUEST", ics(unique(), { attendee: "$ME" })));
		expect((await respond(d.id, "d1", "declined")).status).toBe(200);
		expect(mails).toHaveLength(1);
		expect(mails[0]).toMatchObject({ from: d.address, to: "boss@corp.test" });
		const row = await env.DB.prepare("SELECT id, subject, to_addr, from_addr FROM mail_messages WHERE account_id=? AND labels LIKE '%SENT%'").bind(d.id).first<{ id: string }>();
		expect(row).toMatchObject({ subject: "Declined: Team dinner", from_addr: d.address, to_addr: "boss@corp.test" });
		const stored = parseMessage(new Uint8Array(await (await env.IMAGES.get(`mail/${d.id}/${row!.id}.eml`))!.arrayBuffer()));
		expect(parseIcs((stored.calendar as { text: string }).text).events[0].attendees).toMatchObject([{ email: d.address, status: "declined" }]);
	});

	it("Proton sends the answer as an encrypted invite.ics", async () => {
		const p = await proton(ics(unique(), { attendee: "me@proton.test" }));
		expect((await respond(p.id, "p1", "accepted")).status).toBe(200);
		expect(p.uploads).toHaveLength(1);
		const f = p.uploads[0];
		expect([f.get("Filename"), f.get("MIMEType")]).toEqual(["invite.ics", "text/calendar; charset=utf-8; method=REPLY"]);
		const bytes = async (name: string) => new Uint8Array(await (f.get(name) as unknown as Blob).arrayBuffer());
		const text = new TextDecoder().decode(await decryptAttachment([p.key], await bytes("KeyPackets"), await bytes("DataPacket")));
		expect(parseIcs(text)).toMatchObject({ method: "REPLY", events: [{ attendees: [{ email: "me@proton.test", status: "accepted" }] }] });
		expect(Object.keys(p.packages[0].Addresses)).toEqual(["boss@corp.test"]);
	});

	it("answers by mail when the calendar worker is down or the user has no calendar app", async () => {
		const down = await gmail([inline(ics(unique("down")))]);
		const r = await respond(down, "g1", "accepted");
		expect(r).toMatchObject({ status: 200, data: { notes: [expect.stringContaining("answer was sent")], events: [{ response: "accepted", calendar: null }] } });
		const without = await gmail([inline(ics(unique("noaccess"), { attendee: "me2@gmail.com" }))], "me2@gmail.com");
		expect(await respond(without, "g1", "accepted")).toMatchObject({ status: 200, data: { notes: [], events: [{ response: "accepted", calendar: null }] } });
		const full = await gmail([inline(ics(unique("importfail"), { attendee: "me3@gmail.com" }))], "me3@gmail.com");
		expect((await respond(full, "g1", "accepted")).data.notes[0]).toContain("too many events");
		expect(mailsOut()).toHaveLength(3);
	});

	it("reports a provider that fails instead of answering twice, never as this caller's 401", async () => {
		const id = await gmail([inline(ics(unique("extfail")))]);
		expect(await respond(id, "g1", "accepted")).toEqual({ status: 502, data: { error: "could not reach the provider" } });
		const login = await gmail([inline(ics(unique("extlogin"), { attendee: "me2@gmail.com" }))], "me2@gmail.com");
		expect(await respond(login, "g1", "accepted")).toEqual({ status: 502, data: { error: "the account has to be connected again in Coco Mail" } });
		expect(mailsOut()).toEqual([]);
	});

	it("refuses a wrong answer, a message without invitation, and an invitation for somebody else", async () => {
		const id = await gmail([inline(ics(unique(), { attendee: "other@gmail.com" }))]);
		expect((await respond(id, "g1", "accepted")).status).toBe(400);
		for (const bad of ["yes", null, 1, ["accepted"], "needs-action"]) expect((await respond(id, "g1", bad)).status).toBe(400);
		const plain = await gmail([], "me2@gmail.com");
		expect((await respond(plain, "g1", "accepted")).status).toBe(404);
		expect(mailsOut()).toEqual([]);
		expect(await calendarCalls("respondExternal")).toEqual([]);
	});
});

describe("hostile files", () => {
	it("an organizer that isn't one plain address is never written to", async () => {
		for (const organizer of ["a@b.test,victim@c.test", "a@b.test%0D%0ABcc:victim@c.test", "a@b.test%0d%0aRCPT TO:<v@c.test>", "x;y@b.test", "a@localhost", '"a b"@c.test', "a@b.test?cc=v@c.test", "victim@c.test>"]) {
			const id = await gmail([inline(ics(unique(), { organizer }))]);
			const r = await respond(id, "g1", "accepted");
			// What the parser could still clean up is one address; anything else is refused.
			if (r.status === 200) {
				const recipients = gmailOut().split("\r\n").filter((l) => /^(to|cc|bcc):/i.test(l));
				expect(recipients).toHaveLength(1);
				expect(isPlainAddress(recipients[0].slice("To: ".length))).toBe(true);
			} else expect(r.status).toBe(400);
			sent = [];
			await env.DB.prepare("DELETE FROM mail_accounts WHERE id=?").bind(id).run();
		}
		for (const bad of ["a@b.test, c@d.test", "a@b.test\r\nX: y", "<a@b.test>", "a@b.test\0", "", "@b.test", `${"a".repeat(65)}@b.test`, "a@b", " a@b.test"]) expect(isPlainAddress(bad), bad).toBe(false);
		for (const good of ["a.b+c@d-e.test", "c_1g7kq@group.calendar.google.com", "o'neil@x.test"]) expect(isPlainAddress(good), good).toBe(true);
	});

	it("a title with line breaks adds no headers, parts or properties", async () => {
		const id = await gmail([inline(ics(unique(), { title: "Hi\\nBcc: victim@c.test\\n\\nEND:VEVENT\\nATTENDEE:mailto:v@c.test" }))]);
		expect((await respond(id, "g1", "accepted")).status).toBe(200);
		const out = gmailOut();
		const m = parseMessage(new TextEncoder().encode(out));
		expect(m.headers.bcc).toBeUndefined();
		expect(m.headers.subject).toContain("Bcc: victim@c.test");
		expect(parseIcs((m.calendar as { text: string }).text).events[0].attendees).toHaveLength(1);
	});

	it("a name with a line break stays inside its line", async () => {
		const id = await gmail([inline(ics(unique()).replace("CN=Me;", 'CN="Me^nBcc: v@c.test";'))]);
		expect((await respond(id, "g1", "accepted")).status).toBe(200);
		expect(gmailOut().split("\r\n\r\n")[0]).not.toMatch(/^bcc/im);
	});
});

describe("import", () => {
	it("adds, updates and removes", async () => {
		const uid = unique();
		let text = ics(uid, { method: null });
		const id = await account("google", "me@gmail.com");
		answers.unshift(["/messages/g1?", () => Response.json({ id: "g1", payload: { parts: [inline(text)] } })]);
		expect((await importIt(id, "g1")).data.events[0]).toMatchObject({ eventId: `e-${uid}`, outdated: false, response: null });
		expect(await calendarCalls("importIcs")).toEqual([["importIcs", owner, text, {}]]);
		text = ics(uid, { method: "REQUEST", sequence: 4 });
		expect((await read(id, "g1")).invite.events[0]).toMatchObject({ eventId: `e-${uid}`, outdated: true });
		expect((await importIt(id, "g1")).data.events[0]).toMatchObject({ outdated: false });
		text = ics(uid, { method: "CANCEL", sequence: 5 });
		expect((await importIt(id, "g1")).data).toMatchObject({ method: "CANCEL", events: [{ eventId: null, calendar: null }] });
	});

	it("refuses answers of others, and says why when the calendar can't", async () => {
		const status = async (text: string, email: string) => importIt(await gmail([inline(text)], email), "g1");
		expect((await status(ics(unique(), { method: "REPLY" }), "m1@gmail.com")).status).toBe(400);
		expect((await status(ics(unique("noaccess")), "m2@gmail.com")).status).toBe(403);
		expect(await status(ics(unique("down")), "m3@gmail.com")).toEqual({ status: 502, data: { error: "Coco Calendar can't be reached" } });
		expect(await status(ics(unique("importfail")), "m4@gmail.com")).toEqual({ status: 400, data: { error: "too many events" } });
	});
});

describe("permissions", () => {
	const grant = (userId: number, scopes: string[], accounts: number[]) =>
		env.DB.prepare("INSERT INTO mail_people (auth_user_id, kind, scopes, accounts, perspective, created_at) VALUES (?, 'member', ?, ?, 'agent', 0) ON CONFLICT(auth_user_id) DO UPDATE SET scopes=excluded.scopes, accounts=excluded.accounts")
			.bind(userId, JSON.stringify(scopes), JSON.stringify(accounts)).run();

	it("respond needs send, import needs organize, both read and the account; the calendar is the caller's own", async () => {
		const id = await gmail([inline(ics(unique()))]);
		const token = fakeAccessToken(alice);
		const allowed = async (scopes: string[], accounts = [id]) => {
			await grant(alice, scopes, accounts);
			return [(await respond(id, "g1", "accepted", token)).status, (await importIt(id, "g1", token)).status];
		};
		expect(await allowed(["read"])).toEqual([403, 403]);
		expect(await allowed(["send", "organize"])).toEqual([403, 403]);
		expect(await allowed(["read", "send", "organize"], [])).toEqual([403, 403]);
		expect(mailsOut()).toEqual([]);
		expect(await allowed(["read", "send"])).toEqual([200, 403]);
		expect(await allowed(["read", "organize"])).toEqual([403, 200]);
		expect((await calendarCalls("importIcs")).map((c) => c[1])).toEqual([alice, alice]);
	});

	it("an API key asks the calendar as its own user", async () => {
		const id = await gmail([inline(ics(unique()))]);
		await grant(robot, ["read"], [id]);
		await read(id, "g1", fakeApiKey(robot));
		expect((await calendarCalls("eventStatus")).map((c) => c[1])).toEqual([robot]);
		expect((await call(`/api/messages/${id}/g1/invite/respond`, { method: "POST", token: "nope", body: { response: "accepted" } })).status).toBe(401);
	});
});

describe("buildMime with a calendar part", () => {
	it("keeps attachments beside the two forms of the text", () => {
		const m = parseMessage(new TextEncoder().encode(buildMime({ from: "a@b.test", to: "c@d.test", subject: "s", text: "body", calendar: { method: "REPLY", text: ics("x") }, attachments: [{ filename: "a.txt", mimeType: "application/x-a", data: base64("hi") }] })));
		expect(m.text).toBe("body");
		expect((m.calendar as { text: string }).text).toContain("UID:x");
		expect(m.attachments.map((a) => a.filename)).toEqual(["a.txt"]);
	});
});

// ---------- Proton ----------

/** A Proton account with an end-to-end encrypted message "p1" that has invite.ics attached, and Proton's API for sending. */
async function proton(text: string) {
	const { privateKey: key, publicKey } = await openpgp.generateKey({ userIDs: [{ email: "me@proton.test" }], format: "armored" });
	const signer = await openpgp.readPrivateKey({ armoredKey: key });
	const id = await account("proton", "me@proton.test");
	await env.DB.prepare("UPDATE mail_accounts SET proton_state=? WHERE id=?").bind(await encryptString(env.TOKEN_ENC_KEY, JSON.stringify({ uid: "u", at: "a", rt: "r", pass: "", keys: [key] })), id).run();
	const encryptionKeys = await openpgp.readKey({ armoredKey: publicKey });
	const body = await openpgp.encrypt({ message: await openpgp.createMessage({ text: "You are invited" }), encryptionKeys, format: "armored" });
	const session = { data: crypto.getRandomValues(new Uint8Array(32)), algorithm: "aes256" as const };
	const packets = (await openpgp.encryptSessionKey({ ...session, encryptionKeys, format: "binary" })) as Uint8Array;
	const data = (await openpgp.encrypt({ message: await openpgp.createMessage({ binary: new TextEncoder().encode(text) }), sessionKey: session, format: "binary" })) as Uint8Array;
	const uploads: FormData[] = [];
	const packages: { Addresses: Record<string, unknown> }[] = [];
	const ok = (o: object) => Response.json({ Code: 1000, ...o });
	answers.unshift(
		["/attachments/patt", () => new Response(data as Uint8Array<ArrayBuffer>)],
		["/mail/v4/attachments", (_, init) => { uploads.push(init.body as FormData); return ok({ Attachment: { ID: "up" } }); }],
		["/core/v4/addresses", () => ok({ Addresses: [{ ID: "ad", Email: "me@proton.test", Keys: [{ Primary: 1, PrivateKey: signer.armor() }] }] })],
		["/core/v4/keys?", () => ok({ Keys: [] })],
		["/messages/p1", () => ok({ Message: { ID: "p1", ConversationID: "c", Subject: "Invitation", Time: 1, LabelIDs: ["0"], MIMEType: "text/plain", Body: body, Attachments: [{ ID: "patt", Name: "invite.ics", MIMEType: "text/calendar", Size: 700, KeyPackets: base64(packets) }] } })],
		["/messages/draft", (_, init) => {
			if (init.method === "POST") packages.push(...JSON.parse(String(init.body)).Packages);
			return ok({ Sent: { ID: "out" } });
		}],
		["/mail/v4/messages", () => ok({ Message: { ID: "draft" } })],
	);
	return { id, key, uploads, packages };
}
