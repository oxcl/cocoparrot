// The MailAccounts entrypoint (Coco Calendar's way to Google and Outlook calendars): who gets which account, and that a
// provider token can only ever go to the calendar APIs.
import { createExecutionContext, env } from "cloudflare:test";
import { FAKE_USERS } from "@coco/auth-sdk/testing";
import type { ProviderRequest } from "@coco/calendar-sdk";
import { encryptString } from "@coco/worker-kit";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MailAccounts } from "../src";
import { providerUrl } from "../src/calendar-rpc";
import type { Env } from "../src/types";

const mail = new MailAccounts(createExecutionContext(), env as unknown as Env);
const GOOGLE = "openid https://mail.google.com/ https://www.googleapis.com/auth/calendar https://www.googleapis.com/auth/tasks";
const MICROSOFT = "Mail.ReadWrite Calendars.ReadWrite Calendars.ReadWrite.Shared";
const { owner, alice, bob, dora, tina } = FAKE_USERS;
let seq = 0;

async function account(provider: string, scopes: string, status = "ok") {
	const email = `cal${++seq}@${provider}.test`;
	const refresh = await encryptString(env.TOKEN_ENC_KEY, `refresh-${email}`);
	const r = await env.DB.prepare("INSERT INTO mail_accounts (email, provider, scopes, status, refresh_token_enc) VALUES (?, ?, ?, ?, ?) RETURNING id").bind(email, provider, scopes, status, refresh).first<{ id: number }>();
	return { id: r!.id, email };
}
const grant = (userId: number, scopes: string[], accounts: number[] | null) =>
	env.DB.prepare("INSERT INTO mail_people (auth_user_id, kind, scopes, accounts, perspective, created_at) VALUES (?, 'member', ?, ?, 'agent', 0) ON CONFLICT(auth_user_id) DO UPDATE SET scopes=excluded.scopes, accounts=excluded.accounts")
		.bind(userId, JSON.stringify(scopes), accounts && JSON.stringify(accounts))
		.run();
const get = (path: string, extra: Partial<ProviderRequest> = {}): ProviderRequest => ({ method: "GET", path, ...extra });

/** Every outgoing request: token refreshes are answered by `refresh`, the rest by `answer`. */
let calls: { url: string; init: RequestInit; headers: Headers }[];
let refresh: () => Response;
let answer: () => Response;
const apiCalls = () => calls.filter((c) => !c.url.includes("/token"));

beforeEach(() => {
	calls = [];
	refresh = () => Response.json({ access_token: "secret-token", expires_in: 3600 });
	answer = () => Response.json({ items: [] });
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init = {}) => {
		const url = String(input);
		calls.push({ url, init, headers: new Headers(init.headers) });
		return url.includes("/token") ? refresh() : answer();
	});
});
afterEach(async () => {
	vi.restoreAllMocks();
	await env.DB.prepare("DELETE FROM mail_people").run();
});

describe("calendarAccounts", () => {
	it("gives the owner every account that has the calendar permission", async () => {
		const g = await account("google", GOOGLE);
		const m = await account("microsoft", MICROSOFT);
		const full = await account("microsoft", "https://graph.microsoft.com/Calendars.ReadWrite", "needs_reconnect");
		const without = [
			await account("microsoft", "openid User.Read Mail.ReadWrite Mail.Send"),
			await account("microsoft", "Calendars.ReadWrite.Shared"),
			await account("google", "https://mail.google.com/ https://www.googleapis.com/auth/calendar.readonly"),
			await account("imap", GOOGLE),
		];
		const list = await mail.calendarAccounts(owner);
		expect(list).toEqual(expect.arrayContaining([
			{ ...g, provider: "google", ok: true },
			{ ...m, provider: "microsoft", ok: true },
			{ ...full, provider: "microsoft", ok: false },
		]));
		for (const a of without) expect(list.some((x) => x.id === a.id)).toBe(false);
	});

	it("gives a member only the granted accounts, and only with the read scope", async () => {
		const mine = await account("google", GOOGLE);
		const other = await account("google", GOOGLE);
		await grant(alice, ["read"], [mine.id]);
		expect((await mail.calendarAccounts(alice)).map((a) => a.id)).toEqual([mine.id]);
		await grant(alice, ["read"], null);
		expect((await mail.calendarAccounts(alice)).map((a) => a.id)).toEqual(expect.arrayContaining([mine.id, other.id]));
		await grant(alice, ["organize", "send"], [mine.id]);
		expect(await mail.calendarAccounts(alice)).toEqual([]);
	});

	it("is empty for disabled and unknown users, users without mail and users never granted anything, and creates no row", async () => {
		await account("google", GOOGLE);
		for (const id of [bob, dora]) await grant(id, ["read", "organize"], null);
		for (const id of [bob, dora, 999, tina]) expect(await mail.calendarAccounts(id)).toEqual([]);
		expect(await env.DB.prepare("SELECT 1 FROM mail_people WHERE auth_user_id IN (999, ?)").bind(tina).first()).toBeNull();
	});
});

describe("ownAddresses", () => {
	async function all() {
		const g = await account("google", "https://mail.google.com/");
		const imap = await account("imap", "");
		const proton = await account("proton", "");
		const domain = await env.DB.prepare("INSERT INTO mail_accounts (email, provider, scopes, refresh_token_enc) VALUES (?, 'domain', '', '') RETURNING id").bind(`own${++seq}.test`).first<{ id: number }>();
		const alias = `me@own${seq}.test`;
		await env.DB.prepare("INSERT INTO mail_aliases (account_id, address) VALUES (?, ?)").bind(domain!.id, alias).run();
		return { g, imap, proton, domain: { id: domain!.id, email: alias } };
	}

	it("has the address of every account and every alias of an own domain, not the domain itself", async () => {
		const a = await all();
		const list = await mail.ownAddresses(owner);
		expect(list).toEqual(expect.arrayContaining([a.g.email, a.imap.email, a.proton.email, a.domain.email]));
		expect(list.every((x) => x.includes("@"))).toBe(true);
	});

	it("gives a member only those of granted accounts, and others nothing", async () => {
		const a = await all();
		await grant(alice, ["read"], [a.imap.id, a.domain.id]);
		expect((await mail.ownAddresses(alice)).sort()).toEqual([a.imap.email, a.domain.email].sort());
		await grant(alice, ["send"], [a.imap.id]);
		for (const id of [alice, bob, dora, 999, tina]) expect(await mail.ownAddresses(id)).toEqual([]);
	});
});

describe("calendarRequest: who may", () => {
	it("refuses users without access before anything goes out", async () => {
		const a = await account("google", GOOGLE);
		for (const id of [bob, dora]) await grant(id, ["read", "organize"], null);
		for (const id of [bob, dora, 999, tina]) expect(await mail.calendarRequest(id, a.id, get("users/me/calendarList"))).toMatchObject({ status: 403, error: expect.any(String) });
		expect(calls).toEqual([]);
	});

	it("answers the same 404 for foreign, missing, mail-only and other providers' accounts", async () => {
		const mine = await account("google", GOOGLE);
		const foreign = await account("google", GOOGLE);
		const mailOnly = await account("microsoft", "Mail.ReadWrite");
		const imap = await account("imap", GOOGLE);
		await grant(alice, ["read", "organize"], [mine.id, mailOnly.id]);
		const none = { error: "no such account with calendar access", status: 404 };
		for (const id of [foreign.id, 987654, mailOnly.id]) expect(await mail.calendarRequest(alice, id, get("me/calendars"))).toEqual(none);
		for (const id of [mailOnly.id, imap.id]) expect(await mail.calendarRequest(owner, id, get("me/calendars"))).toEqual(none);
		expect(calls).toEqual([]);
	});

	it("lets a reader read, and needs organize to change anything", async () => {
		const a = await account("google", GOOGLE);
		await grant(alice, ["read"], [a.id]);
		expect(await mail.calendarRequest(alice, a.id, get("users/me/calendarList"))).toEqual({ status: 200, body: { items: [] } });
		for (const method of ["POST", "PATCH"] as const) expect(await mail.calendarRequest(alice, a.id, { method, path: "calendars/primary/events", body: {} })).toMatchObject({ status: 403 });
		expect(apiCalls()).toHaveLength(1);
		await grant(alice, ["read", "organize"], [a.id]);
		expect(await mail.calendarRequest(alice, a.id, { method: "PATCH", path: "calendars/primary/events/1", body: {} })).toMatchObject({ status: 200 });
	});
});

describe("calendarRequest: the call", () => {
	it("sends one request with the account's token, JSON and only the safe headers, following no redirect", async () => {
		const a = await account("google", GOOGLE);
		const r = await mail.calendarRequest(owner, a.id, {
			method: "PATCH",
			path: "calendars/a%23b%40group.v.calendar.google.com/events/1?sendUpdates=all",
			body: { attendees: [] },
			headers: { Prefer: "x", "If-Match": '"e"', accept: "application/json", Authorization: "Bearer evil", Host: "evil.test", "X-HTTP-Method-Override": "DELETE" },
		});
		expect(r).toEqual({ status: 200, body: { items: [] } });
		const [c, ...more] = apiCalls();
		expect(more).toEqual([]);
		expect(c.url).toBe("https://www.googleapis.com/calendar/v3/calendars/a%23b%40group.v.calendar.google.com/events/1?sendUpdates=all");
		expect(c.init).toMatchObject({ method: "PATCH", redirect: "manual", body: '{"attendees":[]}', signal: expect.any(AbortSignal) });
		expect(Object.fromEntries(c.headers)).toEqual({ authorization: "Bearer secret-token", "content-type": "application/json", prefer: "x", "if-match": '"e"', accept: "application/json" });
	});

	it("calls Graph with a Microsoft account, also with Graph's own next link", async () => {
		const a = await account("microsoft", MICROSOFT);
		const next = "https://graph.microsoft.com/v1.0/me/calendars('AAMk%3D')/calendarView/delta?$deltatoken=abc%2F..%2Fd";
		await mail.calendarRequest(owner, a.id, get("me/calendars?$top=50"));
		await mail.calendarRequest(owner, a.id, get(next));
		expect(apiCalls().map((c) => c.url)).toEqual(["https://graph.microsoft.com/v1.0/me/calendars?$top=50", next]);
		expect(apiCalls()[0].headers.get("authorization")).toBe("Bearer secret-token");
	});

	it("passes provider errors, redirects and empty answers on as they are", async () => {
		const a = await account("google", GOOGLE);
		const ask = () => mail.calendarRequest(owner, a.id, get("users/me/calendarList"));
		answer = () => Response.json({ error: { code: 410 } }, { status: 410 });
		expect(await ask()).toEqual({ status: 410, body: { error: { code: 410 } } });
		answer = () => new Response(null, { status: 302, headers: { location: "https://evil.test/" } });
		expect(await ask()).toEqual({ status: 302, body: null });
		answer = () => new Response(null, { status: 204 });
		expect(await ask()).toEqual({ status: 204, body: null });
		answer = () => new Response("<html>", { status: 503 });
		expect(await ask()).toEqual({ status: 503, body: null });
		expect(apiCalls()).toHaveLength(4);
	});

	it("reports a timeout and a lost connection without details", async () => {
		const a = await account("google", GOOGLE);
		const ask = () => mail.calendarRequest(owner, a.id, get("users/me/calendarList"));
		answer = () => { throw new DOMException("timed out", "TimeoutError"); };
		expect(await ask()).toEqual({ error: "the provider did not answer in time", status: 504 });
		answer = () => { throw new Error("lost while sending secret-token"); };
		expect(await ask()).toEqual({ error: "could not reach the provider", status: 502 });
	});

	it("answers 401 when the provider refuses the refresh, and marks the account", async () => {
		for (const [provider, scopes, path] of [["google", GOOGLE, "users/me/calendarList"], ["microsoft", MICROSOFT, "me/calendars"]]) {
			const a = await account(provider, scopes);
			refresh = () => Response.json({ error: "invalid_grant" }, { status: 400 });
			const reconnect = { error: "the account has to be connected again in Coco Mail", status: 401 };
			expect(await mail.calendarRequest(owner, a.id, get(path))).toEqual(reconnect);
			expect((await mail.calendarAccounts(owner)).find((x) => x.id === a.id)!.ok).toBe(false);
			const before = calls.length;
			expect(await mail.calendarRequest(owner, a.id, get(path))).toEqual(reconnect);
			expect(calls).toHaveLength(before); // a dead account isn't tried again
		}
		expect(apiCalls()).toEqual([]);
	});

	it("answers 502 when the sign-in fails for another reason, leaving the account connected", async () => {
		const a = await account("google", GOOGLE);
		refresh = () => new Response("oops", { status: 500 });
		expect(await mail.calendarRequest(owner, a.id, get("users/me/calendarList"))).toEqual({ error: "could not sign in to the provider", status: 502 });
		expect((await mail.calendarAccounts(owner)).find((x) => x.id === a.id)!.ok).toBe(true);
	});

	it("refuses a path that escapes, and other methods, before a token is fetched", async () => {
		const a = await account("microsoft", MICROSOFT);
		expect(await mail.calendarRequest(owner, a.id, get("me/calendar/../messages"))).toMatchObject({ status: 400 });
		expect(await mail.calendarRequest(owner, a.id, { method: "DELETE" as "GET", path: "me/events/1" })).toMatchObject({ status: 400 });
		expect(calls).toEqual([]);
	});
});

describe("providerUrl", () => {
	const escapes = (own: string) => [
		"https://evil.test/", "http://evil.test/", "//evil.test/x", "\\\\evil.test\\x", "/\\evil.test", "\t//evil.test", "ht\ntps://evil.test/",
		"javascript:alert(1)", "https://", `${own}.evil.test/`, `${own.replace("https:", "http:")}/`, `${own}:8443/`, `https://evil.test@${own.slice(8)}/`,
		"/", "..", "../x", "%2e%2e/x", "%2E./x", ".%2e\\x", "..\\..\\x",
	];

	it("keeps Google calls under /calendar/v3/", () => {
		const own = "https://www.googleapis.com";
		for (const p of [
			...escapes(own), "/gmail/v1/users/me/messages", "/calendar/v3", "/calendar/v3evil/x", "calendars/../../../drive/v3/files", "calendars/%2e%2e/%2e%2e/%2e%2e/drive/v3/files",
			"calendars/..%2f..%2f..%2fdrive", "calendars/%252e%252e%252f..%252fdrive", "calendars/..%5c..%5cdrive", `${own}/drive/v3/files`, "https://user:pw@www.googleapis.com/calendar/v3/x", "calendars/en.uk#holiday@group.v.calendar.google.com/events",
		]) expect(providerUrl("google", p), p).toBeNull();
		expect(providerUrl("google", "users/me/calendarList?pageToken=..%2F..")).toBe(`${own}/calendar/v3/users/me/calendarList?pageToken=..%2F..`);
		expect(providerUrl("google", `${own}/calendar/v3/colors`)).toBe(`${own}/calendar/v3/colors`);
		expect(providerUrl("google", "calendars/a..b%40x.test/events")).toBe(`${own}/calendar/v3/calendars/a..b%40x.test/events`);
	});

	it("keeps Graph calls on the user's calendar resources", () => {
		const own = "https://graph.microsoft.com";
		for (const p of [
			...escapes(own), "me", "me/", "me/messages", "me/drive/root", "me/calendarsx", "me/eventsource", "me/calendar/../messages", "me/calendar/%2e%2e/messages", "me/calendar\\..\\messages",
			"me/calendar/..%2fmessages", "me/calendar%2f..%2fmessages", "me//calendar", "users/x@y.z/calendar", "$batch", `${own}/beta/me/calendars`, `${own}/v1.0/me/messages`,
		]) expect(providerUrl("microsoft", p), p).toBeNull();
		for (const p of ["me/calendar", "me/calendar/events", "me/calendars/AA%2FB%3D/events", "me/calendarView/delta?startDateTime=2026-01-01", "me/calendarGroups", "me/events/1/accept"])
			expect(providerUrl("microsoft", p)).toBe(`${own}/v1.0/${p}`);
	});
});
