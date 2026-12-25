import { env, evictAllDurableObjects, SELF } from "cloudflare:test";
import { fakeApiKey } from "@coco/auth-sdk/testing";
import { describe, expect, it } from "vitest";
import type { AppEnv } from "../src/lib";
import { pushToUser, syncPush } from "../src/push";
import {
	ALICE, BASE, MALLORY, NONE, OWNER, SOCKET, capturePushes, connect, fcmPhone, installationId, phone, pill, register, sessionIdOf, settle, signIn, socketRequest, sync, v1,
} from "./helpers";

const SYNC = { kind: "sync", app: "pills" };
const pushOf = async (token: string, deviceId: string) => (await v1(token, "/devices")).data.devices.find((d: { id: string }) => d.id === deviceId)?.push;
const change = (token: string) => sync(token, { pills: [pill()] });
const remove = (token: string, deviceId: string) => v1(token, `/devices/${deviceId}`, { method: "DELETE" });
const put = (token: string, body: unknown) => v1(token, "/push", { method: "PUT", body });

describe("registration", () => {
	it("says what the server can deliver, keeps the transport when left out and changes it with PUT", async () => {
		const token = signIn();
		const installation = installationId();
		const first = await register(token, { installationId: installation });
		expect(first.data.pushTransports).toEqual(["socket", "unified"]);
		const { deviceId } = first.data;
		expect(await pushOf(token, deviceId)).toBe("none");
		expect((await put(token, SOCKET)).data).toEqual({ ok: true, pushTransports: ["socket", "unified"] });
		await register(token, { installationId: installation });
		expect(await pushOf(token, deviceId)).toBe("socket");
		await capturePushes(async () => {
			const r = await register(token, { installationId: installation, push: { transport: "fcm", token: "fcm-token-1234" } });
			expect(r.data).toEqual({ deviceId, pushTransports: ["socket", "unified", "fcm"] });
		});
		expect((await put(token, NONE)).status).toBe(200);
		expect(await pushOf(token, deviceId)).toBe("none");
		await remove(token, deviceId);
	});

	it("answers 409 to a transport it can't deliver and keeps the previous one", async () => {
		const a = await phone(OWNER, SOCKET);
		const want = { transport: "fcm", token: "fcm-token-1234" };
		for (const r of [await put(a.token, want), await register(a.token, { installationId: a.installation, push: want })]) {
			expect(r.status).toBe(409);
			expect(r.data).toMatchObject({ error: "push_unsupported", pushTransports: ["socket", "unified"] });
		}
		expect(await pushOf(a.token, a.deviceId)).toBe("socket");
		await remove(a.token, a.deviceId);
	});

	it("refuses what isn't a registration, a phone that isn't registered, and anything but a session's Bearer token", async () => {
		const a = await phone(OWNER);
		for (const push of [{ transport: "pigeon" }, { transport: "fcm" }, {}, "socket", null]) {
			expect((await register(a.token, { installationId: a.installation, push })).status).toBe(400);
			expect((await put(a.token, push)).status).toBe(400);
		}
		expect((await put(signIn(), SOCKET)).status).toBe(403);
		expect((await put(fakeApiKey(OWNER), SOCKET)).status).toBe(403);
		const cookie = await SELF.fetch(`${BASE}/api/v1/push`, { method: "PUT", headers: { cookie: `coco_at=${a.token}`, origin: BASE, "content-type": "application/json" }, body: JSON.stringify(SOCKET) });
		expect(cookie.status).toBe(403);
		await remove(a.token, a.deviceId);
	});

	it("moves an FCM token to the phone that registered it last", async () => {
		await capturePushes(async () => {
			const a = await fcmPhone(OWNER);
			const b = await phone(ALICE, { transport: "fcm", token: a.fcmToken });
			expect(await pushOf(a.token, a.deviceId)).toBe("none");
			expect(await pushOf(b.token, b.deviceId)).toBe("fcm");
			await remove(b.token, b.deviceId);
		});
	});

	it("tells an FCM phone whose session ended once, then forgets it", async () => {
		await capturePushes(async (pushes) => {
			const a = await fcmPhone(OWNER);
			await env.AUTH.logout(sessionIdOf(a.token));
			const other = signIn();
			await change(other);
			await change(other);
			expect(pushes.filter((p) => p.token === a.fcmToken).map((p) => p.data.notice)).toEqual(["signed-out"]);
			expect(await pushOf(other, a.deviceId)).toBe("none");
		});
	});
});

describe("socket", () => {
	it("opens through the worker's middlewares and gets the sync push of another session, not its own", async () => {
		const a = await phone(OWNER, SOCKET);
		const s = await connect(a.token);
		expect(s.headers.get("x-content-type-options")).toBe("nosniff");
		expect(s.headers.get("cache-control")).toBe("no-store");
		await change(a.token);
		await settle();
		expect(s.got).toEqual([]);
		await change(signIn());
		await settle();
		expect(s.got).toEqual([SYNC]);
		s.ws.send(JSON.stringify({ ack: s.ids[0] }));
		s.ws.send("ping");
		await settle();
		expect(s.got).toEqual([SYNC, "pong"]);
		await remove(a.token, a.deviceId);
	});

	it("keeps what a phone that is away hasn't had, also across the hub going to sleep", async () => {
		const a = await phone(OWNER, SOCKET);
		await change(signIn());
		await evictAllDurableObjects();
		const s = await connect(a.token);
		await settle();
		expect(s.got).toEqual([SYNC]);
		await remove(a.token, a.deviceId);
		await settle();
		expect(s.closed).toEqual([4001]);
	});

	it("needs a session's Bearer token: no cookies, no API key, no user without the app", async () => {
		const a = await phone(OWNER, SOCKET);
		expect((await socketRequest({})).status).toBe(401);
		expect((await socketRequest({ cookie: `coco_at=${a.token}` })).status).toBe(403);
		expect((await socketRequest({ authorization: `Bearer ${fakeApiKey(OWNER)}` })).status).toBe(403);
		expect((await socketRequest({ authorization: `Bearer ${signIn(MALLORY)}` })).status).toBe(403);
		expect((await SELF.fetch(`${BASE}/api/v1/push/socket`, { headers: { authorization: `Bearer ${a.token}` } })).status).toBe(426);
		await remove(a.token, a.deviceId);
	});

	it("needs a phone registered for the socket with this very session", async () => {
		expect((await socketRequest({ authorization: `Bearer ${signIn()}` })).status).toBe(403);
		const none = await phone(OWNER, NONE);
		const r = await socketRequest({ authorization: `Bearer ${none.token}` });
		expect(r.status).toBe(409);
		expect(await r.json()).toMatchObject({ error: "push_not_registered" });
	});

	it("is closed for good when the transport changes, the phone is removed, or another session takes the phone over", async () => {
		const changed = await phone(OWNER, SOCKET);
		const removed = await phone(OWNER, SOCKET);
		const taken = await phone(OWNER, SOCKET);
		const kept = await phone(OWNER, SOCKET);
		const [a, b, c, d] = [await connect(changed.token), await connect(removed.token), await connect(taken.token), await connect(kept.token)];
		await put(changed.token, NONE);
		await remove(removed.token, removed.deviceId);
		await register(signIn(), { installationId: taken.installation });
		await register(kept.token, { installationId: kept.installation, push: SOCKET });
		await settle();
		expect([a.closed, b.closed, c.closed, d.closed]).toEqual([[4001], [4001], [4001], []]);
		for (const p of [changed, taken, kept]) await remove(signIn(), p.deviceId);
	});

	it("tells a phone whose session ended once, then ends its registration", async () => {
		const a = await phone(OWNER, SOCKET);
		const s = await connect(a.token);
		await env.AUTH.logout(sessionIdOf(a.token));
		const other = signIn();
		await Promise.all([change(other), change(other)]);
		await settle();
		expect(s.got.map((m) => (m as Record<string, string>).notice)).toEqual(["signed-out"]);
		expect(s.closed).toEqual([4001]);
		expect(await pushOf(other, a.deviceId)).toBe("none");
		expect((await socketRequest({ authorization: `Bearer ${a.token}` })).status).toBe(401);
	});

	it("disconnects someone who lost access to the app, without a notice", async () => {
		const a = await phone(ALICE, SOCKET);
		const s = await connect(a.token);
		const owner = (await env.AUTH.authenticate(signIn(OWNER)))!;
		await env.AUTH.updateUser(owner, ALICE, { apps: [] });
		try {
			expect(await pushToUser(env as unknown as AppEnv, ALICE, syncPush)).toEqual({ devices: 0, delivered: 0, waiting: 0 });
			await settle();
			expect(s.got).toEqual([]);
			expect(s.closed).toEqual([4001]);
		} finally {
			await env.AUTH.updateUser(owner, ALICE, { apps: ["pills"] });
		}
		expect(await pushOf(a.token, a.deviceId)).toBe("none");
	});
});

describe("test notification", () => {
	it("tells apart who got it now and who gets it on connecting, over both transports, only the user's own", async () => {
		await capturePushes(async (pushes, control) => {
			const connected = await phone(ALICE, SOCKET);
			const away = await phone(ALICE, SOCKET);
			const google = await fcmPhone(ALICE);
			const s = await connect(connected.token);
			const other = await connect((await phone(OWNER, SOCKET)).token);
			const test = async () => (await v1(signIn(ALICE), "/test-push", { method: "POST", body: {} })).data;
			expect(await test()).toEqual({ devices: 3, delivered: 2, waiting: 1 });
			await settle();
			expect(s.got[0]).toMatchObject({ kind: "notice", notice: "test" });
			expect(pushes.map((p) => p.token)).toEqual([google.fcmToken]);
			expect(other.got).toEqual([]);
			control.fail = true;
			expect(await test()).toEqual({ devices: 3, delivered: 1, waiting: 1 });
			for (const p of [connected, away, google]) await remove(p.token, p.deviceId);
		});
	});
});
