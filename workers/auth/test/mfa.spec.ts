import { beforeAll, describe, expect, it } from "vitest";
import type { TokenResponse } from "@coco/auth-sdk";
import { AuthFailure } from "../src/errors";
import { AuthCore } from "../src/service";
import { totpCode, totpStep } from "../src/lib/totp";
import { call, createMember, env, login, OWNER, ownerSession } from "./helpers";

let owner: TokenResponse;
beforeAll(async () => {
	owner = await ownerSession();
});

const step = () => totpStep(Date.now());

async function enrol(username: string) {
	const m = await createMember(owner.accessToken, username);
	const s = (await login(username, m.password)).json as TokenResponse;
	const setup = await call("POST", "/v1/mfa/totp/setup", { token: s.accessToken });
	expect(setup.status).toBe(200);
	const secret: string = setup.json.secret;
	expect(secret).toMatch(/^[A-Z2-7]{32}$/);
	expect(setup.json.otpauthUri).toBe(`otpauth://totp/Coco%3A${username}?secret=${secret}&issuer=Coco&algorithm=SHA1&digits=6&period=30`);
	const stored = await env.DB.prepare("SELECT secret_sealed FROM auth_mfa_totp WHERE user_id = ?").bind(m.user.id).first<string>("secret_sealed");
	expect(stored).toMatch(/^v1\.p2\./);
	expect(stored).not.toContain(secret);
	const wrong = await call("POST", "/v1/mfa/totp/confirm", { token: s.accessToken, body: { code: "000000" === (await totpCode(secret, step())) ? "111111" : "000000" } });
	expect(wrong.json.error).toBe("invalid_code");
	const ok = await call("POST", "/v1/mfa/totp/confirm", { token: s.accessToken, body: { code: await totpCode(secret, step() - 1) } });
	expect(ok.status).toBe(200);
	const recoveryCodes: string[] = ok.json.recoveryCodes;
	expect(recoveryCodes).toHaveLength(10);
	for (const c of recoveryCodes) expect(c).toMatch(/^[a-z2-7]{4}-[a-z2-7]{4}-[a-z2-7]{4}-[a-z2-7]{4}$/);
	return { ...m, session: s, secret, recoveryCodes };
}

describe("two-step verification", () => {
	it("enrols, then sign-in needs a TOTP code that works once", async () => {
		const u = await enrol("totp-tina");
		expect((await call("GET", "/v1/me", { token: u.session.accessToken })).json.user.mfa).toBe(true);
		expect((await call("POST", "/v1/mfa/totp/setup", { token: u.session.accessToken })).json.error).toBe("mfa_already_enabled");

		const first = await login("totp-tina", u.password);
		expect(first.status).toBe(200);
		expect(first.json).toEqual({ mfaRequired: true, mfaToken: expect.stringMatching(/^mfa_/), methods: ["totp", "recovery"] });
		const code = await totpCode(u.secret, step());
		const done = await call("POST", "/v1/login/mfa", { body: { mfaToken: first.json.mfaToken, code } });
		expect(done.status).toBe(200);
		expect(done.json).toMatchObject({ tokenType: "Bearer", user: { username: "totp-tina", mfa: true }, session: { id: expect.any(String) } });

		// The same code again (a replay) is refused, even on a fresh challenge.
		const second = await login("totp-tina", u.password);
		const replay = await call("POST", "/v1/login/mfa", { body: { mfaToken: second.json.mfaToken, code } });
		expect(replay.status).toBe(401);
		expect(replay.json.error).toBe("invalid_code");
		// The challenge used a try but is still alive: the next step's code works.
		const next = await call("POST", "/v1/login/mfa", { body: { mfaToken: second.json.mfaToken, code: await totpCode(u.secret, step() + 1) } });
		expect(next.status).toBe(200);
		// A finished challenge can't be used again.
		expect((await call("POST", "/v1/login/mfa", { body: { mfaToken: second.json.mfaToken, code: "123456" } })).json.error).toBe("mfa_expired");
	});

	it("recovery codes work once each", async () => {
		const u = await enrol("recovery-rob");
		const a = await login("recovery-rob", u.password);
		const ok = await call("POST", "/v1/login/mfa", { body: { mfaToken: a.json.mfaToken, code: u.recoveryCodes[0].toUpperCase() } });
		expect(ok.status).toBe(200);
		const b = await login("recovery-rob", u.password);
		const again = await call("POST", "/v1/login/mfa", { body: { mfaToken: b.json.mfaToken, code: u.recoveryCodes[0] } });
		expect(again.json.error).toBe("invalid_code");
		expect((await call("POST", "/v1/login/mfa", { body: { mfaToken: b.json.mfaToken, code: u.recoveryCodes[1].replace(/-/g, "") } })).status).toBe(200);
		const used = await env.DB.prepare("SELECT count(*) AS n FROM auth_recovery_codes WHERE user_id = ? AND used_at IS NOT NULL").bind(u.user.id).first<number>("n");
		expect(used).toBe(2);
	});

	it("a challenge dies after 5 wrong codes or 5 minutes", async () => {
		const u = await enrol("limit-lou");
		const a = await login("limit-lou", u.password);
		const right = await totpCode(u.secret, step());
		const wrongCode = right === "999999" ? "888888" : "999999";
		for (let i = 0; i < 5; i++) expect((await call("POST", "/v1/login/mfa", { body: { mfaToken: a.json.mfaToken, code: wrongCode } })).json.error).toBe("invalid_code");
		expect((await call("POST", "/v1/login/mfa", { body: { mfaToken: a.json.mfaToken, code: right } })).json.error).toBe("mfa_expired");

		const b = await login("limit-lou", u.password);
		await env.DB.prepare("UPDATE auth_mfa_challenges SET expires_at = ? WHERE user_id = ? AND used_at IS NULL").bind(Date.now() - 1, u.user.id).run();
		const late = await call("POST", "/v1/login/mfa", { body: { mfaToken: b.json.mfaToken, code: right } });
		expect(late.status).toBe(401);
		expect(late.json.error).toBe("mfa_expired");
		expect((await call("POST", "/v1/login/mfa", { body: { mfaToken: "mfa_made_up", code: right } })).json.error).toBe("mfa_expired");
	});

	it("disabling needs the password and a code", async () => {
		const u = await enrol("disable-dee");
		const t = u.session.accessToken;
		expect((await call("POST", "/v1/mfa/totp/disable", { token: t, body: { password: "wrong-password-x", code: await totpCode(u.secret, step()) } })).json.error).toBe("wrong_password");
		expect((await call("POST", "/v1/mfa/totp/disable", { token: t, body: { password: u.password, code: "abcdefabcdefabcd" } })).json.error).toBe("invalid_code");
		expect((await call("POST", "/v1/mfa/totp/disable", { token: t, body: { password: u.password, code: u.recoveryCodes[3] } })).status).toBe(204);
		const plain = await login("disable-dee", u.password);
		expect(plain.json.accessToken).toEqual(expect.any(String));
		expect((await call("POST", "/v1/mfa/totp/disable", { token: t, body: { password: u.password, code: "123456" } })).json.error).toBe("mfa_not_enabled");
	});

	it("API keys can't manage two-step verification", async () => {
		const key = (await call("POST", "/v1/keys", { token: owner.accessToken, body: { name: "k" } })).json.key;
		expect((await call("POST", "/v1/mfa/totp/setup", { token: key })).json.error).toBe("session_required");
	});

	it("REQUIRE_OWNER_MFA keeps an owner without 2-step out of the apps (not the console)", async () => {
		const core = new AuthCore({ ...env, REQUIRE_OWNER_MFA: "true" });
		const client = { kind: "web" as const, name: "test" };
		await expect(core.login({ username: OWNER.username, password: OWNER.password, app: "mail", client })).rejects.toMatchObject({ code: "mfa_enrollment_required", status: 403 });
		await expect(core.login({ username: OWNER.username, password: OWNER.password, app: "console", client })).resolves.toMatchObject({ tokenType: "Bearer" });
		void AuthFailure;
	});
});
