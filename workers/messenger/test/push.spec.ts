// Pushes to phones: who gets them, through which transport (@coco/push), and when they stop.
import { createExecutionContext, env, SELF } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import worker from "../src/index";
import { BASE, capturePushes, createUser, device, incoming, installationId, login, pair, phoneWithLine, register, setPush, settle, signIn, unique, upload, v1 } from "./helpers";

describe("pushes", () => {
	it("a read on one phone wakes the user's other phones (not itself, not other users)", async () => {
		await capturePushes(async (pushes) => {
			const cookie = await login();
			const a = await phoneWithLine("A", 1);
			const b = await phoneWithLine("B", 2);
			const m = await createUser(cookie, "member", [{ line: a.lineId, read: true }]);
			const mp = await phoneWithLine("Member phone", 3, m.username);
			const [ta, tb, tm] = [unique(), unique(), unique()];
			for (const [p, t] of [[a, ta], [b, tb], [mp, tm]] as const) {
				expect((await setPush(p.token, { transport: "fcm", token: t })).status).toBe(200);
			}
			const k = unique();
			await upload(a.token, [incoming(1, k, Date.now() - 3_600_000), incoming(2, k, Date.now() - 3_500_000)]);
			await settle();
			pushes.length = 0;

			await device(a.token, "/messages/action", { method: "POST", body: JSON.stringify({ localIds: [1], action: "read" }) });
			await settle();
			const mine = pushes.filter((x) => [ta, tb, tm].includes(x.token));
			expect(mine).toEqual([{ token: tb, data: { kind: "sync", app: "sms" } }]);

			// Read by uploading the message as read: same.
			pushes.length = 0;
			await upload(a.token, [incoming(2, k, Date.now() - 3_500_000, { read: true })]);
			await settle();
			expect(pushes.filter((x) => [ta, tb, tm].includes(x.token))).toEqual([{ token: tb, data: { kind: "sync", app: "sms" } }]);

			// A re-upload that changes nothing wakes nobody.
			pushes.length = 0;
			await upload(a.token, [incoming(2, k, Date.now() - 3_500_000, { read: true })]);
			await settle();
			expect(pushes.filter((x) => [ta, tb, tm].includes(x.token))).toEqual([]);
		});
	});

	it("spam/trash on a member's own line wakes the member's phone even after the owner rewrote its grants", async () => {
		await capturePushes(async (pushes) => {
			const cookie = await login();
			const m = await createUser(cookie, "member", []);
			const mp = await phoneWithLine("Member phone", 4, m.username);
			const tm = unique();
			await setPush(mp.token, { transport: "fcm", token: tm });
			await v1(cookie, `/users/${m.id}`, { method: "PATCH", body: { grants: [] } });
			const k = unique();
			await upload(mp.token, [incoming(1, k, Date.now() - 3_600_000, { subId: 4 })]);
			await settle();
			pushes.length = 0;
			await v1(cookie, `/conversations/${mp.lineId}/${k}/trash`, { method: "POST", body: { trashed: true } });
			await settle();
			expect(pushes.filter((x) => x.token === tm)).toEqual([{ token: tm, data: { kind: "sync", app: "sms" } }]);
		});
	});
	it("a new SMS on one phone is a kind=item push to the user's other phones", async () => {
		await capturePushes(async (pushes) => {
			const a = await phoneWithLine("Source", 1);
			const b = await pair("Other phone");
			const tb = unique();
			expect((await setPush(b, { transport: "fcm", token: tb })).status).toBe(200);
			const k = unique();
			const date = Date.now() - 1000;
			pushes.length = 0;
			await upload(a.token, [incoming(7, k, date)]);
			await settle();
			const got = pushes.filter((x) => x.token === tb);
			expect(got).toHaveLength(1);
			const deviceId = (await env.DB.prepare("SELECT device_id FROM messages WHERE address_key = ?").bind(k.toLowerCase()).first<{ device_id: string }>())!.device_id;
			const sent = await env.DB.prepare("SELECT address, body FROM messages WHERE address_key = ?").bind(k.toLowerCase()).first<{ address: string; body: string }>();
			expect(got[0].data).toEqual({
				kind: "item",
				app: "sms",
				id: `${deviceId}:7`,
				container: String(a.lineId),
				containerName: "+15550001",
				thread: `${a.lineId}:${k.toLowerCase()}`,
				date: String(date),
				title: sent!.address,
				who: sent!.address,
				snippet: sent!.body,
				unread: "true",
				data: JSON.stringify({ lineId: a.lineId, addressKey: k.toLowerCase(), address: sent!.address, deviceId, localId: 7, type: 1 }),
			});
		});
	});
});

describe("pushes and Coco Auth", () => {
	it("no pushes to disabled users and users without messenger (their push tokens are dropped), or long-silent phones", async () => {
		await capturePushes(async (pushes) => {
			const cookie = await login();
			const a = await phoneWithLine("Source", 1);
			const m1 = await createUser(cookie, "member", [{ line: a.lineId, read: true }]);
			const m2 = await createUser(cookie, "member", [{ line: a.lineId, read: true }]);
			const p1 = await pair("Disabled member phone", m1.username);
			const p2 = await pair("No-app member phone", m2.username);
			const stale = await pair("Silent owner phone");
			const live = await pair("Live owner phone");
			const [t1, t2, ts, tl] = [unique(), unique(), unique(), unique()];
			for (const [tok, f] of [[p1, t1], [p2, t2], [stale, ts], [live, tl]]) {
				expect((await setPush(tok, { transport: "fcm", token: f })).status).toBe(200);
			}
			// m1 gets disabled in Coco Auth, m2 loses the messenger app, the silent phone hasn't called in 31 days.
			const owner = (await env.AUTH.authenticate("test-token-1"))!;
			await env.AUTH.updateUser(owner, m1.authUserId, { disabled: true });
			await env.AUTH.updateUser(owner, m2.authUserId, { apps: ["mail"] });
			await env.DB.prepare("UPDATE devices SET last_seen_at = ? WHERE session_id = ?").bind(Date.now() - 31 * 86_400_000, `test-session-1.${stale.split(".")[1]}`).run();
			pushes.length = 0;
			await upload(a.token, [incoming(1, unique(), Date.now() - 1000)]);
			await settle();
			const got = pushes.map((x) => x.token).filter((t) => [t1, t2, ts, tl].includes(t));
			expect(got).toEqual([tl]);
			const dropped = await env.DB.prepare("SELECT push_token FROM devices WHERE push_token IN (?, ?, ?)").bind(t1, t2, ts).all<{ push_token: string }>();
			expect(dropped.results.map((r) => r.push_token)).toEqual([ts]);
		});
	});

	it("a phone signed out or revoked in Coco Auth gets no more pushes (its push token is dropped)", async () => {
		await capturePushes(async (pushes) => {
			const a = await phoneWithLine("Source", 1);
			const revoked = await pair("Revoked owner phone");
			const kept = await pair("Kept owner phone");
			const [tr, tk] = [unique(), unique()];
			for (const [tok, f] of [[revoked, tr], [kept, tk]]) {
				expect((await setPush(tok, { transport: "fcm", token: f })).status).toBe(200);
			}
			// Revoked from the Coco Auth console (or signed out elsewhere): the product worker isn't told.
			await env.AUTH.logout(`test-session-${revoked.slice("test-token-".length)}`);
			pushes.length = 0;
			await upload(a.token, [incoming(1, unique(), Date.now() - 1000)]);
			await settle();
			expect(pushes.map((x) => x.token).filter((t) => t === tr || t === tk)).toEqual([tk]);
			const row = await env.DB.prepare("SELECT push_token FROM devices WHERE session_id = ?").bind(`test-session-${revoked.slice("test-token-".length)}`).first<{ push_token: string | null }>();
			expect(row).toEqual({ push_token: null });
		});
	});

	it("one FCM token belongs to one device (a factory-reset phone, new installation id, isn't pushed twice)", async () => {
		await capturePushes(async () => {
			const t = unique();
			const old = await pair("Phone, first install");
			await setPush(old, { transport: "fcm", token: t });
			const r = await register(signIn(), { installationId: installationId(), name: "Phone, after reset", push: { transport: "fcm", token: t } });
			expect(r.status).toBe(200);
			const rows = await env.DB.prepare("SELECT name FROM devices WHERE push_token = ?").bind(t).all<{ name: string }>();
			expect(rows.results.map((x) => x.name)).toEqual(["Phone, after reset"]);
		});
	});
});

const socketRequest = (token: string, headers: Record<string, string> = { upgrade: "websocket" }) =>
	SELF.fetch(`${BASE}/api/device/push/socket`, { headers: { authorization: `Bearer ${token}`, ...headers } });

/** The phone's side of its push connection: the data it got, the close code. */
async function connect(token: string) {
	const res = await socketRequest(token);
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	const got: { id: string; data: Record<string, string> }[] = [];
	let closed: number | null = null;
	ws.addEventListener("message", (e) => {
		got.push(JSON.parse(String(e.data)));
	});
	ws.addEventListener("close", (e) => {
		closed = e.code;
	});
	ws.accept();
	return { got, closed: () => closed, ack: (id: string) => ws.send(JSON.stringify({ ack: id })) };
}

const deviceId = async (token: string) => (await (await device(token, "/me")).json<{ id: string }>()).id;
const pushOf = (id: string) => env.DB.prepare("SELECT push_transport AS transport, push_token AS token FROM devices WHERE id = ?").bind(id).first();
const NONE = { transport: "none", token: null };

describe("choosing how pushes arrive", () => {
	it("register and PUT /push say what this server can deliver", async () => {
		const token = signIn();
		const r = await register(token, { installationId: installationId(), name: "Phone", push: { transport: "socket" } });
		expect(await r.json()).toMatchObject({ pushTransports: ["socket", "unified"] });
		const id = await deviceId(token);
		expect(await pushOf(id)).toEqual({ transport: "socket", token: null });
		expect(await (await setPush(token, { transport: "none" })).json()).toEqual({ ok: true, pushTransports: ["socket", "unified"] });
		expect(await pushOf(id)).toEqual(NONE);
		await capturePushes(async () => {
			expect(await (await setPush(token, { transport: "fcm", token: "firebase-token" })).json()).toEqual({ ok: true, pushTransports: ["socket", "unified", "fcm"] });
			expect(await pushOf(id)).toEqual({ transport: "fcm", token: "firebase-token" });
		});
	});

	it("409 for fcm on a server without the Firebase key, changing nothing", async () => {
		const token = await pair();
		const id = await deviceId(token);
		await setPush(token, { transport: "socket" });
		const refused = await setPush(token, { transport: "fcm", token: "firebase-token" });
		expect(refused.status).toBe(409);
		expect(await refused.json()).toMatchObject({ error: "push_unsupported", pushTransports: ["socket", "unified"] });
		expect(await pushOf(id)).toEqual({ transport: "socket", token: null });
		const fresh = signIn();
		const r = await register(fresh, { installationId: installationId(), name: "Phone", push: { transport: "fcm", token: "firebase-token" } });
		expect(r.status).toBe(409);
		expect((await device(fresh, "/me")).status).toBe(403);
	});

	it("400 for a malformed registration", async () => {
		const token = await pair();
		for (const bad of [{}, { transport: "pigeon" }, { transport: "fcm" }, { transport: "socket", token: "firebase-token" }]) {
			expect((await setPush(token, bad)).status, JSON.stringify(bad)).toBe(400);
			expect((await register(token, { installationId: installationId(), push: bad })).status, JSON.stringify(bad)).toBe(400);
		}
	});

	it("GET /devices says how each phone gets its pushes", async () => {
		const token = await pair();
		const id = await deviceId(token);
		const push = async () => (await v1(token, "/devices")).data.devices.find((d: any) => d.id === id).push;
		expect(await push()).toBe("none");
		await setPush(token, { transport: "socket" });
		expect(await push()).toBe("socket");
	});
});

describe("the phone's own connection", () => {
	/** A second phone of the owner that uses the socket, and a first one whose SMS it hears about. */
	async function phones() {
		const source = await phoneWithLine("Source", 1);
		const token = await pair("Socket phone");
		await setPush(token, { transport: "socket" });
		return { source, token, id: await deviceId(token) };
	}
	const sms = (token: string, localId: number) => upload(token, [incoming(localId, unique(), Date.now() - 1000)]);

	it("carries the same data a Firebase push would, live and after being away", async () => {
		const { source, token } = await phones();
		const phone = await connect(token);
		await sms(source.token, 1);
		await vi.waitFor(() => expect(phone.got.map((m) => m.data)).toEqual([expect.objectContaining({ kind: "item", app: "sms", snippet: "in 1", container: String(source.lineId) })]));
		phone.ack(phone.got[0].id);
		await settle();
		await sms(source.token, 2);
		await vi.waitFor(() => expect(phone.got).toHaveLength(2));
		// Not acked: the next connection starts with it, and the older one is told it was replaced.
		const again = await connect(token);
		await vi.waitFor(() => expect(again.got).toEqual([phone.got[1]]));
		await vi.waitFor(() => expect(phone.closed()).toBe(4000));
	});

	it("wakes the phone that has to send a message written on the web", async () => {
		const { token, lineId } = await phoneWithLine("Sender", 1);
		await setPush(token, { transport: "socket" });
		const phone = await connect(token);
		expect((await v1(await login(), "/send", { method: "POST", body: { line: lineId, to: "+15550009999", body: "hi" } })).status).toBe(202);
		await vi.waitFor(() => expect(phone.got.map((m) => m.data)).toEqual([{ kind: "sync", app: "sms" }]));
	});

	it("needs a signed-in, registered phone that chose the socket, and a WebSocket request", async () => {
		expect((await socketRequest("nonsense")).status).toBe(401);
		expect((await SELF.fetch(`${BASE}/api/device/push/socket`, { headers: { upgrade: "websocket", cookie: await login() } })).status).toBe(401);
		expect((await socketRequest("test-key-1")).status).toBe(403);
		expect((await socketRequest(signIn())).status).toBe(403);
		const token = await pair();
		const r = await socketRequest(token);
		expect(r.status).toBe(409);
		expect(await r.json()).toMatchObject({ error: "push_not_registered" });
		await setPush(token, { transport: "socket" });
		expect((await socketRequest(token, {})).status).toBe(426);
	});

	it("4001 and an empty queue when the phone is removed", async () => {
		const { token, id } = await phones();
		const phone = await connect(token);
		expect((await v1(token, `/devices/${id}`, { method: "DELETE" })).status).toBe(200);
		await vi.waitFor(() => expect(phone.closed()).toBe(4001));
		expect((await socketRequest(token)).status).toBe(401);
	});

	it("4001 when the user is disabled or gets a new password", async () => {
		const cookie = await login();
		for (const body of [{ disabled: true }, { password: "another-long-pass-2" }]) {
			const m = await createUser(cookie, "member", []);
			const token = await pair("Member phone", m.username);
			await setPush(token, { transport: "socket" });
			const id = await deviceId(token);
			const phone = await connect(token);
			expect((await v1(cookie, `/users/${m.id}`, { method: "PATCH", body })).status).toBe(200);
			await vi.waitFor(() => expect(phone.closed()).toBe(4001));
			expect(await pushOf(id)).toEqual(NONE);
		}
	});

	it("a user who loses messenger: 4001 at the next push, which they don't get", async () => {
		const cookie = await login();
		const source = await phoneWithLine("Source", 1);
		const m = await createUser(cookie, "member", [{ line: source.lineId, read: true }]);
		const token = await pair("Member phone", m.username);
		await setPush(token, { transport: "socket" });
		const id = await deviceId(token);
		const phone = await connect(token);
		await env.AUTH.updateUser((await env.AUTH.authenticate("test-token-1"))!, m.authUserId, { apps: ["mail"] });
		await sms(source.token, 1);
		await vi.waitFor(() => expect(phone.closed()).toBe(4001));
		expect(phone.got).toEqual([]);
		expect(await pushOf(id)).toEqual(NONE);
	});

	it("losing read access to a line takes its waiting messages back, and only those", async () => {
		const cookie = await login();
		const [a, b] = [await phoneWithLine("A", 1), await phoneWithLine("B", 2)];
		const both = [{ line: a.lineId, read: true }, { line: b.lineId, read: true }];
		const m = await createUser(cookie, "member", both);
		const token = await pair("Member phone", m.username);
		await setPush(token, { transport: "socket" });
		const grant = async (grants: object[]) => expect((await v1(cookie, `/users/${m.id}`, { method: "PATCH", body: { grants } })).status).toBe(200);
		await sms(a.token, 1);
		await upload(b.token, [incoming(1, unique(), Date.now() - 1000, { subId: 2 })]);
		await settle();
		const containers = async () => {
			const phone = await connect(token);
			await settle();
			return phone.got.map((x) => x.data.container).sort();
		};
		const [la, lb] = [String(a.lineId), String(b.lineId)];
		await grant([{ line: 0, read: true }]);
		await grant(both);
		expect(await containers()).toEqual([la, lb].sort());
		await grant([{ line: a.lineId, read: false, send: true }, { line: b.lineId, read: true }]);
		expect(await containers()).toEqual([lb]);
		await grant([]);
		expect(await containers()).toEqual([]);
	});

	/** The same request while Coco Auth can't end sessions. */
	const authDown = (path: string, token: string, init: RequestInit) => {
		const AUTH = new Proxy(env.AUTH, {
			get: (auth, name) =>
				name === "logout" ? () => Promise.reject(new Error("coco-auth is down")) : (...args: unknown[]) => (auth as any)[name](...args),
		});
		const request = new Request(`${BASE}${path}`, { ...init, headers: { authorization: `Bearer ${token}`, "content-type": "application/json" } });
		return worker.fetch(request as any, { ...env, AUTH } as any, createExecutionContext());
	};

	it("removing a phone while Coco Auth is down changes nothing, and works the next time", async () => {
		const { token, id } = await phones();
		const owner = await pair("Another phone");
		const phone = await connect(token);
		expect((await authDown(`/api/v1/devices/${id}`, owner, { method: "DELETE" })).status).toBe(500);
		expect(await pushOf(id)).toEqual({ transport: "socket", token: null });
		expect((await v1(owner, `/devices/${id}`, { method: "DELETE" })).status).toBe(200);
		await vi.waitFor(() => expect(phone.closed()).toBe(4001));
		expect((await socketRequest(token)).status).toBe(401);
	});

	it("signing in again while Coco Auth is down: the retry still ends the old sign-in", async () => {
		const installation = installationId();
		const first = await pair("Phone", "admin", installation);
		await setPush(first, { transport: "socket" });
		const old = await connect(first);
		const second = signIn();
		const body = { installationId: installation, name: "Phone" };
		expect((await authDown("/api/device/register", second, { method: "POST", body: JSON.stringify(body) })).status).toBe(500);
		expect((await register(second, body)).status).toBe(200);
		await vi.waitFor(() => expect(old.closed()).toBe(4001));
		expect((await device(first, "/me")).status).toBe(401);
		expect(await pushOf(await deviceId(second))).toEqual({ transport: "socket", token: null });
	});

	it("a session revoked elsewhere: 4001 at the next push, which it doesn't get", async () => {
		const { source, token, id } = await phones();
		const phone = await connect(token);
		await env.AUTH.logout(`test-session-${token.slice("test-token-".length)}`);
		await sms(source.token, 1);
		await vi.waitFor(() => expect(phone.closed()).toBe(4001));
		expect(phone.got).toEqual([]);
		expect(await pushOf(id)).toEqual(NONE);
	});

	it("signing in again on the same phone ends the old connection and keeps the choice", async () => {
		const source = await phoneWithLine("Source", 1);
		const installation = installationId();
		const first = await pair("Phone", "admin", installation);
		await setPush(first, { transport: "socket" });
		const old = await connect(first);
		const second = await pair("Phone", "admin", installation);
		await vi.waitFor(() => expect(old.closed()).toBe(4001));
		const phone = await connect(second);
		await sms(source.token, 1);
		await vi.waitFor(() => expect(phone.got).toHaveLength(1));
		expect(old.got).toEqual([]);
		// Registering again with the same sign-in (every app start) leaves the connection alone.
		expect((await register(second, { installationId: installation, push: { transport: "socket" } })).status).toBe(200);
		await settle();
		expect(phone.closed()).toBeNull();
	});

	it("choosing another way ends the connection and forgets what was waiting", async () => {
		const { source, token } = await phones();
		const phone = await connect(token);
		await sms(source.token, 1);
		await vi.waitFor(() => expect(phone.got).toHaveLength(1));
		await setPush(token, { transport: "none" });
		await vi.waitFor(() => expect(phone.closed()).toBe(4001));
		await sms(source.token, 2);
		await settle();
		await setPush(token, { transport: "socket" });
		const again = await connect(token);
		await settle();
		expect(again.got).toEqual([]);
	});
});
