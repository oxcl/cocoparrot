// Signing in another Coco app on the same phone: POST /v1/app-codes, then POST /v1/login/app-code.
import { beforeAll, describe, expect, it } from "vitest";
import type { TokenResponse } from "@coco/auth-sdk";
import { call, client, createMember, env, login, ownerSession } from "./helpers";

const ask = (refreshToken: unknown, app: unknown = "pills") => call("POST", "/v1/app-codes", { body: { refreshToken, app } });
const use = (code: unknown, app = "pills") => call("POST", "/v1/login/app-code", { body: { code, app, client: { kind: "android", name: "Pixel test (Coco Pills)" } } });

let owner: TokenResponse;
let member: { username: string; password: string };
const signIn = async (app = "messenger"): Promise<TokenResponse> => (await login(member.username, member.password, app)).json;

beforeAll(async () => {
	owner = await ownerSession();
	const m = await createMember(owner.accessToken, "hopper", ["messenger", "pills"]);
	member = { username: "hopper", password: m.password };
});

describe("app codes", () => {
	it("open a session of its own for the other app, once", async () => {
		const first = await signIn();
		const c = await ask(first.refreshToken);
		expect(c.status).toBe(201);
		expect(c.json).toEqual({ code: expect.stringMatching(/^hop_/), expiresIn: 60 });
		const second = await use(c.json.code);
		expect(second.status).toBe(200);
		expect(second.json.user.username).toBe("hopper");
		expect(second.json.session.id).not.toBe(first.session.id);
		const me = await call("GET", "/v1/me", { token: second.json.accessToken });
		expect(me.json.session).toMatchObject({ app: "pills", clientName: "Pixel test (Coco Pills)" });
		expect((await use(c.json.code)).json.error).toBe("code_expired");
		// Neither session depends on the other: the first token wasn't used up, and signing out of one leaves the other.
		expect((await call("POST", "/v1/token", { body: { refreshToken: first.refreshToken } })).status).toBe(200);
		await call("POST", "/v1/logout", { token: first.accessToken });
		expect((await call("GET", "/v1/me", { token: second.json.accessToken })).status).toBe(200);
	});

	it("end when the first sign-in would have", async () => {
		const first = await signIn();
		const until = Date.now() + 86_400_000;
		await env.DB.prepare("UPDATE auth_sessions SET expires_at = ? WHERE id = ?").bind(until, first.session.id).run();
		const second = await use((await ask(first.refreshToken)).json.code);
		const row = await env.DB.prepare("SELECT expires_at FROM auth_sessions WHERE id = ?").bind(second.json.session.id).first<{ expires_at: number }>();
		expect(row!.expires_at).toBe(until);
	});

	it("need the refresh token: an access token, an API key or a made-up one is not enough", async () => {
		const first = await signIn();
		const key = await call("POST", "/v1/keys", { token: first.accessToken, body: { name: "k" } });
		for (const t of [first.accessToken, key.json.key, `crt_${first.session.id}.${"a".repeat(43)}`, undefined]) {
			const r = await ask(t);
			expect([r.status, r.json.error]).toEqual([401, "invalid_grant"]);
		}
		expect((await call("POST", "/v1/app-codes", { token: first.accessToken, body: { app: "pills" } })).status).toBe(401);
	});

	it("treat an old refresh token as copied, like /v1/token", async () => {
		const first = await signIn();
		await call("POST", "/v1/token", { body: { refreshToken: first.refreshToken } });
		expect((await ask(first.refreshToken)).json.error).toBe("refresh_superseded");
		await env.DB.prepare("UPDATE auth_sessions SET rotated_at = rotated_at - 60000 WHERE id = ?").bind(first.session.id).run();
		expect((await ask(first.refreshToken)).json.error).toBe("invalid_grant");
		expect((await call("GET", "/v1/me", { token: first.accessToken })).status).toBe(401);
	});

	it("work only for the app they were made for, for a minute, while the first session lives", async () => {
		const first = await signIn();
		const wrongApp = (await ask(first.refreshToken)).json.code;
		expect((await use(wrongApp, "messenger")).json.error).toBe("code_expired");
		expect((await use(wrongApp)).json.error).toBe("code_expired");

		const late = (await ask(first.refreshToken)).json.code;
		await env.DB.prepare("UPDATE auth_app_codes SET expires_at = ?").bind(Date.now() - 1).run();
		expect((await use(late)).json.error).toBe("code_expired");

		const ended = (await ask(first.refreshToken)).json.code;
		await call("POST", "/v1/logout", { token: first.accessToken });
		expect((await use(ended)).json.error).toBe("code_expired");
		expect((await use("hop_nope")).status).toBe(401);
	});

	it("respect app access, and never lead to the console", async () => {
		const first = await signIn();
		expect((await ask(first.refreshToken, "mail")).json.error).toBe("app_not_allowed");
		expect((await ask(first.refreshToken, "console")).status).toBe(400);
		const code = (await ask(first.refreshToken)).json.code;
		await call("PATCH", `/v1/users/${first.user.id}`, { token: owner.accessToken, body: { apps: ["messenger"] } });
		expect((await use(code)).json.error).toBe("app_not_allowed");
		await call("PATCH", `/v1/users/${first.user.id}`, { token: owner.accessToken, body: { apps: ["messenger", "pills"] } });
	});

	it("come only from the phone apps, not from a browser or the console", async () => {
		expect((await ask(owner.refreshToken)).status).toBe(403);
		const web = await call("POST", "/v1/login", { body: { ...member, app: "messenger", client: { ...client, kind: "web" } } });
		expect((await ask(web.json.refreshToken)).status).toBe(403);
	});
});
