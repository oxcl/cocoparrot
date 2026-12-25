// The phone's push end to end (SELF, the real PushHub, a migrated D1, the fake Coco Auth): registering, what is pushed
// to whom and how often, the socket, what ends a phone's pushes, and GET /api/device/new. The transports themselves are
// tested in @coco/push.
import { env as testEnv, runInDurableObject, SELF } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken, fakeApiKey, fakeSessionToken } from "@coco/auth-sdk/testing";
import { noticePush } from "@coco/items";
import { CLOSE_ENDED, hubFor } from "@coco/push";
import { encryptString } from "@coco/worker-kit";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OWNER as ownerPrincipal } from "../src/keys";
import { newSince, notifyNewMail, notifyOwner, PUSH_MAX_IDLE_MS } from "../src/push";
import { upsertRows, type Row } from "../src/rows";
import type { Env } from "../src/types";

const env = testEnv as unknown as Env;
const BASE = "https://mail.cocoparrot.com";
type Auth = Record<string, string>;
type Data = Record<string, string>;
const bearer = (t: string): Auth => ({ authorization: `Bearer ${t}` });
let seq = 0;
const unique = () => `p${Date.now()}x${++seq}`;

/** A sign-in of its own (the owner's unless another user is named), which can be revoked. */
function phone(userId: number = FAKE_USERS.owner) {
	const name = unique();
	const session = `test-session-${userId}.${name}`;
	return { auth: bearer(fakeSessionToken(userId, name)), session };
}
type Phone = ReturnType<typeof phone>;

async function call(method: string, path: string, auth: Auth, body?: unknown) {
	const res = await SELF.fetch(`${BASE}${path}`, { method, headers: { "content-type": "application/json", ...auth }, body: body === undefined ? undefined : JSON.stringify(body) });
	return { status: res.status, data: (await res.json()) as any };
}
const put = (p: Phone, body: object) => call("PUT", "/api/device/push", p.auth, body);
const newMail = async (p: Phone, since?: number) => (await call("GET", `/api/device/new${since === undefined ? "" : `?since=${since}`}`, p.auth)).data as { now: number; items: Data[] };

async function member(grant: { scopes?: string[]; accounts?: number[] | null; perspective?: string } = {}) {
	const { data } = await call("POST", "/api/members", bearer(fakeAccessToken(FAKE_USERS.owner)), { username: unique(), scopes: ["read"], perspective: "human", ...grant });
	return { id: data.id as number, userId: data.authUserId as number, phone: phone(data.authUserId) };
}
const OWNER = bearer(fakeAccessToken(FAKE_USERS.owner));

async function account() {
	const email = `${unique()}@push.test`;
	const r = await env.DB.prepare("INSERT INTO accounts (email, refresh_token_enc) VALUES (?, '-') RETURNING id").bind(email).first<{ id: number }>();
	return { id: r!.id, email };
}
const row = (acc: { id: number }, id: string, more: Partial<Row> = {}): Row => ({
	account_id: acc.id, id, thread_id: `t-${id}`, internal_date: Date.now(), subject: `Subject ${id}`, from_addr: "Ann <ann@x.test>",
	to_addr: "me@x.test", snippet: `Snippet ${id}`, labels: '["INBOX","UNREAD"]', unread: 1, ...more,
});
/** Stored but not yet announced. */
const store = (r: Row) =>
	env.DB.prepare("INSERT INTO messages (account_id,id,thread_id,internal_date,subject,from_addr,to_addr,snippet,labels,unread) VALUES (?,?,?,?,?,?,?,?,?,?)")
		.bind(r.account_id, r.id, r.thread_id, r.internal_date, r.subject, r.from_addr, r.to_addr, r.snippet, r.labels, r.unread)
		.run();
/** Mail lands as every provider delivers it: stored, then announced. */
const arrive = (acc: { id: number }, ...rows: (string | Row)[]) => upsertRows(env, rows.map((r) => (typeof r === "string" ? row(acc, r) : r)));

/** FCM configured with a throwaway service account; records what is sent. `busy-…` tokens fail, `gone-…` are dead. */
async function withFcm(fn: (sent: { token: string; data: Data }[]) => Promise<void>) {
	const kp = (await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"])) as CryptoKeyPair;
	const der = new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer);
	env.FCM_SERVICE_ACCOUNT = JSON.stringify({ project_id: "test", client_email: "test@test", private_key: `-----BEGIN PRIVATE KEY-----\n${btoa(String.fromCharCode(...der))}\n-----END PRIVATE KEY-----` });
	const sent: { token: string; data: Data }[] = [];
	const realFetch = globalThis.fetch;
	const spy = vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
		const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
		if (url.startsWith("https://oauth2.googleapis.com/")) return Response.json({ access_token: "t", expires_in: 3600 });
		if (url.startsWith("https://fcm.googleapis.com/")) {
			const { message } = JSON.parse(String(init?.body));
			if (message.token.startsWith("busy-")) return new Response("busy", { status: 503 });
			if (message.token.startsWith("gone-")) return Response.json({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 });
			sent.push({ token: message.token, data: message.data });
			return Response.json({});
		}
		return realFetch(input, init);
	});
	const quiet = vi.spyOn(console, "error").mockImplementation(() => {});
	try {
		await fn(sent);
	} finally {
		spy.mockRestore();
		quiet.mockRestore();
		delete env.FCM_SERVICE_ACCOUNT;
	}
}
const fcmToken = (kind = "good") => `${kind}-${unique()}`;

const open: WebSocket[] = [];
const upgrade = (auth: Auth) => SELF.fetch(`${BASE}/api/device/push/socket`, { headers: { upgrade: "websocket", ...auth } });
async function connect(p: Phone) {
	const res = await upgrade(p.auth);
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	const got: { id: string; data: Data }[] = [];
	let closed: number | null = null, pongs = 0;
	ws.addEventListener("message", (e) => void (String(e.data) === "pong" ? pongs++ : got.push(JSON.parse(String(e.data)))));
	ws.addEventListener("close", (e) => void (closed = e.code));
	ws.accept();
	open.push(ws);
	/** Everything the server sent before this is here. */
	const settled = async () => {
		const before = pongs;
		ws.send("ping");
		await vi.waitFor(() => expect(pongs).toBe(before + 1));
	};
	return { got, settled, closed: () => closed, close: () => ws.close(1000), ids: () => got.map((m) => m.data.id), ack: (id: string) => ws.send(JSON.stringify({ ack: id })) };
}

const device = (p: Phone) => env.DB.prepare("SELECT session_id, auth_user_id, transport, token, preview FROM devices WHERE session_id = ?").bind(p.session).first<Record<string, unknown>>();

afterEach(async () => {
	for (const ws of open.splice(0)) {
		try {
			ws.close();
		} catch {
			// closed by the server
		}
	}
	await env.DB.prepare("DELETE FROM devices").run();
});

describe("registering", () => {
	it("is one row per session, checked, and says what this server can do", async () => {
		const p = phone();
		expect(await put(p, { transport: "socket" })).toEqual({ status: 200, data: { ok: true, pushTransports: ["socket", "unified"] } });
		expect(await device(p)).toEqual({ session_id: p.session, auth_user_id: 1, transport: "socket", token: null, preview: 1 });
		for (const bad of [{}, { transport: "pigeon" }, { transport: "fcm" }, { transport: "socket", token: "a-token-of-google" }, { transport: "socket", preview: "no" }]) {
			expect((await put(p, bad)).status).toBe(400);
		}
		expect(await put(p, { transport: "fcm", token: fcmToken() })).toMatchObject({ status: 409, data: { error: "push_unsupported", message: expect.any(String), pushTransports: ["socket", "unified"] } });
		expect(await device(p)).toMatchObject({ transport: "socket" }); // nothing changed
		await withFcm(async () => {
			const token = fcmToken();
			expect(await put(p, { transport: "fcm", token, preview: false })).toEqual({ status: 200, data: { ok: true, pushTransports: ["socket", "unified", "fcm"] } });
			expect(await device(p)).toMatchObject({ transport: "fcm", token, preview: 0 });
			// The same token from a new sign-in is the same phone: one row.
			const again = phone();
			expect((await put(again, { transport: "fcm", token })).status).toBe(200);
			expect([await device(p), await device(again)]).toEqual([null, expect.objectContaining({ token })]);
		});
	});

	it("is only for a signed-in phone: no cookies, API keys or agents; any grant may register", async () => {
		const body = { transport: "socket" };
		expect((await call("PUT", "/api/device/push", {}, body)).status).toBe(401);
		expect((await call("PUT", "/api/device/push", { cookie: "coco_at=test-token-1" }, body)).status).toBe(403);
		const key = (await call("POST", "/api/keys", OWNER, { name: "bot", scopes: ["read"] })).data.key;
		for (const auth of [bearer(key), bearer(fakeApiKey(FAKE_USERS.owner))]) {
			expect((await call("PUT", "/api/device/push", auth, body)).status).toBe(403);
			expect((await call("GET", "/api/device/new", auth)).status).toBe(403);
			expect((await upgrade(auth)).status).toBe(403);
		}
		const none = await member({ scopes: ["send"] });
		expect((await put(none.phone, body)).status).toBe(200);
		expect((await put(none.phone, { transport: "none" })).status).toBe(200);
	});
});

describe("new mail", () => {
	it("is one kind=item push per phone; without preview, no subject, sender or snippet; encrypted headers are decrypted", async () => {
		const acc = await account();
		await withFcm(async (sent) => {
			const [full, plain] = [phone(), phone()];
			const [t1, t2] = [fcmToken(), fcmToken()];
			await put(full, { transport: "fcm", token: t1 });
			await put(plain, { transport: "fcm", token: t2, preview: false });
			const m = row(acc, "it1", { subject: `enc:${await encryptString(env.TOKEN_ENC_KEY, "Lunch?")}` });
			await arrive(acc, m);
			const base = {
				kind: "item", app: "mail", id: `${acc.id}:it1`, container: String(acc.id), containerName: acc.email, thread: `${acc.id}:t-it1`,
				date: String(m.internal_date), unread: "true",
				data: JSON.stringify({ account_id: acc.id, account_email: acc.email, id: "it1", thread_id: "t-it1", internal_date: m.internal_date, tier: "updates" }),
			};
			expect(sent.find((s) => s.token === t1)!.data).toEqual({ ...base, title: "Lunch?", who: "Ann <ann@x.test>", snippet: "Snippet it1" });
			expect(sent.find((s) => s.token === t2)!.data).toEqual(base);
			expect(sent).toHaveLength(2);
			const log = JSON.stringify((await env.DB.prepare("SELECT * FROM push_log").all()).results);
			expect(log).not.toMatch(/Lunch|Snippet it1|ann@x/);
			expect(log).not.toContain(t1);
		});
	});

	it("goes to those who may read it and for whom it is unread as things are now", async () => {
		const acc = await account(), other = await account();
		const reader = await member({ accounts: [acc.id] });
		const outsider = await member({ accounts: [other.id] });
		const sender = await member({ scopes: ["send"], accounts: null });
		const agentLike = await member({ scopes: ["read", "seen"], accounts: null, perspective: "agent" });
		await withFcm(async (sent) => {
			const phones = [phone(), reader.phone, outsider.phone, sender.phone, agentLike.phone];
			const tokens = phones.map(() => fcmToken());
			for (const [i, p] of phones.entries()) await put(p, { transport: "fcm", token: tokens[i] });
			const got = () => sent.splice(0).map((s) => `${tokens.indexOf(s.token)} ${s.data.id.split(":")[1]}`).sort();

			await arrive(acc, "a");
			expect(got()).toEqual(["0 a", "1 a", "4 a"]);

			// Already read on the mailbox by the time it is announced: only the login with its own unread hears of it.
			await arrive(acc, row(acc, "read", { unread: 0 }));
			expect(got()).toEqual(["4 read"]);
			// Seen by the agent-like login before a repeated announcement, moved out of the inbox, or deleted: nothing.
			const late = [row(acc, "seen"), row(acc, "moved"), row(acc, "gone")];
			for (const r of late) await store(r.id === "moved" ? { ...r, labels: '["ARCHIVE"]' } : r);
			await env.DB.prepare("INSERT INTO person_seen (person_id, account_id, msg_id) VALUES (?,?,'seen')").bind(agentLike.id, acc.id).run();
			await env.DB.prepare("DELETE FROM messages WHERE account_id = ? AND id = 'gone'").bind(acc.id).run();
			await notifyNewMail(env, acc.id, late);
			expect(got()).toEqual(["0 seen", "1 seen"]);
		});
	});

	it("is pushed once per phone, also when announced twice at once; a failed send may be repeated", async () => {
		const acc = await account();
		await withFcm(async (sent) => {
			const good = phone(), busy = phone(), token = fcmToken(), flaky = fcmToken("busy");
			await put(good, { transport: "fcm", token });
			await put(busy, { transport: "fcm", token: flaky });
			const m = row(acc, "once");
			await store(m);
			await Promise.all([notifyNewMail(env, acc.id, [m, m]), notifyNewMail(env, acc.id, [m])]);
			expect(sent).toHaveLength(1);
			// The busy phone's push failed, so nothing says it has had it.
			expect((await env.DB.prepare("SELECT session_id FROM pushed").all()).results).toEqual([{ session_id: good.session }]);
			await put(busy, { transport: "fcm", token: fcmToken() });
			await notifyNewMail(env, acc.id, [m]);
			expect(sent).toHaveLength(2);
			await Promise.all([1, 2, 3].map(() => notifyNewMail(env, acc.id, [m])));
			expect(sent).toHaveLength(2);
		});
	});

	it("sends at most 5 per phone for one batch, and nothing for mail that isn't new", async () => {
		const acc = await account(), p = phone();
		await put(p, { transport: "socket" });
		await arrive(acc, row(acc, "old", { internal_date: Date.now() - 3_600_000 }));
		await arrive(acc, ..."abcdefg".split(""));
		const s = await connect(p);
		await s.settled();
		expect(s.got).toHaveLength(5);
	});

	it("skips phones silent for 30 days; a dead FCM token is forgotten", async () => {
		const acc = await account();
		await withFcm(async (sent) => {
			const silent = phone(), dead = phone();
			await put(silent, { transport: "fcm", token: fcmToken() });
			await put(dead, { transport: "fcm", token: fcmToken("gone") });
			await env.DB.prepare("UPDATE devices SET last_seen = ? WHERE session_id = ?").bind(Date.now() - PUSH_MAX_IDLE_MS - 1, silent.session).run();
			await arrive(acc, "x");
			expect(sent).toEqual([]);
			expect([await device(dead), await device(silent)]).toEqual([null, expect.anything()]);
			// Any call with the session counts as life again.
			expect((await call("GET", "/api/me", silent.auth)).status).toBe(200);
			await vi.waitFor(async () => expect((await env.DB.prepare("SELECT last_seen FROM devices WHERE session_id = ?").bind(silent.session).first<{ last_seen: number }>())!.last_seen).toBeGreaterThan(Date.now() - 60_000));
			await arrive(acc, "y");
			expect(sent).toHaveLength(1);
		});
	});

	it("works for socket phones without a Firebase key, which only stops the fcm ones", async () => {
		const acc = await account(), sock = phone(), google = phone(), token = fcmToken();
		await put(sock, { transport: "socket" });
		await withFcm(async () => void (await put(google, { transport: "fcm", token })));
		const quiet = vi.spyOn(console, "error").mockImplementation(() => {});
		try {
			await arrive(acc, "n");
		} finally {
			quiet.mockRestore();
		}
		const s = await connect(sock);
		await vi.waitFor(() => expect(s.ids()).toEqual([`${acc.id}:n`]));
		expect(await device(google)).toMatchObject({ token }); // kept for when the key is back
	});
});

describe("the push socket", () => {
	it("opens only for a session that chose it", async () => {
		const p = phone();
		expect((await upgrade(p.auth)).status).toBe(409);
		await put(p, { transport: "none" });
		expect(await (await upgrade(p.auth)).json()).toMatchObject({ error: "push_not_registered" });
		await put(p, { transport: "socket" });
		expect((await SELF.fetch(`${BASE}/api/device/push/socket`, { headers: p.auth })).status).toBe(426);
		expect((await upgrade({})).status).toBe(401);
		expect((await upgrade(phone().auth)).status).toBe(409);
		await (await connect(p)).settled();
	});

	it("answers a phone that hangs up, and leaves nothing behind for one that let go", async () => {
		const acc = await account(), p = phone();
		await put(p, { transport: "socket" });
		const s = await connect(p);
		s.close();
		await vi.waitFor(() => expect(s.closed()).not.toBeNull());
		await arrive(acc, "waits"); // sets the queue's expiry alarm
		const hub = hubFor(env, p.session);
		expect(await runInDurableObject(hub, (_, state) => state.storage.getAlarm())).not.toBeNull();
		await put(p, { transport: "none" });
		expect(await runInDurableObject(hub, (_, state) => state.storage.getAlarm())).toBeNull();
	});

	it("keeps mail for a phone that is away until it is acked", async () => {
		const acc = await account(), p = phone();
		await put(p, { transport: "socket" });
		await arrive(acc, "kept");
		const first = await connect(p);
		await vi.waitFor(() => expect(first.got).toHaveLength(1));
		expect(first.got[0].data).toMatchObject({ kind: "item", title: "Subject kept" });
		const second = await connect(p);
		await vi.waitFor(() => expect(second.got).toEqual(first.got));
		second.ack(second.got[0].id);
		await second.settled();
		const third = await connect(p);
		await third.settled();
		expect(third.got).toEqual([]);
	});

	it("does not deliver later what was read, moved, deleted or taken away meanwhile", async () => {
		const acc = await account(), lost = await account();
		const m = await member({ accounts: [acc.id, lost.id] });
		await put(m.phone, { transport: "socket" });
		await arrive(acc, "read", "archived", "deleted", "still");
		await arrive(lost, "lost");
		await env.DB.batch([
			env.DB.prepare("UPDATE messages SET unread = 0 WHERE account_id = ? AND id = 'read'").bind(acc.id),
			env.DB.prepare("UPDATE messages SET labels = '[\"ARCHIVE\"]' WHERE account_id = ? AND id = 'archived'").bind(acc.id),
			env.DB.prepare("DELETE FROM messages WHERE account_id = ? AND id = 'deleted'").bind(acc.id),
			// Not through the API, so only the check at the connection can catch it.
			env.DB.prepare("UPDATE people SET accounts = ? WHERE id = ?").bind(JSON.stringify([acc.id]), m.id),
		]);
		const s = await connect(m.phone);
		await s.settled();
		expect(s.ids()).toEqual([`${acc.id}:still`]);
	});

	it("owner notices go to the owner's phones only, over either transport", async () => {
		const m = await member({ accounts: null });
		const sock = phone(), google = phone(), token = fcmToken(), theirs = fcmToken();
		await put(sock, { transport: "socket" });
		await withFcm(async (sent) => {
			await put(google, { transport: "fcm", token });
			await put(m.phone, { transport: "fcm", token: theirs });
			await notifyOwner(env, noticePush("mail", "storage", "full"));
			expect(sent).toEqual([{ token, data: { kind: "notice", app: "mail", notice: "storage", message: "full" } }]);
		});
		const s = await connect(sock);
		await vi.waitFor(() => expect(s.got.map((x) => x.data)).toEqual([noticePush("mail", "storage", "full")]));
	});
});

describe("what ends a phone's pushes", () => {
	it("letting go or choosing another way closes the socket and forgets what waited", async () => {
		const acc = await account(), p = phone();
		await put(p, { transport: "socket" });
		const s = await connect(p);
		await arrive(acc, "one");
		await put(p, { transport: "socket" }); // the same again changes nothing
		await s.settled();
		expect(s.closed()).toBeNull();
		await put(p, { transport: "none" });
		await vi.waitFor(() => expect(s.closed()).toBe(CLOSE_ENDED));
		await arrive(acc, "two");
		await put(p, { transport: "socket" });
		const again = await connect(p);
		await again.settled();
		expect(again.got).toEqual([]);
	});

	it("a session that ended elsewhere: dropped at the next mail, which it never gets", async () => {
		const acc = await account(), gone = phone(), kept = phone();
		for (const p of [gone, kept]) await put(p, { transport: "socket" });
		const [sGone, sKept] = [await connect(gone), await connect(kept)];
		await env.AUTH.logout(gone.session);
		await arrive(acc, "private");
		await vi.waitFor(() => expect(sGone.closed()).toBe(CLOSE_ENDED));
		await vi.waitFor(() => expect(sKept.got).toHaveLength(1));
		expect(sGone.got).toEqual([]);
		expect([await device(gone), await device(kept)]).toEqual([null, expect.anything()]);
	});

	it("disabling a person or resetting their password: at once", async () => {
		for (const [method, path] of [["DELETE", ""], ["POST", "/password"]]) {
			const m = await member();
			await put(m.phone, { transport: "socket" });
			const s = await connect(m.phone);
			expect((await call(method, `/api/members/${m.id}${path}`, OWNER)).status).toBe(200);
			await vi.waitFor(() => expect(s.closed()).toBe(CLOSE_ENDED));
			expect(await device(m.phone)).toBeNull();
		}
	});

	it("a user disabled or without the mail app in Coco Auth: at the next mail", async () => {
		const acc = await account(), off = await member(), out = await member();
		await put(off.phone, { transport: "socket" });
		await put(out.phone, { transport: "socket" });
		await arrive(acc, "before");
		const actor = { userId: FAKE_USERS.owner } as never;
		await env.AUTH.updateUser(actor, off.userId, { disabled: true });
		await env.AUTH.updateUser(actor, out.userId, { apps: ["messenger"] });
		await arrive(acc, "after");
		expect([await device(off.phone), await device(out.phone)]).toEqual([null, expect.anything()]);
		// Nothing that waited survives for the one who may only not use mail now.
		await env.AUTH.updateUser(actor, out.userId, { apps: ["mail"] });
		const s = await connect(out.phone);
		await s.settled();
		expect(s.got).toEqual([]);
	});

	it("a smaller grant or a removed account takes its waiting mail with it", async () => {
		const a = await account(), b = await account(), m = await member({ accounts: [a.id, b.id] }), mine = phone();
		await put(m.phone, { transport: "socket" });
		await put(mine, { transport: "socket" });
		const waiting = async (p: Phone) => {
			const s = await connect(p);
			await s.settled();
			return s.ids().sort();
		};
		await arrive(a, "a1");
		await arrive(b, "b1");
		await call("PATCH", `/api/members/${m.id}`, OWNER, { accounts: [a.id] });
		await call("PATCH", `/api/members/${m.id}`, OWNER, { accounts: [a.id, b.id] }); // what went stays gone
		expect(await waiting(m.phone)).toEqual([`${a.id}:a1`]);
		expect((await call("DELETE", `/api/accounts/${a.id}`, OWNER)).status).toBe(200);
		expect(await waiting(m.phone)).toEqual([]);
		expect(await waiting(mine)).toEqual([`${b.id}:b1`]);
		await call("PATCH", `/api/members/${m.id}`, OWNER, { scopes: ["send"] });
		await arrive(b, "b2");
		await call("PATCH", `/api/members/${m.id}`, OWNER, { scopes: ["read"] });
		expect(await waiting(m.phone)).toEqual([]);
	});
});

describe("GET /api/device/new", () => {
	it("gives only the time first, then what arrived since, as pushes, oldest first", async () => {
		const acc = await account(), p = phone();
		await arrive(acc, "earlier");
		const start = await newMail(p);
		expect(start).toEqual({ now: expect.any(Number), items: [] });
		await arrive(acc, "n1");
		await arrive(acc, row(acc, "n2", { internal_date: Date.now() - 60_000 })); // stored later, dated earlier
		await arrive(acc, row(acc, "read", { unread: 0 }), row(acc, "sent", { labels: '["SENT"]' }), row(acc, "backfill", { internal_date: Date.now() - 86_400_000 }));
		const next = await newMail(p, start.now);
		expect(next.items.map((i) => i.id)).toEqual([`${acc.id}:n1`, `${acc.id}:n2`]);
		expect(next.items[0]).toMatchObject({ kind: "item", app: "mail", title: "Subject n1", who: "Ann <ann@x.test>", snippet: "Snippet n1", unread: "true", containerName: acc.email });
		expect((await newMail(p, next.now)).items).toEqual([]);
		// Reading a row again (a re-sync) is not an arrival.
		await arrive(acc, "n1");
		expect((await newMail(p, next.now)).items).toEqual([]);
		// The phone chose no previews.
		await put(p, { transport: "none", preview: false });
		const quiet = (await newMail(p, start.now)).items;
		expect(quiet).toHaveLength(2);
		expect(JSON.stringify(quiet)).not.toMatch(/Subject|Snippet|ann@x/);
	});

	it("pages through more than 20 without losing any", async () => {
		const acc = await account(), p = phone();
		const { now } = await newMail(p);
		await arrive(acc, ...Array.from({ length: 45 }, (_, i) => `m${String(i).padStart(2, "0")}`));
		const seen: string[] = [];
		let since = now;
		for (const size of [20, 20, 5, 0]) {
			const page = await newMail(p, since);
			expect(page.items).toHaveLength(size);
			seen.push(...page.items.map((i) => i.id));
			since = page.now;
		}
		expect(new Set(seen).size).toBe(45);
	});

	it("shows each login only what it may read, unread from its own point of view", async () => {
		const acc = await account(), hidden = await account();
		const m = await member({ scopes: ["read", "seen"], accounts: [acc.id], perspective: "agent" });
		const sender = await member({ scopes: ["send"], accounts: null });
		const [first, none] = [await newMail(m.phone), await newMail(sender.phone)];
		await arrive(acc, row(acc, "mine", { unread: 0 }), row(acc, "seen"));
		await arrive(hidden, "no");
		await call("POST", `/api/messages/${acc.id}/seen/seen`, m.phone.auth, { seen: true });
		expect((await newMail(m.phone, first.now)).items.map((i) => i.id)).toEqual([`${acc.id}:mine`]);
		expect((await newMail(sender.phone, none.now)).items).toEqual([]);
	});

	it("misses nothing stored in the same millisecond as the time it gave", async () => {
		const acc = await account(), p = phone();
		for (let i = 0; i < 25; i++) {
			const { now } = await newMail(p);
			await arrive(acc, `i${i}`);
			expect((await newMail(p, now)).items.map((x) => x.id)).toEqual([`${acc.id}:i${i}`]);
		}
		for (let i = 0; i < 100; i++) {
			const { now } = await newSince(env, ownerPrincipal("o"), true, null);
			await store(row(acc, `d${i}`));
			expect((await newSince(env, ownerPrincipal("o"), true, now)).items.map((x) => x.id)).toContain(`${acc.id}:d${i}`);
		}
	});

	it("checks since", async () => {
		expect((await call("GET", "/api/device/new?since=yesterday", phone().auth)).status).toBe(400);
	});
});
