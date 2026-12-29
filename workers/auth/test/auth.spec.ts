import { beforeAll, describe, expect, it } from "vitest";
import { exports } from "cloudflare:workers";
import type { TokenResponse } from "@coco/auth-sdk";
import { unb64url } from "../src/lib/encoding";
import { loadKeyRing, signJwt, type AccessClaims } from "../src/lib/jwt";
import { hashPassword, parsePepper } from "../src/lib/password";
import { call, client, createMember, env, freshIp, login, OWNER, ownerSession } from "./helpers";

const decode = (jwt: string) => jwt.split(".").slice(0, 2).map((p) => JSON.parse(new TextDecoder().decode(unb64url(p))));

let owner: TokenResponse;
beforeAll(async () => {
	owner = await ownerSession();
});

describe("setup", () => {
	it("needs the setup token and creates exactly one owner", async () => {
		const bad = await call("POST", "/v1/setup", { body: { setupToken: "nope", username: "x-owner", password: "Another-long-pass-1" } });
		expect(bad.status).toBe(403);
		expect(bad.json.error).toBe("invalid_setup_token");
		const again = await call("POST", "/v1/setup", { body: { setupToken: "test-setup-token", username: "second", password: "Another-long-pass-1" } });
		expect(again.status).toBe(409);
		expect(again.json.error).toBe("already_set_up");
		expect(owner.user).toMatchObject({ username: OWNER.username, kind: "owner", apps: ["mail", "messenger", "birthday", "pills", "calendar", "assistant", "jobs", "dialer", "push"], mfa: false, disabled: false });
	});
});

describe("sign-in", () => {
	it("returns a token response with an EdDSA access token carrying the documented claims", async () => {
		const r = await login(OWNER.username.toUpperCase(), OWNER.password, "mail");
		expect(r.status).toBe(200);
		expect(r.headers.get("Cache-Control")).toBe("no-store");
		expect(r.json).toMatchObject({ tokenType: "Bearer", expiresIn: 600, session: { id: expect.any(String) }, user: { username: OWNER.username } });
		expect(r.json.refreshToken).toMatch(new RegExp(`^crt_${r.json.session.id}\\.[A-Za-z0-9_-]{43}$`));
		const [header, claims] = decode(r.json.accessToken);
		expect(header).toEqual({ alg: "EdDSA", typ: "JWT", kid: "test-active" });
		expect(claims).toMatchObject({ iss: "https://auth.cocoparrot.com", sub: String(r.json.user.id), sid: r.json.session.id, usr: OWNER.username, knd: "owner", app: "mail" });
		expect(claims.exp - claims.iat).toBe(600);
		expect(typeof claims.jti).toBe("string");
	});

	it("answers wrong passwords, unknown users, disabled users and agents the same way", async () => {
		const m = await createMember(owner.accessToken, "disabled-dan");
		await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { disabled: true } });
		const agent = await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "robot-one", kind: "agent", apps: ["mail"] } });
		expect(agent.status).toBe(201);
		const results = await Promise.all([
			login(OWNER.username, "wrong-password-123"),
			login("nobody-here", "wrong-password-123"),
			login("disabled-dan", m.password),
			login("robot-one", "whatever-password-1"),
		]);
		for (const r of results) {
			expect(r.status).toBe(401);
			expect(r.json).toEqual({ error: "invalid_credentials", message: "Wrong username or password." });
		}
	});

	it("spends comparable time on unknown usernames (dummy hash)", async () => {
		const time = async (username: string) => {
			const t0 = Date.now();
			await login(username, "wrong-password-123");
			return Date.now() - t0;
		};
		const known: number[] = [], unknown: number[] = [];
		for (let i = 0; i < 3; i++) {
			known.push(await time(OWNER.username));
			unknown.push(await time(`ghost-${i}`));
		}
		// The fastest of each: a busy machine only ever adds time.
		// Both paths run argon2id (tens of ms); without the dummy hash the unknown path would take ~1 ms.
		expect(Math.min(...unknown)).toBeGreaterThan(Math.min(...known) * 0.5);
		expect(Math.min(...unknown)).toBeGreaterThan(10);
	});

	it("throttles per IP", async () => {
		const ip = freshIp();
		const m = await createMember(owner.accessToken, "ip-throttle-target");
		for (let i = 0; i < 10; i++) expect((await login("ip-throttle-target", "wrong-password-123", "messenger", ip)).status).toBe(401);
		const blocked = await login("ip-throttle-target", m.password, "messenger", ip);
		expect(blocked.status).toBe(429);
		expect(blocked.json.error).toBe("rate_limited");
		expect(blocked.json.retryAfter).toBeGreaterThan(800);
		expect(Number(blocked.headers.get("Retry-After"))).toBe(blocked.json.retryAfter);
		// Another IP is not affected.
		expect((await login("ip-throttle-target", m.password, "messenger")).status).toBe(200);
	});

	it("throttles per username across IPs", async () => {
		const m = await createMember(owner.accessToken, "user-throttle-target");
		for (let i = 0; i < 20; i++) expect((await login("user-throttle-target", "wrong-password-123")).status).toBe(401);
		const blocked = await login("user-throttle-target", m.password);
		expect(blocked.status).toBe(429);
		expect(blocked.json.error).toBe("rate_limited");
	});

	it("rejects bad input with invalid_request", async () => {
		expect((await call("POST", "/v1/login", { body: { username: "a", password: "b", app: "messenger" } })).json.error).toBe("invalid_request");
		const notJson = await exports.default.fetch(new Request("https://auth.cocoparrot.com/v1/login", { method: "POST", body: "username=a" }));
		expect(notJson.status).toBe(400);
	});
});

describe("stored password hashes", () => {
	async function insertUser(username: string, pwHash: string) {
		const r = await env.DB.prepare("INSERT INTO auth_users (username, kind, pw_hash, created_at) VALUES (?, 'member', ?, ?)").bind(username, pwHash, Date.now()).run();
		const id = Number(r.meta.last_row_id);
		await env.DB.prepare("INSERT INTO auth_user_apps (user_id, app) VALUES (?, 'messenger')").bind(id).run();
		return id;
	}
	const storedHash = (id: number) => env.DB.prepare("SELECT pw_hash FROM auth_users WHERE id = ?").bind(id).first<string>("pw_hash");

	it("rejects anything that is not an argon2id hash", async () => {
		const id = await insertUser("other-format", "$pbkdf2-sha256$100000$c2FsdA$aGFzaA");
		expect((await login("other-format", "whatever-password-1")).status).toBe(401);
		expect(await storedHash(id)).toBe("$pbkdf2-sha256$100000$c2FsdA$aGFzaA");
	});

	it("re-hashes a hash made with an older pepper", async () => {
		const pepper = parsePepper(env.PASSWORD_PEPPER);
		const old = await hashPassword({ ...pepper, current: "p1" }, "old-pepper-password");
		expect(old).toContain("pep=p1");
		const id = await insertUser("old-pepper", old);
		expect((await login("old-pepper", "old-pepper-password")).status).toBe(200);
		expect(await storedHash(id)).toContain("pep=p2");
	});
});

describe("refresh tokens", () => {
	it("rotate on every use", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		const r1 = await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } });
		expect(r1.status).toBe(200);
		expect(Object.keys(r1.json).sort()).toEqual(["accessToken", "expiresIn", "refreshToken", "tokenType"]);
		expect(r1.json.refreshToken).not.toBe(s.refreshToken);
		expect(r1.json.refreshToken.startsWith(`crt_${s.session.id}.`)).toBe(true);
		const r2 = await call("POST", "/v1/token", { body: { refreshToken: r1.json.refreshToken } });
		expect(r2.status).toBe(200);
		expect((await call("GET", "/v1/me", { token: r2.json.accessToken })).status).toBe(200);
	});

	it("answer a racing duplicate within 30 s with refresh_superseded and keep the session", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		const r1 = await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } });
		const dup = await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } });
		expect(dup.status).toBe(409);
		expect(dup.json.error).toBe("refresh_superseded");
		expect((await call("POST", "/v1/token", { body: { refreshToken: r1.json.refreshToken } })).status).toBe(200);
	});

	it("revoke the session when an old token is reused after the grace period", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		const r1 = await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } });
		await env.DB.prepare("UPDATE auth_sessions SET rotated_at = rotated_at - 31000 WHERE id = ?").bind(s.session.id).run();
		const reuse = await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } });
		expect(reuse.status).toBe(401);
		expect(reuse.json.error).toBe("invalid_grant");
		// The thief's copy and the legitimate newer token are both dead now.
		expect((await call("POST", "/v1/token", { body: { refreshToken: r1.json.refreshToken } })).json.error).toBe("invalid_grant");
		expect((await call("GET", "/v1/me", { token: r1.json.accessToken })).status).toBe(401);
	});

	it("reject a never-issued secret without ending the session (a known session id is not enough), and expire when idle", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		const forged = `crt_${s.session.id}.${"A".repeat(43)}`;
		expect((await call("POST", "/v1/token", { body: { refreshToken: forged } })).json.error).toBe("invalid_grant");
		expect((await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } })).status).toBe(200);
		const t = (await login(OWNER.username, OWNER.password)).json;
		await env.DB.prepare("UPDATE auth_sessions SET last_used_at = last_used_at - ? WHERE id = ?").bind(31 * 86_400_000, t.session.id).run();
		expect((await call("POST", "/v1/token", { body: { refreshToken: t.refreshToken } })).json.error).toBe("invalid_grant");
		expect((await call("POST", "/v1/token", { body: { refreshToken: "garbage" } })).status).toBe(401);
	});
});

describe("logout", () => {
	it("revokes the session given a bearer access token", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		expect((await call("POST", "/v1/logout", { token: s.accessToken })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: s.accessToken })).status).toBe(401);
		expect((await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } })).json.error).toBe("invalid_grant");
	});

	it("does not end a session given only its id", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		expect((await call("POST", "/v1/logout", { body: { refreshToken: s.session.id } })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: s.accessToken })).status).toBe(200);
		const forged = `crt_${s.session.id}.${"A".repeat(43)}`;
		expect((await call("POST", "/v1/logout", { body: { refreshToken: forged } })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: s.accessToken })).status).toBe(200);
	});

	it("revokes the session given its refresh token", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		expect((await call("POST", "/v1/logout", { body: { refreshToken: s.refreshToken } })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: s.accessToken })).status).toBe(401);
	});
});

describe("self-service", () => {
	it("/v1/me and /v1/sessions", async () => {
		const m = await createMember(owner.accessToken, "sally");
		const a = (await login("sally", m.password)).json;
		const b = (await login("sally", m.password)).json;
		const me = await call("GET", "/v1/me", { token: a.accessToken });
		expect(me.json).toMatchObject({ user: { username: "sally", kind: "member", apps: ["messenger"] }, session: { id: a.session.id, app: "messenger", clientKind: "android", clientName: "Pixel test" } });
		const list = await call("GET", "/v1/sessions", { token: a.accessToken });
		expect(list.json.sessions).toHaveLength(2);
		expect(list.json.sessions.find((x: { id: string }) => x.id === a.session.id).current).toBe(true);
		expect((await call("DELETE", `/v1/sessions/${b.session.id}`, { token: a.accessToken })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: b.accessToken })).status).toBe(401);
		// Someone else's session is invisible to a member; the owner may end it.
		const other = (await login(OWNER.username, OWNER.password)).json;
		expect((await call("DELETE", `/v1/sessions/${other.session.id}`, { token: a.accessToken })).status).toBe(404);
		expect((await call("DELETE", `/v1/sessions/${a.session.id}`, { token: owner.accessToken })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: a.accessToken })).status).toBe(401);
	});

	it("changing the password revokes the other sessions", async () => {
		const m = await createMember(owner.accessToken, "pat");
		const a = (await login("pat", m.password)).json;
		const b = (await login("pat", m.password)).json;
		const wrong = await call("POST", "/v1/password", { token: a.accessToken, body: { currentPassword: "nope-nope-nope", newPassword: "Brand-new-Pass-77" } });
		expect(wrong.status).toBe(403);
		expect(wrong.json.error).toBe("wrong_password");
		const weak = await call("POST", "/v1/password", { token: a.accessToken, body: { currentPassword: m.password, newPassword: "short" } });
		expect(weak.json.error).toBe("weak_password");
		expect((await call("POST", "/v1/password", { token: a.accessToken, body: { currentPassword: m.password, newPassword: "password1234" } })).json.error).toBe("weak_password");
		expect((await call("POST", "/v1/password", { token: a.accessToken, body: { currentPassword: m.password, newPassword: "my-name-is-PAT-ok" } })).json.error).toBe("weak_password");
		expect((await call("POST", "/v1/password", { token: a.accessToken, body: { currentPassword: m.password, newPassword: "Brand-new-Pass-77" } })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: a.accessToken })).status).toBe(200);
		expect((await call("GET", "/v1/me", { token: b.accessToken })).status).toBe(401);
		expect((await call("POST", "/v1/token", { body: { refreshToken: b.refreshToken } })).json.error).toBe("invalid_grant");
		expect((await login("pat", m.password)).status).toBe(401);
		expect((await login("pat", "Brand-new-Pass-77")).status).toBe(200);
	});
});

describe("administration", () => {
	it("is owner-only", async () => {
		const m = await createMember(owner.accessToken, "mallory");
		const s = (await login("mallory", m.password)).json;
		expect((await call("GET", "/v1/users", { token: s.accessToken })).status).toBe(403);
		expect((await call("POST", "/v1/users", { token: s.accessToken, body: { username: "evil", kind: "member", apps: [] } })).status).toBe(403);
		expect((await call("PATCH", `/v1/users/${m.user.id}`, { token: s.accessToken, body: { apps: ["mail", "messenger"] } })).status).toBe(403);
		expect((await call("GET", "/v1/users")).status).toBe(401);
	});

	it("creates members (generated password), agents, and validates input", async () => {
		const gen = await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "Gena", kind: "member", apps: ["mail"] } });
		expect(gen.status).toBe(201);
		expect(gen.json.user).toMatchObject({ username: "gena", kind: "member", apps: ["mail"], mfa: false, disabled: false });
		expect(gen.json.password).toMatch(/^[A-Za-z0-9]{22}$/);
		expect((await login("gena", gen.json.password, "mail")).status).toBe(200);
		const dup = await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "gena", kind: "member", apps: [] } });
		expect(dup.status).toBe(409);
		expect(dup.json.error).toBe("username_taken");
		const agentPw = await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "agent-x", kind: "agent", password: "Some-long-pass-1", apps: [] } });
		expect(agentPw.json.error).toBe("agents_have_no_password");
		const agent = await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "agent-x", kind: "agent", apps: ["mail"] } });
		expect(agent.status).toBe(201);
		expect(agent.json.password).toBeUndefined();
		expect((await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "x", kind: "member", apps: [] } })).json.error).toBe("invalid_username");
		expect((await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "appless", kind: "member", apps: ["fax"] } })).json.error).toBe("unknown_app");
		expect((await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "ownerish", kind: "owner", apps: [] } })).status).toBe(400);
		const list = await call("GET", "/v1/users", { token: owner.accessToken });
		expect(list.json.users.filter((u: { kind: string }) => u.kind === "owner")).toHaveLength(1);
		// The owner can't be disabled or edited through PATCH.
		expect((await call("PATCH", `/v1/users/${owner.user.id}`, { token: owner.accessToken, body: { disabled: true } })).json.error).toBe("cannot_change_owner");
	});

	it("disabling a user revokes their sessions and keys", async () => {
		const m = await createMember(owner.accessToken, "doomed");
		const s = (await login("doomed", m.password)).json;
		const key = (await call("POST", "/v1/keys", { token: s.accessToken, body: { name: "my cli" } })).json;
		expect((await call("GET", "/v1/me", { token: key.key })).status).toBe(200);
		const d = await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { disabled: true } });
		expect(d.json.user.disabled).toBe(true);
		expect((await call("GET", "/v1/me", { token: s.accessToken })).status).toBe(401);
		expect((await call("GET", "/v1/me", { token: key.key })).status).toBe(401);
		expect((await call("POST", "/v1/token", { body: { refreshToken: s.refreshToken } })).json.error).toBe("invalid_grant");
		expect((await login("doomed", m.password)).status).toBe(401);
		// Re-enabling allows sign-in again, but revoked keys stay revoked.
		await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { disabled: false } });
		expect((await login("doomed", m.password)).status).toBe(200);
		expect((await call("GET", "/v1/me", { token: key.key })).status).toBe(401);
	});

	it("owner password reset for a member revokes the member's sessions", async () => {
		const m = await createMember(owner.accessToken, "forgetful");
		const s = (await login("forgetful", m.password)).json;
		const r = await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { password: "Reset-by-owner-42" } });
		expect(r.status).toBe(200);
		expect((await call("GET", "/v1/me", { token: s.accessToken })).status).toBe(401);
		expect((await login("forgetful", "Reset-by-owner-42")).status).toBe(200);
	});
});

describe("app access", () => {
	it("refuses apps the user may not use", async () => {
		const m = await createMember(owner.accessToken, "mail-only", ["mail"]);
		const denied = await login("mail-only", m.password, "messenger");
		expect(denied.status).toBe(403);
		expect(denied.json.error).toBe("app_not_allowed");
		expect((await login("mail-only", m.password, "mail")).status).toBe(200);
		expect((await login("mail-only", m.password, "console")).status).toBe(200);
		await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { apps: ["mail", "messenger"] } });
		expect((await login("mail-only", m.password, "messenger")).status).toBe(200);
		expect((await login(OWNER.username, OWNER.password, "mail")).status).toBe(200);
		expect((await login(OWNER.username, OWNER.password, "fax")).json.error).toBe("app_not_allowed");
	});
});

describe("API keys", () => {
	it("create, use, list and revoke", async () => {
		const m = await createMember(owner.accessToken, "keyholder");
		const s = (await login("keyholder", m.password)).json;
		const created = await call("POST", "/v1/keys", { token: s.accessToken, body: { name: "laptop" } });
		expect(created.status).toBe(201);
		expect(created.json).toMatchObject({ userId: m.user.id, name: "laptop" });
		expect(created.json.key).toMatch(/^ck_[A-Za-z0-9_-]{43}$/);
		const stored = await env.DB.prepare("SELECT key_hash FROM auth_api_keys WHERE id = ?").bind(created.json.id).first<string>("key_hash");
		const digest = [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(created.json.key)))].map((b) => b.toString(16).padStart(2, "0")).join("");
		expect(stored).toBe(digest);
		const me = await call("GET", "/v1/me", { token: created.json.key });
		expect(me.json).toMatchObject({ user: { username: "keyholder" }, session: null });
		// Keys can't do session-only things.
		expect((await call("GET", "/v1/sessions", { token: created.json.key })).json.error).toBe("session_required");
		expect((await call("POST", "/v1/password", { token: created.json.key, body: { currentPassword: m.password, newPassword: "Whatever-pass-99" } })).status).toBe(403);
		const list = await call("GET", "/v1/keys", { token: s.accessToken });
		expect(list.json.keys).toEqual([{ id: created.json.id, userId: m.user.id, name: "laptop", createdAt: expect.any(Number), lastUsedAt: expect.any(Number), revokedAt: null }]);
		// Not for someone else.
		expect((await call("GET", `/v1/keys?userId=${owner.user.id}`, { token: s.accessToken })).status).toBe(403);
		expect((await call("POST", "/v1/keys", { token: s.accessToken, body: { name: "sneaky", userId: owner.user.id } })).status).toBe(403);
		const ownerKey = (await call("POST", "/v1/keys", { token: owner.accessToken, body: { name: "owner key" } })).json;
		expect((await call("DELETE", `/v1/keys/${ownerKey.id}`, { token: s.accessToken })).status).toBe(404);
		expect((await call("DELETE", `/v1/keys/${created.json.id}`, { token: s.accessToken })).status).toBe(204);
		expect((await call("GET", "/v1/me", { token: created.json.key })).status).toBe(401);
		const after = await call("GET", "/v1/keys", { token: s.accessToken });
		expect(after.json.keys[0].revokedAt).toEqual(expect.any(Number));
	});

	it("the owner creates keys for agents and sees every key", async () => {
		const agent = (await call("POST", "/v1/users", { token: owner.accessToken, body: { username: "summariser", kind: "agent", apps: ["mail"] } })).json.user;
		const k = await call("POST", "/v1/keys", { token: owner.accessToken, body: { name: "summariser key", userId: agent.id } });
		expect(k.status).toBe(201);
		const me = await call("GET", "/v1/me", { token: k.json.key });
		expect(me.json.user).toMatchObject({ username: "summariser", kind: "agent", apps: ["mail"] });
		const all = await call("GET", "/v1/keys", { token: owner.accessToken });
		expect(all.json.keys.some((x: { id: number }) => x.id === k.json.id)).toBe(true);
		const theirs = await call("GET", `/v1/keys?userId=${agent.id}`, { token: owner.accessToken });
		expect(theirs.json.keys.map((x: { id: number }) => x.id)).toEqual([k.json.id]);
	});
});

describe("JWKS and signing-key rotation", () => {
	it("publishes every public key and nothing private", async () => {
		const r = await call("GET", "/.well-known/jwks.json");
		expect(r.json.keys.map((k: { kid: string }) => k.kid)).toEqual(["test-active", "test-previous"]);
		for (const k of r.json.keys) {
			expect(k).toMatchObject({ kty: "OKP", crv: "Ed25519", alg: "EdDSA", use: "sig" });
			expect(k.d).toBeUndefined();
		}
		// An independent verifier can check an access token with the published key.
		const s = (await login(OWNER.username, OWNER.password)).json;
		const [h, p, sig] = s.accessToken.split(".");
		const jwk = r.json.keys[0];
		const key = await crypto.subtle.importKey("jwk", { kty: "OKP", crv: "Ed25519", x: jwk.x }, { name: "Ed25519" }, false, ["verify"]);
		expect(await crypto.subtle.verify({ name: "Ed25519" }, key, unb64url(sig), new TextEncoder().encode(`${h}.${p}`))).toBe(true);
	});

	it("accepts tokens signed by an older key that is still listed, rejects unknown/tampered/expired ones", async () => {
		const s = (await login(OWNER.username, OWNER.password)).json;
		const [, claims] = decode(s.accessToken) as [unknown, AccessClaims];
		const previous = await loadKeyRing(env.TEST_PREVIOUS_KEY.startsWith("[") ? env.TEST_PREVIOUS_KEY : `[${env.TEST_PREVIOUS_KEY}]`);
		const oldSigned = await signJwt(previous.active, claims);
		expect((await call("GET", "/v1/me", { token: oldSigned })).status).toBe(200);

		const stranger = await loadKeyRing(JSON.stringify([{ ...(await strangerJwk()), kid: "test-active" }]));
		expect((await call("GET", "/v1/me", { token: await signJwt(stranger.active, claims) })).status).toBe(401);
		const [h, , sig] = s.accessToken.split(".");
		const tampered = `${h}.${btoa(JSON.stringify({ ...claims, knd: "owner", sub: "999" })).replace(/=+$/, "")}.${sig}`;
		expect((await call("GET", "/v1/me", { token: tampered })).status).toBe(401);
		const active = await loadKeyRing(env.AUTH_SIGNING_KEYS);
		const expired = await signJwt(active.active, { ...claims, exp: Math.floor(Date.now() / 1000) - 1 });
		expect((await call("GET", "/v1/me", { token: expired })).status).toBe(401);
	});
});

async function strangerJwk() {
	const pair = (await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"])) as CryptoKeyPair;
	return crypto.subtle.exportKey("jwk", pair.privateKey);
}

describe("RPC AuthService", () => {
	const rpc = () => exports.AuthService;

	it("authenticate() takes access JWTs and ck_ keys", async () => {
		const s = (await login(OWNER.username, OWNER.password, "mail")).json;
		const id = await rpc().authenticate(s.accessToken);
		expect(id).toMatchObject({ userId: owner.user.id, username: OWNER.username, kind: "owner", apps: ["mail", "messenger", "birthday", "pills", "calendar", "assistant", "jobs", "dialer", "push"], via: "session", sessionId: s.session.id, clientName: "Pixel test", app: "mail" });
		const key = (await call("POST", "/v1/keys", { token: owner.accessToken, body: { name: "rpc key" } })).json;
		expect(await rpc().authenticate(key.key)).toMatchObject({ userId: owner.user.id, via: "key", keyId: key.id, clientName: "rpc key" });
		expect(await rpc().authenticate("nonsense")).toBeNull();
		expect(await rpc().authenticate("ck_nonsense")).toBeNull();
	});

	it("login/refresh/logout return values, never throw for expected failures", async () => {
		const ok = await rpc().login({ username: OWNER.username, password: OWNER.password, app: "messenger", client: { kind: "web", name: "Messenger web", ip: freshIp() } });
		expect("accessToken" in ok && ok.tokenType).toBe("Bearer");
		const bad = await rpc().login({ username: OWNER.username, password: "wrong-password-1", app: "messenger", client: { kind: "web", name: "x", ip: freshIp() } });
		expect(bad).toEqual({ error: "invalid_credentials", message: "Wrong username or password.", status: 401 });
		if (!("refreshToken" in ok)) throw new Error("expected tokens");
		const pair = await rpc().refresh(ok.refreshToken, { kind: "web", name: "x" });
		expect("accessToken" in pair).toBe(true);
		expect(await rpc().refresh(ok.refreshToken, { kind: "web", name: "x" })).toMatchObject({ error: "refresh_superseded", status: 409 });
		await rpc().logout(ok.session.id);
		expect(await rpc().authenticate(ok.accessToken)).toBeNull();
	});

	it("admin methods re-check the actor", async () => {
		const ownerId = (await rpc().authenticate(owner.accessToken))!;
		const created = await rpc().createUser(ownerId, { username: "rpc-made", kind: "member", apps: ["messenger"] });
		expect(created).toMatchObject({ user: { username: "rpc-made" }, password: expect.any(String) });
		const forged = { ...ownerId, sessionId: "AAAAAAAAAAAAAAAAAAAAAA" };
		expect(await rpc().createUser(forged, { username: "rpc-forged", kind: "member", apps: [] })).toMatchObject({ error: "unauthenticated", status: 401 });
		const m = await createMember(owner.accessToken, "rpc-member");
		const memberId = (await rpc().authenticate((await login("rpc-member", m.password)).json.accessToken))!;
		expect(await rpc().createUser(memberId, { username: "rpc-evil", kind: "member", apps: [] })).toMatchObject({ error: "forbidden", status: 403 });
		const key = await rpc().createApiKey(memberId, { name: "own" });
		expect(key).toMatchObject({ userId: m.user.id, name: "own" });
		const keys = await rpc().listApiKeys(memberId);
		expect("keys" in keys && keys.keys).toHaveLength(1);
		if (!("id" in key)) throw new Error("expected key");
		expect(await rpc().revokeApiKey(memberId, key.id)).toEqual({ ok: true });
		const upd = await rpc().updateUser(ownerId, m.user.id, { apps: ["mail"] });
		expect(upd).toMatchObject({ user: { apps: ["mail"] } });
		const users = await rpc().getUsers([m.user.id, owner.user.id, 987654]);
		expect(users.map((u) => u.username).sort()).toEqual([OWNER.username, "rpc-member"]);
	});

	it("liveCredentials() reports only sessions and keys that still work", async () => {
		const m = await createMember(owner.accessToken, "rpc-live");
		const a = (await login("rpc-live", m.password)).json;
		const b = (await login("rpc-live", m.password)).json;
		const k1 = (await call("POST", "/v1/keys", { token: a.accessToken, body: { name: "k1" } })).json;
		const k2 = (await call("POST", "/v1/keys", { token: a.accessToken, body: { name: "k2" } })).json;
		const ask = { sessionIds: [a.session.id, b.session.id, "AAAAAAAAAAAAAAAAAAAAAA"], keyIds: [k1.id, k2.id, 987654] };
		expect(await rpc().liveCredentials(ask)).toEqual({ sessionIds: [a.session.id, b.session.id], keyIds: [k1.id, k2.id] });
		await call("POST", "/v1/logout", { token: b.accessToken });
		await call("DELETE", `/v1/keys/${k2.id}`, { token: a.accessToken });
		expect(await rpc().liveCredentials(ask)).toEqual({ sessionIds: [a.session.id], keyIds: [k1.id] });
		// A disabled user has nothing live; an idle session is dead even before it expires.
		await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { disabled: true } });
		expect(await rpc().liveCredentials(ask)).toEqual({ sessionIds: [], keyIds: [] });
		await call("PATCH", `/v1/users/${m.user.id}`, { token: owner.accessToken, body: { disabled: false } });
		const c = (await login("rpc-live", m.password)).json;
		expect((await rpc().liveCredentials({ sessionIds: [c.session.id] })).sessionIds).toEqual([c.session.id]);
		await env.DB.prepare("UPDATE auth_sessions SET last_used_at = ? WHERE id = ?").bind(Date.now() - 31 * 86_400_000, c.session.id).run();
		expect(await rpc().liveCredentials({ sessionIds: [c.session.id] })).toEqual({ sessionIds: [], keyIds: [] });
		expect(await rpc().liveCredentials({})).toEqual({ sessionIds: [], keyIds: [] });
	});
});

describe("headers", () => {
	it("no-store everywhere, JSON 404s, no CORS", async () => {
		const r = await call("GET", "/v1/nope");
		expect(r.status).toBe(404);
		expect(r.json.error).toBe("not_found");
		expect(r.headers.get("Cache-Control")).toBe("no-store");
		const pre = await call("OPTIONS", "/v1/login", { headers: { Origin: "https://evil.example", "Access-Control-Request-Method": "POST" } });
		expect(pre.headers.get("Access-Control-Allow-Origin")).toBeNull();
		void client;
	});
});
