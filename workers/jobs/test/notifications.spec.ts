import { env, SELF } from "cloudflare:test";
import { fakeApiKey, fakeSessionToken } from "@coco/auth-sdk/testing";
import { afterEach, describe, expect, it, vi } from "vitest";
import { notify } from "../src/push";
import type { AppEnv } from "../src/lib";
import { agent, ALICE, askSocket, BASE, call, capturePushes, connect, installationId, ok, OWNER, phone, sessionIdOf, signIn } from "./helpers";

const t = signIn();
const say = (message: string) => notify(env as unknown as AppEnv, "test", message);
const listed = async (deviceId: string) => (await ok(t, "GET", "/devices")).devices.find((d: { id: string }) => d.id === deviceId);
const revoke = (token: string) => env.AUTH.logout(sessionIdOf(token));

// Every test has its own phones: those of others would be told as well.
afterEach(() => env.DB.prepare("DELETE FROM devices").run());

describe("phones", () => {
	const register = (token: string, body: object) => call(token, "POST", "/devices", { installationId: installationId(), name: "A", ...body });

	it("register once per installation, with one transport", async () => {
		await capturePushes(async () => {
			const installation = installationId();
			const one = await ok(signIn(), "POST", "/devices", { installationId: installation, name: "A", push: { transport: "fcm", token: "fcm-token-1" } });
			expect(await listed(one.deviceId)).toEqual({ id: one.deviceId, name: "A", lastSeenAt: expect.any(Number), transport: "fcm" });
			const again = await ok(signIn(), "POST", "/devices", { installationId: installation, name: "B", push: { transport: "socket" } });
			expect(again.deviceId).toBe(one.deviceId);
			expect(await listed(one.deviceId)).toMatchObject({ name: "B", transport: "socket" });
			expect(await env.DB.prepare("SELECT push_token FROM devices WHERE id = ?").bind(one.deviceId).first("push_token")).toBeNull();
		});
	});

	it("a token and a session belong to one phone", async () => {
		await capturePushes(async () => {
			const first = await phone("fcm", "fcm-token-2");
			const second = await phone("fcm", "fcm-token-2");
			expect((await listed(first.deviceId)).transport).toBe("none");
			expect((await listed(second.deviceId)).transport).toBe("fcm");
			// The same sign-in under another installation id: it moved.
			const moved = await register(second.token, { push: { transport: "socket" } });
			expect(await listed(second.deviceId)).toBeUndefined();
			expect((await listed(moved.data.deviceId)).transport).toBe("socket");
		});
	});

	it("hear what the server can do, and can only choose that", async () => {
		const can = { pushTransports: ["socket", "unified"] };
		expect((await register(signIn(), { push: { transport: "none" } })).data).toMatchObject(can);
		const unsupported = await register(signIn(), { push: { transport: "fcm", token: "fcm-token-3" } });
		expect([unsupported.status, unsupported.data]).toEqual([409, { error: "push_unsupported", message: expect.any(String), ...can }]);
		const refused = async (body: object) => expect((await register(signIn(), body)).status, JSON.stringify(body)).toBe(400);
		await refused({});
		for (const transport of [undefined, null, "", "SOCKET", "ntfy", 1]) await refused({ push: { transport } });
		for (const transport of ["socket", "none"]) await refused({ push: { transport, token: "somewhere" } });
		await refused({ push: { transport: "socket" }, installationId: "short" });
		await refused({ push: { transport: "socket" }, fcmToken: "fcm-token-3" });
		await capturePushes(async () => {
			expect((await register(signIn(), { push: { transport: "fcm", token: "fcm-token-3" } })).data.pushTransports).toEqual(["socket", "unified", "fcm"]);
			for (const token of [undefined, "short"]) await refused({ push: { transport: "fcm", token } });
		});
	});

	it("are signed out when removed", async () => {
		const p = await phone("socket");
		const c = await connect(p.token);
		expect(await ok(t, "DELETE", `/devices/${p.deviceId}`)).toEqual({ ok: true });
		expect(await c.closed()).toBe(4001);
		expect(c.frames).toEqual([]);
		expect((await call(p.token, "GET", "/me")).status).toBe(401);
		expect(await listed(p.deviceId)).toBeUndefined();
		expect((await call(t, "DELETE", `/devices/${p.deviceId}`)).status).toBe(404);
	});
});

describe("notices through fcm", () => {
	it("reach every phone, except where the session ended: that phone is told once", async () => {
		await capturePushes(async (pushes) => {
			const [here, ended] = [await phone(), await phone()];
			await revoke(ended.token);
			expect(await ok(t, "POST", "/test-push")).toEqual({ devices: 1 });
			const to = (p: { pushToken?: string }) => pushes.filter((x) => x.token === p.pushToken).map((x) => x.data);
			expect(to(here)).toEqual([{ kind: "notice", app: "jobs", notice: "test", message: expect.any(String) }]);
			expect(to(ended)).toEqual([expect.objectContaining({ notice: "signed-out" })]);
			await ok(t, "POST", "/test-push");
			expect(to(ended)).toHaveLength(1);
			expect(to(here)).toHaveLength(2);
		});
	});

	it("that fail don't fail the request, and the log doesn't quote them", async () => {
		const log = vi.spyOn(console, "error").mockImplementation(() => {});
		expect(await ok(t, "POST", "/test-push")).toEqual({ devices: 0 });
		await capturePushes(async (_, control) => {
			await phone();
			control.fail = true;
			expect(await say("something private")).toBe(1);
			expect(log).toHaveBeenCalled();
			expect(JSON.stringify(log.mock.calls)).not.toContain("private");
		});
		log.mockRestore();
	});
});

describe("notices through the socket", () => {
	it("reach two phones at once, each with its own confirmations", async () => {
		const [p, q] = [await phone("socket"), await phone("socket")];
		const [a, b] = [await connect(p.token), await connect(q.token)];
		expect(await say("one")).toBe(2);
		await Promise.all([a.settled(), b.settled()]);
		expect([a.messages(), b.messages()]).toEqual([["one"], ["one"]]);
		expect(a.frames[0].data).toEqual({ kind: "notice", app: "jobs", notice: "test", message: "one" });
		a.ws.send(JSON.stringify({ ack: a.frames[0].id }));
		await a.settled();
		const [a2, b2] = [await connect(p.token), await connect(q.token)];
		await Promise.all([a2.settled(), b2.settled()]);
		expect([a2.messages(), b2.frames]).toEqual([[], b.frames]);
	});

	it("wait for a phone that is offline", async () => {
		const p = await phone("socket");
		expect(await say("one")).toBe(1);
		const c = await connect(p.token);
		await c.settled();
		expect(c.messages()).toEqual(["one"]);
		c.ws.close(1000);
		expect(await say("two")).toBe(1);
		const again = await connect(p.token);
		await again.settled();
		expect(again.messages()).toEqual(["one", "two"]);
	});

	it("stop when the session ended: one last notice, no socket, nothing kept", async () => {
		const [p, q] = [await phone("socket"), await phone("socket")];
		const c = await connect(p.token);
		await say("one");
		await revoke(p.token);
		expect(await say("not for them")).toBe(1);
		expect(await c.closed()).toBe(4001);
		expect(c.frames.map((f) => f.data.notice)).toEqual(["test", "signed-out"]);
		expect((await listed(p.deviceId)).transport).toBe("none");
		expect((await askSocket(p.token)).status).toBe(401);
		// The same phone, signed in again, starts with nothing.
		const token = signIn();
		await ok(token, "POST", "/devices", { installationId: p.installation, name: "Test phone", push: { transport: "socket" } });
		const again = await connect(token);
		await again.settled();
		expect(again.frames).toEqual([]);
		expect((await listed(q.deviceId)).transport).toBe("socket");
	});

	it("stop when the phone chooses another transport, and never come twice", async () => {
		await capturePushes(async (pushes) => {
			const p = await phone("socket");
			const choose = (transport: string, token?: string) => ok(p.token, "POST", "/devices", { installationId: p.installation, name: "Test phone", push: { transport, token } });
			const c = await connect(p.token);
			await say("one");
			await choose("fcm", "fcm-token-4");
			expect(await c.closed()).toBe(4001);
			expect((await askSocket(p.token)).status).toBe(409);
			expect(await say("two")).toBe(1);
			expect(c.messages()).toEqual(["one"]);
			expect(pushes.map((x) => x.data.message)).toEqual(["two"]);

			await choose("socket");
			const back = await connect(p.token);
			await say("three");
			await back.settled();
			expect(back.messages()).toEqual(["three"]);
						expect(pushes).toHaveLength(1);

			await choose("none");
			expect(await say("four")).toBe(0);
		});
	});

	it("keep the socket when the phone registers again as it was", async () => {
		const p = await phone("socket");
		const c = await connect(p.token);
		await ok(p.token, "POST", "/devices", { installationId: p.installation, name: "New name", push: { transport: "socket" } });
		await say("one");
		await c.settled();
		expect(c.messages()).toEqual(["one"]);
	});

	it("survive frames that make no sense", async () => {
		const p = await phone("socket");
		const c = await connect(p.token);
		for (const bad of ["", "{", "null", '{"ack":"1"}', '{"ack":-1}', '{"device":"x"}']) c.ws.send(bad);
		await say("one");
		await c.settled();
		expect(c.messages()).toEqual(["one"]);
		c.ws.send("x".repeat(10_000));
		await say("two");
		await c.settled();
		expect(c.messages()).toEqual(["one", "two"]);
	});
});

describe("the socket", () => {
	it("needs the owner's own session, on a phone that chose it", async () => {
		await phone("socket");
		const { key } = await agent();
		expect((await askSocket(key)).status).toBe(403);
		expect((await askSocket(fakeApiKey(OWNER))).status).toBe(403);
		expect((await askSocket(signIn(ALICE))).status).toBe(403);
		expect((await askSocket("nonsense")).status).toBe(401);
		expect((await askSocket(fakeSessionToken(OWNER, "elsewhere", "mail"))).status).toBe(401);
		expect((await SELF.fetch(`${BASE}/api/push/socket`, { headers: { upgrade: "websocket" } })).status).toBe(401);
		// Signed in, but not a phone; nor does it help to name one.
		expect((await askSocket(signIn())).status).toBe(409);
		expect((await askSocket((await phone("none")).token)).status).toBe(409);
	});

	it("isn't opened for a page of another site, nor for a plain request", async () => {
		const p = await phone("socket");
		expect((await askSocket(p.token, { origin: "https://evil.example" })).status).toBe(403);
		expect((await call(p.token, "GET", "/push/socket")).status).toBe(426);
		// Cookies go along with any WebSocket a page opens.
		const cookie = { authorization: "", cookie: `coco_at=${p.token}` };
		expect((await askSocket(p.token, { ...cookie, origin: "https://evil.example" })).status).toBe(403);
		await connect(p.token, { origin: BASE });
	});

	it("counts as hearing from the phone", async () => {
		const p = await phone("socket");
		await env.DB.prepare("UPDATE devices SET last_seen_at = 1").run();
		expect(await say("one")).toBe(0);
		await connect(p.token);
		expect(await say("two")).toBe(1);
	});
});
