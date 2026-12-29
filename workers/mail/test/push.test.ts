// The phone's push end to end (SELF, the real PushHub, a migrated D1, the fake Coco Auth): registering, what is pushed
// to whom and how often, the socket, what ends a phone's pushes, and GET /api/device/new. The transports themselves are
// tested in @coco/push.
import { env as testEnv, runInDurableObject, SELF } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken, fakeApiKey, fakeSessionToken } from "@coco/auth-sdk/testing";
import { noticePush } from "@coco/items";
import { CLOSE_ENDED, hubFor } from "@coco/push";
import { capturePushes, pushToken } from "@coco/push/testing";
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
	const r = await env.DB.prepare("INSERT INTO mail_accounts (email, refresh_token_enc) VALUES (?, '-') RETURNING id").bind(email).first<{ id: number }>();
	return { id: r!.id, email };
}
const row = (acc: { id: number }, id: string, more: Partial<Row> = {}): Row => ({
	account_id: acc.id, id, thread_id: `t-${id}`, internal_date: Date.now(), subject: `Subject ${id}`, from_addr: "Ann <ann@x.test>",
	to_addr: "me@x.test", snippet: `Snippet ${id}`, labels: '["INBOX","UNREAD"]', unread: 1, ...more,
});
/** Stored but not yet announced. */
const store = (r: Row) =>
	env.DB.prepare("INSERT INTO mail_messages (account_id,id,thread_id,internal_date,subject,from_addr,to_addr,snippet,labels,unread) VALUES (?,?,?,?,?,?,?,?,?,?)")
		.bind(r.account_id, r.id, r.thread_id, r.internal_date, r.subject, r.from_addr, r.to_addr, r.snippet, r.labels, r.unread)
		.run();
/** Mail lands as every provider delivers it: stored, then announced. */
const arrive = (acc: { id: number }, ...rows: (string | Row)[]) => upsertRows(env, rows.map((r) => (typeof r === "string" ? row(acc, r) : r)));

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

const device = (p: Phone) => env.DB.prepare("SELECT session_id, auth_user_id, transport, token, preview FROM mail_devices WHERE session_id = ?").bind(p.session).first<Record<string, unknown>>();

afterEach(async () => {
	for (const ws of open.splice(0)) {
		try {
			ws.close();
		} catch {
			// closed by the server
		}
	}
	await env.DB.prepare("DELETE FROM mail_devices").run();
});

describe("registering", () => {
	it("is one row per session, checked, and says what this server can do", async () => {
		const p = phone();
		expect(await put(p, { transport: "socket" })).toEqual({ status: 200, data: { ok: true, pushTransports: ["socket", "unified"] } });
		expect(await device(p)).toEqual({ session_id: p.session, auth_user_id: 1, transport: "socket", token: null, preview: 1 });
		for (const bad of [{}, { transport: "pigeon" }, { transport: "unified" }, { transport: "fcm", token: "a-token-of-google" }, { transport: "socket", token: pushToken() }, { transport: "socket", preview: "no" }]) {
			expect((await put(p, bad)).status).toBe(400);
		}
		expect(await device(p)).toMatchObject({ transport: "socket" }); // nothing changed
		const token = pushToken();
		expect(await put(p, { transport: "unified", token, preview: false })).toEqual({ status: 200, data: { ok: true, pushTransports: ["socket", "unified"] } });
		expect(await device(p)).toMatchObject({ transport: "unified", token, preview: 0 });
		// The same address from a new sign-in is the same phone: one row.
		const again = phone();
		expect((await put(again, { transport: "unified", token })).status).toBe(200);
		expect([await device(p), await device(again)]).toEqual([null, expect.objectContaining({ token })]);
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
		await capturePushes(async (sent) => {
			const [full, plain] = [phone(), phone()];
			const [t1, t2] = [pushToken(), pushToken()];
			await put(full, { transport: "unified", token: t1 });
			await put(plain, { transport: "unified", token: t2, preview: false });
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
			const log = JSON.stringify((await env.DB.prepare("SELECT * FROM mail_push_log").all()).results);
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
		await capturePushes(async (sent) => {
			const phones = [phone(), reader.phone, outsider.phone, sender.phone, agentLike.phone];
			const tokens = phones.map(() => pushToken());
			for (const [i, p] of phones.entries()) await put(p, { transport: "unified", token: tokens[i] });
			const got = () => sent.splice(0).map((s) => `${tokens.indexOf(s.token)} ${s.data.id.split(":")[1]}`).sort();

			await arrive(acc, "a");
			expect(got()).toEqual(["0 a", "1 a", "4 a"]);

			// Already read on the mailbox by the time it is announced: only the login with its own unread hears of it.
			await arrive(acc, row(acc, "read", { unread: 0 }));
			expect(got()).toEqual(["4 read"]);
			// Seen by the agent-like login before a repeated announcement, moved out of the inbox, or deleted: nothing.
			const late = [row(acc, "seen"), row(acc, "moved"), row(acc, "gone")];
			for (const r of late) await store(r.id === "moved" ? { ...r, labels: '["ARCHIVE"]' } : r);
			await env.DB.prepare("INSERT INTO mail_person_seen (person_id, account_id, msg_id) VALUES (?,?,'seen')").bind(agentLike.id, acc.id).run();
			await env.DB.prepare("DELETE FROM mail_messages WHERE account_id = ? AND id = 'gone'").bind(acc.id).run();
			await notifyNewMail(env, acc.id, late);
			expect(got()).toEqual(["0 seen", "1 seen"]);
		});
	});

	it("is pushed once per phone, also when announced twice at once; a failed send may be repeated", async () => {
		const acc = await account();
		await capturePushes(async (sent) => {
			const good = phone(), busy = phone(), token = pushToken(), flaky = pushToken(`busy-${unique()}`);
			await put(good, { transport: "unified", token });
			await put(busy, { transport: "unified", token: flaky });
			const m = row(acc, "once");
			await store(m);
			await Promise.all([notifyNewMail(env, acc.id, [m, m]), notifyNewMail(env, acc.id, [m])]);
			expect(sent).toHaveLength(1);
			// The busy phone's push failed, so nothing says it has had it.
			expect((await env.DB.prepare("SELECT session_id FROM mail_pushed").all()).results).toEqual([{ session_id: good.session }]);
			await put(busy, { transport: "unified", token: pushToken() });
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

	it("skips phones silent for 30 days; an address that is gone is forgotten", async () => {
		const acc = await account();
		await capturePushes(async (sent) => {
			const silent = phone(), dead = phone();
			await put(silent, { transport: "unified", token: pushToken() });
			await put(dead, { transport: "unified", token: pushToken(`gone-${unique()}`) });
			await env.DB.prepare("UPDATE mail_devices SET last_seen = ? WHERE session_id = ?").bind(Date.now() - PUSH_MAX_IDLE_MS - 1, silent.session).run();
			await arrive(acc, "x");
			expect(sent).toEqual([]);
			expect([await device(dead), await device(silent)]).toEqual([null, expect.anything()]);
			// Any call with the session counts as life again.
			expect((await call("GET", "/api/me", silent.auth)).status).toBe(200);
			await vi.waitFor(async () => expect((await env.DB.prepare("SELECT last_seen FROM mail_devices WHERE session_id = ?").bind(silent.session).first<{ last_seen: number }>())!.last_seen).toBeGreaterThan(Date.now() - 60_000));
			await arrive(acc, "y");
			expect(sent).toHaveLength(1);
		});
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
			env.DB.prepare("UPDATE mail_messages SET unread = 0 WHERE account_id = ? AND id = 'read'").bind(acc.id),
			env.DB.prepare("UPDATE mail_messages SET labels = '[\"ARCHIVE\"]' WHERE account_id = ? AND id = 'archived'").bind(acc.id),
			env.DB.prepare("DELETE FROM mail_messages WHERE account_id = ? AND id = 'deleted'").bind(acc.id),
			// Not through the API, so only the check at the connection can catch it.
			env.DB.prepare("UPDATE mail_people SET accounts = ? WHERE id = ?").bind(JSON.stringify([acc.id]), m.id),
		]);
		const s = await connect(m.phone);
		await s.settled();
		expect(s.ids()).toEqual([`${acc.id}:still`]);
	});

	it("owner notices go to the owner's phones only, over either transport", async () => {
		const m = await member({ accounts: null });
		const sock = phone(), through = phone(), token = pushToken(), theirs = pushToken();
		await put(sock, { transport: "socket" });
		await capturePushes(async (sent) => {
			await put(through, { transport: "unified", token });
			await put(m.phone, { transport: "unified", token: theirs });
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
