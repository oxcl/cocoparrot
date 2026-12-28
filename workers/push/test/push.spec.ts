import { env, runDurableObjectAlarm, runInDurableObject, SELF } from "cloudflare:test";
import { hubFor } from "@coco/push";
import { fakeApiKey, fakeSessionToken } from "@coco/auth-sdk/testing";
import { clearGoogleTokenCache } from "../src/fcm";
import { afterEach, describe, expect, it, vi } from "vitest";

const BASE = "https://push.test";
let seq = 0;
const signIn = (user = 1) => fakeSessionToken(user, `s${Date.now()}x${++seq}`);
const sessionOf = (token: string) => `test-session-${token.slice("test-token-".length)}`;
const installation = () => `inst_${crypto.randomUUID()}`;
const SOCKET = { transport: "socket" };

afterEach(() => {
	vi.restoreAllMocks();
	clearGoogleTokenCache();
});

async function call<T = any>(token: string, method: string, path: string, body?: unknown): Promise<{ status: number; data: T }> {
	const res = await SELF.fetch(`${BASE}/api/v1${path}`, { method, headers: { authorization: `Bearer ${token}`, "content-type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
	return { status: res.status, data: (await res.json()) as T };
}

async function phone(push: unknown = SOCKET, user = 1) {
	const token = signIn(user);
	const installationId = installation();
	const r = await call(token, "POST", "/phone", { installationId, push });
	expect(r.status).toBe(200);
	return { token, installationId, address: (await call(token, "POST", "/addresses")).data.id as string };
}

const send = (id: string, body: string | Uint8Array<ArrayBuffer> = "sealed", headers: Record<string, string> = {}) =>
	SELF.fetch(`${BASE}/p/${id}`, { method: "POST", headers: { "content-encoding": "aes128gcm", ttl: "3600", ...headers }, body });

async function connect(token: string) {
	const res = await SELF.fetch(`${BASE}/api/v1/push/socket`, { headers: { upgrade: "websocket", authorization: `Bearer ${token}` } });
	expect(res.status).toBe(101);
	const got: Record<string, string>[] = [];
	const closed: number[] = [];
	res.webSocket!.addEventListener("message", (e) => void got.push(JSON.parse(String(e.data)).data));
	res.webSocket!.addEventListener("close", (e) => void closed.push(e.code));
	res.webSocket!.accept();
	return { got, closed };
}
const settle = () => new Promise((r) => setTimeout(r, 50));

/** Google: takes keys of "good@p", answers every push with `status`. */
async function google(status = { of: 200 }) {
	const kp = (await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"])) as CryptoKeyPair;
	const der = btoa(String.fromCharCode(...new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer)));
	const sent: { token: string; data: Record<string, string> }[] = [];
	const urls: string[] = [];
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		urls.push(String(input));
		if (String(input).includes("oauth2")) {
			const claims = JSON.parse(atob(new URLSearchParams(String(init!.body)).get("assertion")!.split(".")[1].replace(/-/g, "+").replace(/_/g, "/")));
			return claims.iss === "good@p" ? Response.json({ access_token: "t", expires_in: 3600 }) : new Response("no", { status: 400 });
		}
		sent.push(JSON.parse(String(init!.body)).message);
		return new Response(status.of === 200 ? "{}" : '{"errorCode":"UNREGISTERED"}', { status: status.of });
	});
	const key = (client_email = "good@p") => ({ type: "service_account", project_id: "my-project", client_email, private_key: `-----BEGIN PRIVATE KEY-----\n${der}\n-----END PRIVATE KEY-----`, token_uri: "https://evil.example.org/token" });
	return { key, sent, urls, status };
}

/** The time the phone gave has come. */
async function pass(token: string) {
	const { id } = (await env.DB.prepare("SELECT id FROM push_phones WHERE session_id = ?").bind(sessionOf(token)).first<{ id: string }>())!;
	const hub = hubFor(env, id);
	await runInDurableObject(hub, async (_, state) => {
		const wake = await state.storage.get<{ at: number }>("wake");
		if (wake) await state.storage.put("wake", { ...wake, at: Date.now() - 1 });
	});
	return runDurableObjectAlarm(hub);
}

describe("waking a phone for its next alarm", () => {
	const wake = (token: string, at: unknown) => call(token, "PUT", "/wake", { at });

	it("pushes once when the time has come, whichever way it is reached", async () => {
		const p = await phone();
		const { got } = await connect(p.token);
		const due = Date.now() + 3_600_000;
		expect((await wake(p.token, due)).status).toBe(200);
		await settle();
		expect(got).toEqual([]);
		expect(await pass(p.token)).toBe(true);
		await pass(p.token);
		await settle();
		expect(got).toEqual([{ kind: "sync", app: "cloud" }]);
		await wake(p.token, due);
		await wake(p.token, null);
		await pass(p.token);
		await settle();
		expect(got).toHaveLength(1);
	});

	it("goes through Google where that is the phone's way", async () => {
		const { key, sent } = await google();
		const token = signIn();
		expect((await call(token, "PUT", "/firebase", key())).status).toBe(200);
		expect((await call(token, "POST", "/phone", { installationId: installation(), push: { transport: "fcm", token: "google-token-1" } })).status).toBe(200);
		await wake(token, Date.now() + 3_600_000);
		await pass(token);
		expect(sent.map((m) => [m.token, m.data])).toEqual([["google-token-1", { kind: "sync", app: "cloud" }]]);
		await call(token, "DELETE", "/firebase");
	});

	it("keeps waiting messages as short as before", async () => {
		const p = await phone();
		await wake(p.token, Date.now() + 30 * 86_400_000);
		await send(p.address, "one");
		const { id } = (await env.DB.prepare("SELECT id FROM push_phones WHERE session_id = ?").bind(sessionOf(p.token)).first<{ id: string }>())!;
		const at = await runInDurableObject(hubFor(env, id), (_, state) => state.storage.getAlarm());
		expect(at!).toBeLessThan(Date.now() + 4 * 86_400_000);
	});

	it("refuses what isn't a time, and a phone it doesn't know", async () => {
		const p = await phone();
		for (const at of ["soon", 1.5, -1, undefined]) expect((await wake(p.token, at)).status).toBe(400);
		expect((await wake(signIn(), Date.now())).status).toBe(403);
	});
});

describe("a phone", () => {
	it("gets what was sent to its app, also what came while it was away", async () => {
		const p = await phone();
		const early = await send(p.address, "one");
		expect([early.status, early.headers.get("ttl")]).toEqual([201, "3600"]);
		const { got } = await connect(p.token);
		expect((await send(p.address, "two")).status).toBe(201);
		await settle();
		expect(got.map((d) => [d.kind, d.to, atob(d.body)])).toEqual([["web", p.address, "one"], ["web", p.address, "two"]]);
	});

	it("keeps its addresses when it registers again, and loses them with another sign-in", async () => {
		const p = await phone();
		expect((await call(p.token, "POST", "/phone", { installationId: p.installationId, push: SOCKET })).data).toEqual({ addresses: [p.address], firebaseProject: null, pushTransports: ["socket", "unified"] });
		const { closed } = await connect(p.token);
		const later = signIn();
		expect((await call(later, "POST", "/phone", { installationId: p.installationId })).data.addresses).toEqual([]);
		await settle();
		expect(closed).toEqual([4001]);
		expect((await send(p.address)).status).toBe(404);
		expect((await call(p.token, "POST", "/addresses")).status).toBe(403);
	});

	it("is told once when it was signed out, and its addresses are gone", async () => {
		const p = await phone();
		const { got, closed } = await connect(p.token);
		await (env.AUTH as unknown as { logout(id: string): Promise<unknown> }).logout(sessionOf(p.token));
		expect((await send(p.address)).status).toBe(410);
		expect((await send(p.address)).status).toBe(404);
		await settle();
		expect(got.map((d) => d.notice)).toEqual(["signed-out"]);
		expect(closed).toEqual([4001]);
	});

	it("gets a test of its own", async () => {
		const p = await phone();
		const { got } = await connect(p.token);
		expect((await call(p.token, "POST", "/test")).status).toBe(200);
		await settle();
		expect(got).toMatchObject([{ kind: "notice", notice: "test" }]);
		expect((await call((await phone({ transport: "none" })).token, "POST", "/test")).status).toBe(503);
	});

	it("can take back an address and leave, but not touch another phone's", async () => {
		const [a, b] = [await phone(), await phone(SOCKET, 2)];
		await call(a.token, "DELETE", `/addresses/${b.address}`);
		expect((await send(b.address)).status).toBe(201);
		await call(b.token, "DELETE", `/addresses/${b.address}`);
		expect((await send(b.address)).status).toBe(404);
		expect((await call(a.token, "DELETE", "/phone")).status).toBe(200);
		expect((await send(a.address)).status).toBe(404);
	});
});

describe("the public address", () => {
	it("refuses what isn't a sealed message of the right size", async () => {
		const p = await phone();
		expect((await send(p.address, "x", { "content-encoding": "identity" })).status).toBe(415);
		expect((await send(p.address, new Uint8Array(4097))).status).toBe(413);
		expect((await send(p.address, new Uint8Array(4096))).status).toBe(201);
		expect((await send("nobody")).status).toBe(404);
		expect((await SELF.fetch(`${BASE}/p/${p.address}`)).status).toBe(404);
		const none = await phone({ transport: "none" });
		expect((await send(none.address)).status).toBe(503);
	});

	it("doesn't give a phone that comes back later what was only for the moment", async () => {
		const p = await phone();
		await send(p.address, "now", { ttl: "0" });
		await settle();
		expect((await connect(p.token)).got).toEqual([]);
	});
});

describe("the person's own Firebase", () => {
	it("is taken once Google accepts the key, and used for the phones that want it", async () => {
		const g = await google();
		const p = await phone();
		const fcm = { transport: "fcm", token: "google-token" };
		const use = () => call(p.token, "POST", "/phone", { installationId: p.installationId, push: fcm });
		expect((await use()).status).toBe(409);
		expect((await call(p.token, "PUT", "/firebase", g.key("bad@p"))).status).toBe(400);
		expect((await call(p.token, "PUT", "/firebase", { project_info: {} })).status).toBe(400);
		expect((await call(p.token, "PUT", "/firebase", g.key())).data).toEqual({ firebaseProject: "my-project" });
		expect(g.urls.some((u) => u.includes("evil"))).toBe(false);
		const stored = await env.DB.prepare("SELECT sealed_key FROM push_firebase WHERE user_id = 1").first<string>("sealed_key");
		expect(stored).not.toContain("PRIVATE");
		expect((await use()).data.pushTransports).toEqual(["socket", "unified", "fcm"]);
		// Another user's phones have nothing of it.
		expect((await call(signIn(2), "POST", "/phone", { installationId: installation(), push: fcm })).status).toBe(409);

		expect((await send(p.address, "hi")).status).toBe(201);
		expect(g.sent[0]).toMatchObject({ token: "google-token", data: { kind: "web", to: p.address, body: "aGk" } });
		expect((await send(p.address, new Uint8Array(2901))).status).toBe(413);
		expect((await send(p.address, new Uint8Array(2900).fill(255))).status).toBe(201);
		expect(Object.entries(g.sent[1].data).join("").length).toBeLessThan(4096);

		vi.spyOn(console, "error").mockImplementation(() => {});
		g.status.of = 404;
		expect((await send(p.address)).status).toBe(503);
		await call(p.token, "DELETE", "/firebase");
		expect((await call(p.token, "POST", "/phone", { installationId: p.installationId })).data).toMatchObject({ firebaseProject: null, addresses: [p.address] });
	});
});

it("is only for signed-in phones of users with the app", async () => {
	expect((await call(signIn(5), "POST", "/phone", { installationId: installation() })).status).toBe(403);
	expect((await call(fakeApiKey(1), "POST", "/phone", { installationId: installation() })).status).toBe(403);
	expect((await call("nonsense", "PUT", "/firebase", {})).status).toBe(401);
	const cookie = await SELF.fetch(`${BASE}/api/v1/phone`, { method: "DELETE", headers: { cookie: `coco_at=${signIn()}`, origin: BASE } });
	expect(cookie.status).toBe(403);
});
