import { describe, expect, it } from "vitest";
import { env } from "cloudflare:workers";
import { app } from "./app";
import {
	FAKE_USERS,
	fakeAccessToken,
	fakeApiKey,
	fakeBearer,
	fakeExpiredToken,
	fakeRefreshToken,
	fakeSessionId,
	fakeSessionRefreshToken,
	fakeSessionToken,
	fakeSupersededRefreshToken,
} from "../src/testing";

const ORIGIN = "https://mail.example.test";

async function request(path: string, init: RequestInit & { cookies?: Record<string, string> } = {}) {
	const headers = new Headers(init.headers);
	if (init.cookies) headers.set("Cookie", Object.entries(init.cookies).map(([k, v]) => `${k}=${v}`).join("; "));
	const res = await app.fetch(new Request(`${ORIGIN}${path}`, { ...init, headers }), env);
	const text = await res.text();
	return { status: res.status, json: text ? JSON.parse(text) : null, cookies: res.headers.getSetCookie(), headers: res.headers };
}

const cookie = (setCookies: string[], name: string) => setCookies.find((c) => c.startsWith(`${name}=`));

describe("cocoAuth with a Bearer token", () => {
	it("accepts an access token and sets c.var.identity", async () => {
		const r = await request("/api/whoami", { headers: fakeBearer(FAKE_USERS.alice) });
		expect(r.status).toBe(200);
		expect(r.json).toMatchObject({ userId: 2, username: "alice", via: "session", apps: ["mail", "messenger"] });
	});

	it("accepts an API key", async () => {
		const r = await request("/api/whoami", { headers: { Authorization: `Bearer ${fakeApiKey(FAKE_USERS.robot)}` } });
		expect(r.json).toMatchObject({ username: "robot", kind: "agent", via: "key" });
	});

	it("401s on missing, invalid or expired tokens and disabled users", async () => {
		for (const headers of [{}, { Authorization: "Bearer nope" }, { Authorization: `Bearer ${fakeExpiredToken(2)}` }, fakeBearer(FAKE_USERS.dora)]) {
			const r = await request("/api/whoami", { headers });
			expect(r.status).toBe(401);
			expect(r.json).toEqual({ error: "unauthenticated" });
		}
	});

	it("403s users without the app", async () => {
		const r = await request("/api/whoami", { headers: fakeBearer(FAKE_USERS.bob) });
		expect(r.status).toBe(403);
		expect(r.json.error).toBe("app_not_allowed");
	});

	it("does not apply the CSRF rule to Bearer requests", async () => {
		const r = await request("/api/things", { method: "POST", headers: { ...fakeBearer(2), Origin: "https://evil.example", "Content-Type": "text/plain" }, body: "x" });
		expect(r.status).toBe(200);
	});
});

describe("sessions are bound to their app", () => {
	const bearer = (t: string) => ({ Authorization: `Bearer ${t}` });

	it("refuses a session opened for another app (console, messenger) even when the user may use this one", async () => {
		for (const app of ["console", "messenger"]) {
			const r = await request("/api/whoami", { headers: bearer(fakeSessionToken(FAKE_USERS.alice, undefined, app)) });
			expect(r.status).toBe(401);
			expect(r.json.error).toBe("unauthenticated");
			expect(r.headers.get("WWW-Authenticate")).toContain("invalid_token");
		}
		const owner = await request("/api/whoami", { headers: bearer(fakeSessionToken(FAKE_USERS.owner, undefined, "console")) });
		expect(owner.status).toBe(401);
	});

	it("accepts a session opened for this app, and API keys whatever app they were made in", async () => {
		const ok = await request("/api/whoami", { headers: bearer(fakeSessionToken(FAKE_USERS.alice, "phone", "mail")) });
		expect(ok.status).toBe(200);
		expect(ok.json).toMatchObject({ app: "mail", sessionId: fakeSessionId(2, "phone", "mail") });
		expect((await request("/api/whoami", { headers: bearer(fakeApiKey(FAKE_USERS.robot)) })).status).toBe(200);
	});

	it("applies to cookies too, and optional routes treat a foreign session as anonymous", async () => {
		const r = await request("/api/whoami", { cookies: { coco_at: fakeSessionToken(2, undefined, "console") } });
		expect(r.status).toBe(401);
		expect((await request("/page", { headers: bearer(fakeSessionToken(2, undefined, "console")) })).json).toEqual({ signedIn: null });
	});
});

describe("the fake's named sessions and admin state", () => {
	it("named sessions are separate and can be revoked by refresh token or session id", async () => {
		const a = fakeSessionToken(2, "a");
		const b = fakeSessionToken(2, "b");
		expect((await request("/api/whoami", { headers: { Authorization: `Bearer ${a}` } })).json.sessionId).toBe(fakeSessionId(2, "a"));
		await env.AUTH.logout(fakeSessionRefreshToken(2, "a"));
		expect((await request("/api/whoami", { headers: { Authorization: `Bearer ${a}` } })).status).toBe(401);
		expect(await env.AUTH.refresh(fakeSessionRefreshToken(2, "a"), { kind: "web", name: "x" })).toMatchObject({ error: "invalid_grant" });
		expect((await request("/api/whoami", { headers: { Authorization: `Bearer ${b}` } })).status).toBe(200);
		await env.AUTH.logout(fakeSessionId(2, "b"));
		expect((await request("/api/whoami", { headers: { Authorization: `Bearer ${b}` } })).status).toBe(401);
		expect((await request("/api/whoami", { headers: fakeBearer(2) })).status).toBe(200);
	});

	it("created users sign in, get keys, and stop working when disabled", async () => {
		const owner = (await env.AUTH.authenticate(fakeAccessToken(FAKE_USERS.owner)))!;
		const made = await env.AUTH.createUser(owner, { username: "zed-agent", kind: "agent", apps: ["mail"] });
		if ("error" in made) throw new Error(made.error);
		expect(await env.AUTH.createUser(owner, { username: "zed-agent", kind: "agent", apps: ["mail"] })).toMatchObject({ error: "username_taken" });
		const key = await env.AUTH.createApiKey(owner, { name: "zed", userId: made.user.id });
		if ("error" in key) throw new Error(key.error);
		expect((await request("/api/whoami", { headers: { Authorization: `Bearer ${key.key}` } })).json).toMatchObject({ username: "zed-agent", keyId: key.id });
		expect(await env.AUTH.listApiKeys(owner, made.user.id)).toMatchObject({ keys: [{ id: key.id, name: "zed" }] });
		await env.AUTH.revokeApiKey(owner, key.id);
		expect((await request("/api/whoami", { headers: { Authorization: `Bearer ${key.key}` } })).status).toBe(401);
		const member = await env.AUTH.createUser(owner, { username: "zed-member", kind: "member", apps: ["mail"] });
		if ("error" in member) throw new Error(member.error);
		const login = await request("/login", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ username: "zed-member", password: member.password }) });
		expect(login.json).toMatchObject({ ok: true });
		await env.AUTH.updateUser(owner, member.user.id, { disabled: true });
		expect((await request("/api/whoami", { headers: fakeBearer(member.user.id) })).status).toBe(401);
	});
});

describe("cocoAuth with cookies", () => {
	it("accepts a valid access cookie", async () => {
		const r = await request("/api/whoami", { cookies: { coco_at: fakeAccessToken(2), coco_rt: fakeRefreshToken(2) } });
		expect(r.status).toBe(200);
		expect(r.json.username).toBe("alice");
		expect(r.cookies).toEqual([]);
	});

	it("refreshes an expired access cookie transparently and re-sets both cookies", async () => {
		const r = await request("/api/whoami", { cookies: { coco_at: fakeExpiredToken(2), coco_rt: fakeRefreshToken(2) } });
		expect(r.status).toBe(200);
		expect(r.json.username).toBe("alice");
		const at = cookie(r.cookies, "coco_at")!;
		const rt = cookie(r.cookies, "coco_rt")!;
		expect(at).toContain(`coco_at=${fakeAccessToken(2)}`);
		for (const c of [at, rt]) {
			expect(c).toContain("HttpOnly");
			expect(c).toContain("Secure");
			expect(c).toContain("SameSite=Lax");
			expect(c).toContain("Path=/");
		}
		expect(at).toContain("Max-Age=600");
		expect(rt).toContain(`Max-Age=${30 * 86400}`);
	});

	it("refreshes when only the refresh cookie is left", async () => {
		const r = await request("/api/whoami", { cookies: { coco_rt: fakeRefreshToken(2) } });
		expect(r.status).toBe(200);
	});

	it("clears the cookies when the refresh token is dead", async () => {
		const r = await request("/api/whoami", { cookies: { coco_at: fakeExpiredToken(2), coco_rt: "test-refresh-nope" } });
		expect(r.status).toBe(401);
		expect(cookie(r.cookies, "coco_at")).toContain("Max-Age=0");
		expect(cookie(r.cookies, "coco_rt")).toContain("Max-Age=0");
	});

	it("keeps the cookies on refresh_superseded (a parallel request already rotated them)", async () => {
		const r = await request("/api/whoami", { cookies: { coco_at: fakeExpiredToken(2), coco_rt: fakeSupersededRefreshToken(2) } });
		expect(r.status).toBe(401);
		expect(r.json.error).toBe("unauthenticated");
		expect(r.cookies).toEqual([]);
	});

	it("403s cookie users without the app", async () => {
		const r = await request("/api/whoami", { cookies: { coco_at: fakeAccessToken(FAKE_USERS.mallory) } });
		expect(r.status).toBe(403);
		expect(r.json.error).toBe("app_not_allowed");
	});

	it("CSRF: unsafe cookie requests need JSON or a same-origin signal, cross-site signals are refused", async () => {
		const cookies = { coco_at: fakeAccessToken(2) };
		const post = (headers: Record<string, string>) => request("/api/things", { method: "POST", cookies, headers, body: "{}" });
		expect((await post({ "Content-Type": "application/json" })).status).toBe(200);
		expect((await post({ "Content-Type": "text/plain", "Sec-Fetch-Site": "same-origin" })).status).toBe(200);
		expect((await post({ "Content-Type": "application/x-www-form-urlencoded", Origin: ORIGIN })).status).toBe(200);
		const plain = await post({ "Content-Type": "text/plain" });
		expect(plain.status).toBe(403);
		expect(plain.json.error).toBe("csrf_rejected");
		expect((await post({ "Content-Type": "application/x-www-form-urlencoded", Origin: "https://evil.example" })).status).toBe(403);
		expect((await post({ "Content-Type": "application/json", "Sec-Fetch-Site": "cross-site" })).status).toBe(403);
		expect((await post({ "Content-Type": "application/json", "Sec-Fetch-Site": "same-site" })).status).toBe(403);
		// Safe methods are not affected.
		expect((await request("/api/whoami", { cookies, headers: { "Sec-Fetch-Site": "cross-site" } })).status).toBe(200);
	});
});

describe("optional", () => {
	it("lets anonymous requests through and still identifies signed-in ones", async () => {
		expect((await request("/page")).json).toEqual({ signedIn: null });
		expect((await request("/page", { cookies: { coco_at: fakeAccessToken(2) } })).json).toEqual({ signedIn: "alice" });
		expect((await request("/page", { headers: fakeBearer(FAKE_USERS.bob) })).json).toEqual({ signedIn: null });
		expect((await request("/page", { headers: { Authorization: "Bearer broken" } })).status).toBe(401);
	});
});

describe("web sign-in helpers", () => {
	const json = (body: unknown) => ({ method: "POST", headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.7", "User-Agent": "Mozilla/5.0 (Linux; Android 15) Chrome/140.0" }, body: JSON.stringify(body) });

	it("webLogin sets the cookies and passes the client IP and a client name", async () => {
		await fetchFake("/reset", { method: "POST" });
		const r = await request("/login", json({ username: "alice", password: "password" }));
		expect(r.json).toMatchObject({ ok: true, user: { username: "alice" }, session: { id: "test-session-2" } });
		expect(cookie(r.cookies, "coco_at")).toContain(`coco_at=${fakeAccessToken(2)}`);
		expect(cookie(r.cookies, "coco_rt")).toContain(`coco_rt=${fakeRefreshToken(2)}`);
		const calls = (await (await fetchFake("/calls")).json()) as [string, { client: unknown }][];
		const login = calls.find((c) => c[0] === "login")!;
		expect(login[1].client).toEqual({ kind: "web", name: "Chrome on Android", ip: "198.51.100.7", userAgent: "Mozilla/5.0 (Linux; Android 15) Chrome/140.0" });
	});

	it("webLogin returns errors and MFA challenges without setting cookies; webCompleteMfa finishes", async () => {
		const bad = await request("/login", json({ username: "alice", password: "wrong" }));
		expect(bad.json).toMatchObject({ error: "invalid_credentials", status: 401 });
		expect(bad.cookies).toEqual([]);
		const mfa = await request("/login", json({ username: "tina", password: "password" }));
		expect(mfa.json).toEqual({ mfaRequired: true, mfaToken: "test-mfa-7", methods: ["totp", "recovery"] });
		expect(mfa.cookies).toEqual([]);
		expect((await request("/login/mfa", json({ mfaToken: "test-mfa-7", code: "000000" }))).json.error).toBe("invalid_code");
		const done = await request("/login/mfa", json({ mfaToken: "test-mfa-7", code: "123456" }));
		expect(done.json).toMatchObject({ ok: true, user: { username: "tina" } });
		expect(cookie(done.cookies, "coco_at")).toBeDefined();
	});

	it("webLogout revokes the session and clears the cookies", async () => {
		await fetchFake("/reset", { method: "POST" });
		const r = await request("/logout", { method: "POST", cookies: { coco_at: fakeAccessToken(2), coco_rt: fakeRefreshToken(2) } });
		expect(r.status).toBe(204);
		expect(cookie(r.cookies, "coco_at")).toContain("Max-Age=0");
		expect(cookie(r.cookies, "coco_rt")).toContain("Max-Age=0");
		const calls = (await (await fetchFake("/calls")).json()) as unknown[][];
		expect(calls).toContainEqual(["logout", fakeRefreshToken(2)]);
	});
});

describe("RPC typing through Service<AuthServiceRpc>", () => {
	it("admin calls are typed and checked by the fake", async () => {
		const owner = (await env.AUTH.authenticate(fakeAccessToken(FAKE_USERS.owner)))!;
		const created = await env.AUTH.createUser(owner, { username: "newbie", kind: "member", apps: ["mail"] });
		expect(created).toMatchObject({ user: { username: "newbie" }, password: expect.any(String) });
		const alice = (await env.AUTH.authenticate(fakeAccessToken(FAKE_USERS.alice)))!;
		expect(await env.AUTH.createUser(alice, { username: "x", kind: "member", apps: [] })).toMatchObject({ error: "forbidden", status: 403 });
		expect((await env.AUTH.getUsers([1, 2])).map((u) => u.username)).toEqual(["owner", "alice"]);
	});
});

/** The fake's own fetch handler (call log), through the same service binding's fetch(). */
function fetchFake(path: string, init?: RequestInit) {
	return env.AUTH.fetch(new Request(`https://fake-auth${path}`, init));
}
