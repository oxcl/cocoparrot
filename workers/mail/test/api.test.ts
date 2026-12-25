// End-to-end through the real Worker (SELF) on a migrated local D1, with the fake Coco Auth behind the AUTH binding:
// sign-in, who may call what (owner / member / agent scopes and accounts), administration through Coco Auth, and the shared Hono glue from @coco/worker-kit (errors, security headers, no-store).
import { env, runInDurableObject, SELF } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken, fakeApiKey, fakeSessionToken } from "@coco/auth-sdk/testing";
import { describe, expect, it, vi } from "vitest";

const BASE = "https://mail.cocoparrot.com";
const json = { "content-type": "application/json" };
const bearer = (t: string) => ({ authorization: `Bearer ${t}` });
const OWNER = bearer(fakeAccessToken(FAKE_USERS.owner));
let seq = 0;
const unique = () => `u${Date.now()}x${++seq}`;

async function call(path: string, init: RequestInit & { auth?: Record<string, string> } = {}) {
	const res = await SELF.fetch(`${BASE}${path}`, { ...init, headers: { ...json, ...init.auth, ...(init.headers as Record<string, string>) } });
	const text = await res.text();
	let data: any = null;
	try {
		data = text ? JSON.parse(text) : null;
	} catch {
		data = text;
	}
	return { status: res.status, data, res };
}

async function account(email: string) {
	const r = await env.DB.prepare("INSERT INTO accounts (email, refresh_token_enc) VALUES (?, '-') RETURNING id").bind(email).first<{ id: number }>();
	return r!.id;
}
async function message(accountId: number, id: string, internalDate: number, unread = 1) {
	await env.DB.prepare("INSERT INTO messages (account_id, id, thread_id, internal_date, snippet, labels, unread) VALUES (?, ?, ?, ?, 's', '[\"INBOX\"]', ?)")
		.bind(accountId, id, id, internalDate, unread)
		.run();
}
const fakeCalls = async () => (await (await env.AUTH.fetch(new Request("https://fake/calls"))).json()) as unknown[][];
/** Creates a mail member through the owner's admin API; returns its Coco Auth token and people id. */
async function member(grant: { scopes: string[]; accounts?: number[] | null; perspective?: string }) {
	const r = await call("/api/members", { method: "POST", auth: OWNER, body: JSON.stringify({ username: unique(), ...grant }) });
	expect(r.status).toBe(200);
	return { ...r.data, token: bearer(fakeAccessToken(r.data.authUserId)) } as { id: number; authUserId: number; username: string; password: string; token: Record<string, string> };
}

describe("live events", () => {
	it("answers a tab's ping without waking the hub, and passes events on", async () => {
		const { webSocket: ws } = await SELF.fetch(`${BASE}/ws`, { headers: { upgrade: "websocket", ...OWNER } });
		const got: string[] = [];
		ws!.addEventListener("message", (e) => void got.push(String(e.data)));
		ws!.accept();
		ws!.send("ping");
		await vi.waitFor(() => expect(got).toEqual(["pong"]));
		const hub = env.HUB.get(env.HUB.idFromName("main"));
		await runInDurableObject(hub, (_, state) => expect(state.getWebSockets().some((s) => state.getWebSocketAutoResponseTimestamp(s))).toBe(true));
		await hub.fetch("https://hub/notify", { method: "POST", body: '{"type":"accounts"}' });
		await vi.waitFor(() => expect(got).toEqual(["pong", '{"type":"accounts"}']));
		ws!.close();
	});
});

describe("mail worker basics", () => {
	it("redirects plain HTTP to HTTPS", async () => {
		const res = await SELF.fetch("http://mail.cocoparrot.com/api/me", { redirect: "manual" });
		expect(res.status).toBe(301);
		expect(res.headers.get("location")).toBe("https://mail.cocoparrot.com/api/me");
	});

	it("answers /api with the owner's token, security headers and no-store; /api/me keeps its shape", async () => {
		const { status, data, res } = await call("/api/me", { auth: OWNER });
		expect(status).toBe(200);
		expect(data).toEqual({ owner: "owner", kind: "owner", name: "owner", scopes: ["read", "seen", "organize", "send", "connect"], accounts: null, perspective: "human" });
		expect(res.headers.get("cache-control")).toBe("no-store");
		expect(res.headers.get("x-content-type-options")).toBe("nosniff");
		expect(res.headers.get("x-frame-options")).toBe("SAMEORIGIN");
	});

	it("answers unexpected errors as JSON 500", async () => {
		const ok = await call("/api/inbox?view=inbox", { auth: OWNER });
		expect(ok.status).toBe(200);
		const broken = await SELF.fetch(`${BASE}/api/domains`, { method: "POST", headers: { ...json, ...OWNER }, body: "{not json" });
		expect(broken.status).toBe(500);
		expect(Object.keys((await broken.json()) as object)).toEqual(["error"]);
	});
});

describe("who may call", () => {
	it("401 without credentials, with bad/expired tokens, for disabled users, a forged cookie and another app's session", async () => {
		for (const auth of <Record<string, string>[]>[{}, bearer("nope"), bearer(`test-expired-1`), bearer(fakeAccessToken(FAKE_USERS.dora)), bearer(fakeSessionToken(1, undefined, "messenger")), bearer(fakeSessionToken(1, undefined, "console")), { cookie: "s=forged.cookie" }]) {
			expect((await call("/api/me", { auth })).status).toBe(401);
		}
		expect((await call("/ws", { auth: {} })).status).toBe(401);
	});

	it("403 for a Coco user without the mail app", async () => {
		const r = await call("/api/me", { auth: bearer(fakeAccessToken(FAKE_USERS.bob)) });
		expect(r).toMatchObject({ status: 403, data: { error: "app_not_allowed" } });
	});

	it("a user with mail but no grant gets a people row with no scopes and no accounts", async () => {
		const robot = await call("/api/me", { auth: bearer(fakeApiKey(FAKE_USERS.robot)) });
		expect(robot.data).toMatchObject({ kind: "key", name: "robot", scopes: [], accounts: [] });
		expect((await call("/api/accounts", { auth: bearer(fakeApiKey(FAKE_USERS.robot)) })).status).toBe(403);
		const row = await env.DB.prepare("SELECT kind, scopes FROM people WHERE auth_user_id = ?").bind(FAKE_USERS.robot).first();
		expect(row).toEqual({ kind: "agent", scopes: "[]" });
	});
});

describe("permissions: owner, member, agent", () => {
	it("members get exactly their scopes and accounts", async () => {
		const a = await account(`${unique()}@a.test`);
		const b = await account(`${unique()}@b.test`);
		const m = await member({ scopes: ["read"], accounts: [a] });
		const created = (await fakeCalls()).find((c) => c[0] === "createUser" && (c[2] as any).username === m.username)!;
		expect(created[2]).toMatchObject({ kind: "member", apps: ["mail"] });
		expect(m.password).toEqual(expect.any(String));
		const list = await call("/api/accounts", { auth: m.token });
		expect(list.data.map((x: any) => x.id)).toEqual([a]);
		expect((await call(`/api/messages?account=${b}`, { auth: m.token })).status).toBe(403);
		const send = await call("/api/send", { method: "POST", auth: m.token, body: JSON.stringify({ account: a, to: "x@y.z", subject: "s", text: "t" }) });
		expect(send).toMatchObject({ status: 403, data: { error: "this login/key lacks the 'send' permission" } });
		expect((await call("/api/keys", { auth: m.token })).status).toBe(403);
		expect((await call("/api/members", { auth: m.token })).status).toBe(403);
		expect((await call("/ws", { auth: m.token })).status).toBe(403); // live events need every account
		// The owner widens the grant: effective on the next request.
		expect((await call(`/api/members/${m.id}`, { method: "PATCH", auth: OWNER, body: JSON.stringify({ scopes: ["read", "send"], accounts: [a, b] }) })).status).toBe(200);
		expect((await call("/api/accounts", { auth: m.token })).data.map((x: any) => x.id).sort()).toEqual([a, b].sort());
		const send2 = await call("/api/send", { method: "POST", auth: m.token, body: JSON.stringify({ account: 999999, to: "x@y.z", subject: "s", text: "t" }) });
		expect(send2.status).toBe(403); // account not granted
	});

	it("agents act with their own grant through a Coco Auth key, with their own unread", async () => {
		const a = await account(`${unique()}@agent.test`);
		const before = Date.now() - 60_000;
		const k = await call("/api/keys", { method: "POST", auth: OWNER, body: JSON.stringify({ name: "Triage bot", scopes: ["read", "seen"], accounts: [a] }) });
		expect(k.status).toBe(200);
		expect(k.data).toMatchObject({ id: expect.any(Number), key: expect.stringMatching(/^test-key-/), personId: expect.any(Number), username: expect.stringMatching(/^mail-agent-triage-bot-/) });
		const agent = bearer(k.data.key);
		expect((await call("/api/me", { auth: agent })).data).toMatchObject({ kind: "key", scopes: ["read", "seen"], accounts: [a], perspective: "agent" });
		expect((await call("/api/send", { method: "POST", auth: agent, body: JSON.stringify({ account: a, to: "x@y.z", subject: "s", text: "t" }) })).status).toBe(403);
		expect((await call("/api/keys", { auth: agent })).status).toBe(403);
		// Own unread: mail older than the grant is read for it; marking seen is private to the agent.
		const id = unique();
		await message(a, id, Date.now(), 1);
		await message(a, unique(), before - 3_600_000, 1);
		const inbox = async (auth: Record<string, string>) => (await call(`/api/inbox?view=inbox`, { auth })).data.items.filter((x: any) => x.account_id === a);
		expect((await inbox(agent)).map((x: any) => x.id)).toEqual([id]);
		expect((await call(`/api/messages/${a}/${id}/seen`, { method: "POST", auth: agent, body: JSON.stringify({ seen: true }) })).status).toBe(200);
		expect(await inbox(agent)).toEqual([]);
		expect((await inbox(OWNER)).length).toBe(2); // the owner's (real) unread is untouched
		// Listed with its grant; revoking ends it.
		const keys = (await call("/api/keys", { auth: OWNER })).data;
		expect(keys.find((x: any) => x.id === k.data.id)).toMatchObject({ name: "Triage bot", scopes: ["read", "seen"], accounts: [a], perspective: "agent", revoked_at: null });
		expect((await call(`/api/keys/${k.data.id}`, { method: "DELETE", auth: OWNER })).status).toBe(200);
		expect((await call("/api/me", { auth: agent })).status).toBe(401);
	});

	it("password resets and disabling go to Coco Auth", async () => {
		const m = await member({ scopes: ["read"] });
		const pw = await call(`/api/members/${m.id}/password`, { method: "POST", auth: OWNER });
		expect(pw.data.password).toMatch(/^[A-Za-z0-9]{20}$/);
		expect((await call(`/api/members/${m.id}`, { method: "DELETE", auth: OWNER })).status).toBe(200);
		expect((await fakeCalls()).some((c) => c[0] === "updateUser" && c[2] === m.authUserId && (c[3] as any).disabled === true)).toBe(true);
		expect((await call("/api/me", { auth: m.token })).status).toBe(401);
		const list = (await call("/api/members", { auth: OWNER })).data;
		expect(list.find((x: any) => x.id === m.id)).toMatchObject({ disabled: true });
	});
});

describe("connect flow", () => {
	it("members with connect get a single-use ticket; API keys can't; the ticket opens the provider's consent", async () => {
		const m = await member({ scopes: ["connect"] });
		const start = await call("/api/connect/start", { method: "POST", auth: m.token, body: JSON.stringify({ provider: "google" }) });
		expect(start.status).toBe(200);
		const url = new URL(start.data.url);
		expect(url.pathname).toBe("/auth/google/connect");
		const go = await SELF.fetch(start.data.url, { redirect: "manual" });
		expect(go.status).toBe(302);
		expect(go.headers.get("location")).toMatch(/^https:\/\/accounts\.google\.com\//);
		expect((await SELF.fetch(start.data.url, { redirect: "manual" })).status).toBe(400); // used
		const k = await call("/api/keys", { method: "POST", auth: OWNER, body: JSON.stringify({ name: "c", scopes: ["connect"] }) });
		expect((await call("/api/connect/start", { method: "POST", auth: bearer(k.data.key), body: JSON.stringify({ provider: "google" }) })).status).toBe(403);
		// The web, signed out, is sent to the sign-in page.
		const web = await SELF.fetch(`${BASE}/auth/google/connect`, { redirect: "manual" });
		expect(web.headers.get("location")).toBe("/login.html");
	});
});

describe("web sign-in", () => {
	const post = (path: string, body: object, headers: Record<string, string> = {}) =>
		SELF.fetch(`${BASE}${path}`, { method: "POST", headers: { ...json, origin: BASE, ...headers }, body: JSON.stringify(body) });

	it("status, sign-in, cookies, sign-out", async () => {
		expect(await (await SELF.fetch(`${BASE}/auth/status`)).json()).toEqual({ loggedIn: false });
		const bad = await post("/auth/login", { username: "owner", password: "nope" });
		expect(bad.status).toBe(401);
		expect(await bad.json()).toMatchObject({ error: "wrong username or password" });
		const ok = await post("/auth/login", { username: "owner", password: "password" });
		expect(await ok.json()).toMatchObject({ ok: true, user: { username: "owner" } });
		const at = ok.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!;
		expect(at).toContain("HttpOnly");
		const cookie = at.split(";")[0];
		expect(await (await SELF.fetch(`${BASE}/auth/status`, { headers: { cookie } })).json()).toEqual({ loggedIn: true });
		expect((await call("/api/me", { headers: { cookie } })).data.kind).toBe("owner");
		const out = await post("/auth/logout", {}, { cookie: `${cookie}; coco_rt=test-refresh-1` });
		expect(out.status).toBe(200);
		expect(out.headers.getSetCookie().find((c) => c.startsWith("coco_at="))).toContain("Max-Age=0");
		expect(await fakeCalls()).toContainEqual(["logout", "test-refresh-1"]);
	});

	it("two-step verification", async () => {
		const first = await (await post("/auth/login", { username: "tina", password: "password" })).json<any>();
		expect(first).toEqual({ mfaRequired: true, mfaToken: "test-mfa-7", methods: ["totp", "recovery"] });
		const wrong = await post("/auth/login/mfa", { mfaToken: first.mfaToken, code: "000000" });
		expect(wrong.status).toBe(401);
		const ok = await post("/auth/login/mfa", { mfaToken: first.mfaToken, code: "123456" });
		expect(ok.status).toBe(200);
		expect(ok.headers.getSetCookie().some((c) => c.startsWith("coco_at=test-token-7"))).toBe(true);
	});

	it("CSRF: sign-in needs JSON from this site; cookie writes need JSON or same-origin", async () => {
		const form = await SELF.fetch(`${BASE}/auth/login`, { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" }, body: "username=owner&password=password" });
		expect(form.status).toBe(403);
		expect((await post("/auth/login", { username: "owner", password: "password" }, { origin: "https://evil.example" })).status).toBe(403);
		const cookie = "coco_at=test-token-1";
		const plain = await SELF.fetch(`${BASE}/api/keys`, { method: "POST", headers: { cookie, "content-type": "text/plain" }, body: JSON.stringify({ name: "x", scopes: ["read"] }) });
		expect(plain.status).toBe(403);
		expect(await plain.json()).toMatchObject({ error: "csrf_rejected" });
		const cross = await SELF.fetch(`${BASE}/api/keys`, { method: "POST", headers: { cookie, ...json, "sec-fetch-site": "cross-site" }, body: JSON.stringify({ name: "x", scopes: ["read"] }) });
		expect(cross.status).toBe(403);
	});
});
