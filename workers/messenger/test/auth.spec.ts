// Messenger on Coco Auth: who may call, the local user mapping, phones = sessions, web sign-in, administration.
import { env, SELF } from "cloudflare:test";
import { FAKE_USERS, fakeApiKey, fakeBearer, fakeExpiredToken, fakeSessionId, fakeSessionToken } from "@coco/auth-sdk/testing";
import { describe, expect, it } from "vitest";
import { BASE, capturePushes, createAgent, createUser, device, installationId, json, login, pair, phoneWithLine, pushToken, register, setPush, signIn, unique, upload, v1 } from "./helpers";

const calls = async () => (await (await env.AUTH.fetch(new Request("https://fake/calls"))).json()) as unknown[][];

describe("who may call", () => {
	it("401 without credentials, with bad, expired or revoked tokens, for disabled users and for another app's session", async () => {
		const tokens = [
			"nope",
			fakeExpiredToken(FAKE_USERS.alice),
			fakeBearer(FAKE_USERS.dora).Authorization.slice(7),
			fakeSessionToken(FAKE_USERS.owner, undefined, "mail"),
			fakeSessionToken(FAKE_USERS.owner, undefined, "console"),
		];
		expect((await SELF.fetch(`${BASE}/api/v1/me`)).status).toBe(401);
		for (const t of tokens) {
			const r = await v1(t, "/me");
			expect(r.status, t).toBe(401);
			expect(r.data.error).toBe("unauthenticated");
			expect((await device(t, "/me")).status, t).toBe(401);
		}
	});

	it("403 for a user without the messenger app", async () => {
		const r = await v1(fakeBearer(FAKE_USERS.mallory).Authorization.slice(7), "/me");
		expect(r).toMatchObject({ status: 403, data: { error: "app_not_allowed" } });
	});
});

describe("local users", () => {
	it("maps the Coco Auth owner to local user 1", async () => {
		const me = (await v1(signIn(), "/me")).data;
		expect(me.user).toMatchObject({ id: 1, kind: "owner" });
		expect(me.owner).toBe(true);
	});

	it("creates a local user on first sight, with a feed starting now and the kind from Coco Auth", async () => {
		const before = Date.now();
		const bob = (await v1(fakeBearer(FAKE_USERS.bob).Authorization.slice(7), "/me")).data;
		expect(bob.user).toMatchObject({ username: "bob", kind: "member" });
		expect(bob.user.id).not.toBe(1);
		expect(bob.user.feedSince).toBeGreaterThanOrEqual(before - 1000);
		expect(bob.lines).toEqual([]);
		// Same row next time.
		expect((await v1(fakeBearer(FAKE_USERS.bob).Authorization.slice(7), "/me")).data.user.id).toBe(bob.user.id);
		// An agent (API key) gets a row too, with no permissions until the owner grants some.
		const robot = await v1(fakeApiKey(FAKE_USERS.robot), "/me");
		expect(robot.data.user.kind).toBe("agent");
		expect(robot.data.client.kind).toBe("key");
		expect(robot.data.lines).toEqual([]);
		expect((await v1(fakeApiKey(FAKE_USERS.robot), "/users")).status).toBe(403);
	});
});

describe("phones are Coco Auth sessions", () => {
	it("registers with the access token, finds the device by session, re-registers the same device", async () => {
		const token = signIn();
		const installation = installationId();
		const reg = await register(token, { installationId: installation, name: "Pixel" });
		expect(reg.status).toBe(200);
		const body = await reg.json<any>();
		expect(body).toEqual({ deviceId: expect.any(String), user: { id: 1, username: expect.any(String), kind: "owner" }, pushTransports: ["socket", "unified"] });
		expect(body).not.toHaveProperty("token");
		expect(await (await device(token, "/me")).json()).toMatchObject({ id: body.deviceId, name: "Pixel" });
		expect((await v1(token, "/me")).data.client).toEqual({ kind: "device", id: body.deviceId, name: "Pixel" });
		const again = await (await register(token, { installationId: installation, name: "Pixel 2" })).json<any>();
		expect(again.deviceId).toBe(body.deviceId);
		expect(await (await device(token, "/me")).json()).toMatchObject({ id: body.deviceId, name: "Pixel 2" });
	});

	it("another session (of the same user) can't use this phone's device", async () => {
		const a = await phoneWithLine("A", 1);
		const other = signIn();
		const r = await device(other, "/outbox");
		expect(r.status).toBe(403);
		expect(await r.json()).toMatchObject({ error: "device_not_registered" });
		// Queue a message for A's line; only A can claim and confirm it.
		const sent = await v1(other, "/send", { method: "POST", body: { line: a.lineId, to: "+15550009999", body: "hello" } });
		expect(sent.status).toBe(202);
		await pair("B");
		const claim = await (await device(a.token, "/outbox")).json<{ items: any[] }>();
		expect(claim.items.map((i) => i.id)).toContain(sent.data.id);
		const b = await pair("Intruder");
		await device(b, `/outbox/${sent.data.id}`, { method: "POST", body: JSON.stringify({ status: "failed", error: "nope" }) });
		expect((await v1(a.token, `/outbox/${sent.data.id}`)).data.status).toBe("sending");
	});

	it("only Bearer session tokens: API keys and web cookies can't act as a phone", async () => {
		const key = await createAgent(await login(), []);
		const r = await register(key, { installationId: installationId(), name: "x" });
		expect(r.status).toBe(403);
		expect(await r.json()).toMatchObject({ error: "session_required" });
		const cookie = await login();
		const viaCookie = await SELF.fetch(`${BASE}/api/device/register`, { method: "POST", headers: { ...json, cookie }, body: "{}" });
		expect(viaCookie.status).toBe(401);
	});

	it("needs a valid installationId", async () => {
		const token = signIn();
		for (const bad of [undefined, null, 42, "", "short-id", "x".repeat(129), "has spaces in it!!", "bad/chars/in/this/id", "ünïcödé-ünïcödé-id"]) {
			const r = await register(token, { installationId: bad, name: "Pixel" });
			expect(r.status, String(bad)).toBe(400);
		}
		expect((await device(token, "/me")).status).toBe(403);
		expect((await register(token, { installationId: "a".repeat(16), name: "Pixel" })).status).toBe(200);
		expect((await register(signIn(), { installationId: "A-z_9".repeat(25) + "abc", name: "Pixel" })).status).toBe(200);
	});

	it("signing in again on the same phone keeps its device, lines and messages and ends the old session", async () => {
		const installation = installationId();
		const first = await pair("Pixel", "admin", installation);
		const firstId = (await (await device(first, "/me")).json<any>()).id;
		const lineId = (await (await device(first, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId: 7, slot: 0 }] }) })).json<any>()).lines[0].id;
		const k = unique();
		await upload(first, [{ localId: 1, subId: 7, address: k, body: "kept", type: 1, date: Date.now() - 1000, read: false }]);
		await setPush(first, { transport: "socket" });

		const second = signIn();
		const r = await register(second, { installationId: installation, name: "Pixel (again)" });
		expect(r.status).toBe(200);
		expect((await r.json<any>()).deviceId).toBe(firstId);
		expect(await calls()).toContainEqual(["logout", fakeSessionId(1, first.split(".")[1])]);
		expect((await device(first, "/me")).status).toBe(401);
		expect(await (await device(second, "/me")).json()).toMatchObject({ id: firstId, name: "Pixel (again)" });
		// Same lines (the SIM is still the same line id) and the history is still there.
		const lines = (await (await device(second, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId: 7, slot: 0 }] }) })).json<any>()).lines;
		expect(lines).toEqual([{ id: lineId, subId: 7 }]);
		const thread = await v1(second, `/conversations/${lineId}/${encodeURIComponent(k)}`);
		expect(thread.status).toBe(200);
		expect(thread.data.messages.map((m: any) => m.body)).toEqual(["kept"]);
		const rows = await env.DB.prepare("SELECT id, push_transport FROM messenger_devices WHERE installation_id = ?").bind(installation).all<{ id: string; push_transport: string }>();
		expect(rows.results).toEqual([{ id: firstId, push_transport: "socket" }]);
		const devices = (await v1(second, "/devices")).data.devices.filter((d: any) => d.id === firstId);
		expect(devices).toHaveLength(1);
		expect(devices[0]).toMatchObject({ paired: true, lines: [{ id: lineId }] });
	});

	it("another user signed in on the same phone gets a device of their own, and the phone's push token moves along", async () => {
		await capturePushes(async () => {
			const installation = installationId();
			const ownerPhone = await pair("Shared phone", "admin", installation);
			const ownerDevice = (await (await device(ownerPhone, "/me")).json<any>()).id;
			const address = pushToken();
			await setPush(ownerPhone, { transport: "unified", token: address });
			const member = await createUser(await login(), "member", []);
			const memberPhone = signIn(member.username);
			const r = await register(memberPhone, { installationId: installation, name: "Shared phone", push: { transport: "unified", token: address } });
			expect(r.status).toBe(200);
			const memberDevice = (await r.json<any>()).deviceId;
			expect(memberDevice).not.toBe(ownerDevice);
			// The owner's sign-in on that phone is untouched; only one of the two rows gets pushes.
			expect((await device(ownerPhone, "/me")).status).toBe(200);
			const rows = await env.DB.prepare("SELECT id, push_token FROM messenger_devices WHERE installation_id = ? ORDER BY created_at, id").bind(installation).all<{ id: string; push_token: string | null }>();
			expect(Object.fromEntries(rows.results.map((x) => [x.id, x.push_token]))).toEqual({ [ownerDevice]: null, [memberDevice]: address });
		});
	});

	it("a revoked session unpairs the phone at once", async () => {
		const token = signIn();
		expect((await register(token, { installationId: installationId(), name: "Lost phone" })).status).toBe(200);
		expect((await device(token, "/me")).status).toBe(200);
		await env.AUTH.logout(fakeSessionId(1, token.split(".")[1]));
		expect((await device(token, "/me")).status).toBe(401);
		expect((await v1(token, "/me")).status).toBe(401);
	});

	it("signing out: DELETE /api/v1/devices/:id removes the phone and ends its session", async () => {
		const token = await pair("Signing out");
		const id = (await (await device(token, "/me")).json<any>()).id;
		expect((await v1(token, `/devices/${id}`, { method: "DELETE" })).status).toBe(200);
		expect(await calls()).toContainEqual(["logout", fakeSessionId(1, token.split(".")[1])]);
		expect((await v1(token, "/me")).status).toBe(401);
		const list = (await v1(signIn(), "/devices")).data.devices;
		expect(list.find((d: any) => d.id === id)).toBeUndefined();
	});
});

describe("web sign-in", () => {
	it("signs in through Coco Auth, refuses a wrong password, signs out", async () => {
		const bad = await SELF.fetch(`${BASE}/login`, {
			method: "POST",
			headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
			body: "username=owner&password=nope",
		});
		expect(bad.status).toBe(401);
		expect(await bad.text()).toContain("Wrong username or password");
		const cookie = await login();
		expect(cookie).toBe("coco_at=test-token-1");
		expect((await SELF.fetch(`${BASE}/v/inbox`, { headers: { cookie } })).status).toBe(200);
		const out = await SELF.fetch(`${BASE}/logout`, { method: "POST", headers: { cookie: `${cookie}; coco_rt=test-refresh-1`, origin: BASE }, redirect: "manual" });
		expect(out.status).toBe(302);
		expect(out.headers.getSetCookie().find((c) => c.startsWith("coco_at="))).toContain("Max-Age=0");
		expect(await calls()).toContainEqual(["logout", "test-refresh-1"]);
	});

	it("asks for the second step when two-step verification is on", async () => {
		const first = await SELF.fetch(`${BASE}/login`, {
			method: "POST",
			headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
			body: "username=tina&password=password",
		});
		const page = await first.text();
		expect(page).toContain('name="mfaToken" value="test-mfa-7"');
		const step = (code: string) =>
			SELF.fetch(`${BASE}/login/mfa`, {
				method: "POST",
				headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
				body: `mfaToken=test-mfa-7&code=${code}`,
				redirect: "manual",
			});
		const wrong = await step("000000");
		expect(wrong.status).toBe(401);
		expect(await wrong.text()).toContain("Wrong code");
		const ok = await step("123456");
		expect(ok.status).toBe(302);
		expect(ok.headers.getSetCookie().some((c) => c.startsWith("coco_at=test-token-7"))).toBe(true);
	});

	it("refuses cross-site form posts (CSRF)", async () => {
		const cookie = await login();
		const res = await SELF.fetch(`${BASE}/settings/keys`, {
			method: "POST",
			headers: { cookie, origin: "https://evil.example", "content-type": "application/x-www-form-urlencoded" },
			body: "name=stolen",
		});
		expect(res.status).toBe(403);
	});
});

describe("administration through Coco Auth", () => {
	it("creates users in Coco Auth with the messenger app, lists them with Coco Auth info", async () => {
		const cookie = await login();
		const m = await createUser(cookie, "member", []);
		const created = (await calls()).find((c) => c[0] === "createUser" && (c[2] as any).username === m.username)!;
		expect(created[2]).toMatchObject({ kind: "member", apps: ["messenger"] });
		const users = (await v1(cookie, "/users")).data.users;
		expect(users.find((u: any) => u.id === m.id)).toMatchObject({ authUserId: m.authUserId, kind: "member", disabled: false });
		// A generated password is returned once when none was given.
		const gen = await v1(cookie, "/users", { method: "POST", body: { username: `gen${unique()}`.toLowerCase(), kind: "member" } });
		expect(gen.data.password).toEqual(expect.any(String));
		// Duplicate names come back from Coco Auth.
		expect((await v1(cookie, "/users", { method: "POST", body: { username: m.username, kind: "member" } })).status).toBe(409);
	});

	it("adds an existing Coco Auth user (mail only) to messenger", async () => {
		const owner = (await env.AUTH.authenticate("test-token-1"))!;
		const made = await env.AUTH.createUser(owner, { username: `mailonly${unique()}`.toLowerCase(), kind: "member", apps: ["mail"] });
		if ("error" in made) throw new Error(made.error);
		expect((await v1(`test-token-${made.user.id}@messenger`, "/me")).status).toBe(403);
		const r = await v1(await login(), "/users", { method: "POST", body: { authUserId: made.user.id, grants: [] } });
		expect(r.status).toBe(201);
		expect((await v1(`test-token-${made.user.id}@messenger`, "/me")).data.user.id).toBe(r.data.id);
	});

	it("forwards password resets and disabling to Coco Auth; your own password is changed there", async () => {
		const cookie = await login();
		const m = await createUser(cookie, "member", []);
		expect((await v1(cookie, `/users/${m.id}`, { method: "PATCH", body: { password: "a-new-long-password" } })).status).toBe(200);
		expect((await calls()).some((c) => c[0] === "updateUser" && c[2] === m.authUserId && (c[3] as any).password === "***")).toBe(true);
		expect((await v1(cookie, "/users/1", { method: "PATCH", body: { password: "x".repeat(20) } })).status).toBe(400);
		expect((await v1(cookie, "/users/1", { method: "PATCH", body: { disabled: true } })).status).toBe(400);
	});

	it("API keys live in Coco Auth: created for a user, listed, revoked", async () => {
		const cookie = await login();
		const agent = await createUser(cookie, "agent", []);
		const k = await v1(cookie, "/keys", { method: "POST", body: { name: "second", userId: agent.id } });
		expect(k).toMatchObject({ status: 201, data: { name: "second", userId: agent.id, key: expect.stringMatching(/^test-key-/) } });
		expect((await v1(k.data.key, "/me")).data.user.id).toBe(agent.id);
		const listed = (await v1(cookie, "/keys")).data.keys;
		expect(listed.filter((x: any) => x.userId === agent.id).map((x: any) => x.name).sort()).toEqual([`${agent.username} key`, "second"].sort());
		expect((await v1(k.data.key, "/keys")).data.keys.every((x: any) => x.userId === agent.id)).toBe(true);
		await v1(cookie, `/keys/${k.data.id}`, { method: "DELETE" });
		expect((await v1(k.data.key, "/me")).status).toBe(401);
		expect((await v1(agent.key, "/me")).status).toBe(200);
		expect((await v1(cookie, "/keys/999999", { method: "DELETE" })).status).toBe(404);
	});
});
