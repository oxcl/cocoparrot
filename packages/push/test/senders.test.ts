import { env } from "cloudflare:test";
import { base64, clearGoogleTokenCache } from "@coco/worker-kit";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { deliver, endPush, hubFor, isSupported, keepContainers, parsePushRegistration, refuseUnsupported, supportedTransports, type PushEnv, type PushTarget } from "../src/index";

let withFcm: PushEnv;
beforeAll(async () => {
	const kp = (await crypto.subtle.generateKey(
		{ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
		true,
		["sign", "verify"],
	)) as CryptoKeyPair;
	const der = base64(new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer));
	const private_key = `-----BEGIN PRIVATE KEY-----\n${der}\n-----END PRIVATE KEY-----`;
	withFcm = { PUSH_HUB: env.PUSH_HUB, FCM_SERVICE_ACCOUNT: JSON.stringify({ project_id: "p", client_email: "e@p", private_key }) };
});
afterEach(() => {
	vi.restoreAllMocks();
	clearGoogleTokenCache();
});

/** Google, with "dead-token" unregistered and "busy-token" failing; records the tokens sent to. */
function fakeGoogle(ttls: unknown[] = []) {
	const sent: string[] = [];
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		if (String(input).startsWith("https://oauth2.googleapis.com/")) return Response.json({ access_token: "at", expires_in: 3600 });
		const { token, android } = JSON.parse(String(init?.body)).message;
		sent.push(token);
		ttls.push(android.ttl);
		if (token === "dead-token") return new Response('{"errorCode":"UNREGISTERED"}', { status: 404 });
		if (token === "busy-token") return new Response("busy", { status: 503 });
		return Response.json({});
	});
	return sent;
}

const target = (id: string, transport: PushTarget["transport"], token: string | null = null): PushTarget => ({ id, sessionId: `${id}-session`, transport, token });
const waiting = async (id: string) => {
	const res = await hubFor(env, id).fetch("https://push-hub/", { headers: { upgrade: "websocket", "x-coco-session": `${id}-session` } });
	const got: unknown[] = [];
	res.webSocket!.addEventListener("message", (e) => {
		got.push(JSON.parse(String(e.data)).data);
	});
	res.webSocket!.accept();
	await new Promise((r) => setTimeout(r, 30));
	return got;
};

describe("registration", () => {
	it("accepts each transport with exactly what it needs", () => {
		expect(parsePushRegistration({ transport: "fcm", token: "a-token-of-google" })).toEqual({ transport: "fcm", token: "a-token-of-google" });
		expect(parsePushRegistration({ transport: "socket" })).toEqual({ transport: "socket", token: null });
		expect(parsePushRegistration({ transport: "none" })).toEqual({ transport: "none", token: null });
	});

	it("refuses everything else with a 400", () => {
		for (const bad of [
			undefined,
			null,
			"fcm",
			[],
			{},
			{ transport: "pigeon" },
			{ transport: "toString" },
			{ transport: "fcm" },
			{ transport: "fcm", token: "short" },
			{ transport: "fcm", token: "x".repeat(4097) },
			{ transport: "fcm", token: 12345678 },
			{ transport: "socket", token: "a-token-of-google" },
			{ transport: "none", token: "a-token-of-google" },
		]) {
			expect(() => parsePushRegistration(bad), JSON.stringify(bad)).toThrow(expect.objectContaining({ status: 400 }));
		}
	});

	it("offers fcm only with a usable service account", () => {
		vi.spyOn(console, "error").mockImplementation(() => {});
		expect(supportedTransports({ PUSH_HUB: env.PUSH_HUB })).toEqual(["socket", "unified"]);
		expect(supportedTransports({ PUSH_HUB: env.PUSH_HUB, FCM_SERVICE_ACCOUNT: "{}" })).toEqual(["socket", "unified"]);
		expect(supportedTransports(withFcm)).toEqual(["socket", "unified", "fcm"]);
		expect(isSupported({ PUSH_HUB: env.PUSH_HUB }, "fcm")).toBe(false);
		expect(isSupported({ PUSH_HUB: env.PUSH_HUB }, "none")).toBe(true);
	});

	it("answers 409 push_unsupported only for a transport this server can't deliver through", async () => {
		const res = refuseUnsupported({ PUSH_HUB: env.PUSH_HUB }, { transport: "fcm", token: "a-token-of-google" })!;
		expect(res.status).toBe(409);
		expect(await res.json()).toMatchObject({ error: "push_unsupported", message: expect.any(String), pushTransports: ["socket", "unified"] });
		expect(refuseUnsupported({ PUSH_HUB: env.PUSH_HUB }, { transport: "socket", token: null })).toBeNull();
		expect(refuseUnsupported({ PUSH_HUB: env.PUSH_HUB }, { transport: "none", token: null })).toBeNull();
	});
});

describe("deliver", () => {
	it("uses each phone's own transport and reports the registrations that are gone", async () => {
		vi.spyOn(console, "error").mockImplementation(() => {});
		const sent = fakeGoogle();
		const dead = target("d2", "fcm", "dead-token");
		const data = { kind: "sync", app: "sms" };
		const gone = await deliver(withFcm, [target("d1", "fcm", "good-token"), dead, target("d3", "fcm", "busy-token"), target("d4", "socket"), target("d5", "none")], data);
		expect(gone).toEqual([dead]);
		expect(sent.sort()).toEqual(["busy-token", "dead-token", "good-token"]);
		expect(await waiting("d4")).toEqual([data]);
		expect(await waiting("d5")).toEqual([]);
	});

	it("tells the product how each send went", async () => {
		vi.spyOn(console, "error").mockImplementation(() => {});
		fakeGoogle();
		const results: Record<string, boolean> = {};
		const report = (to: PushTarget, r: { ok: boolean }) => void (results[to.id] = r.ok);
		await deliver(withFcm, [target("r1", "fcm", "good-token"), target("r2", "fcm", "busy-token"), target("r3", "none")], { kind: "sync" }, report);
		await deliver({ PUSH_HUB: env.PUSH_HUB }, [target("r4", "fcm", "good-token")], { kind: "sync" }, report);
		expect(results).toEqual({ r1: true, r2: false, r4: false });
	});

	it("tells Google until when a message is worth delivering", async () => {
		const ttls: unknown[] = [];
		fakeGoogle(ttls);
		const phone = target("t1", "fcm", "good-token");
		await deliver(withFcm, [phone], { kind: "sync" });
		await deliver(withFcm, [phone], { kind: "notice", expiresAt: String(Date.now() + 3_600_500) });
		expect(ttls).toEqual([undefined, "3600s"]);
	});

	it("a socket phone's waiting items can be listed and discarded by their ids", async () => {
		const phone = target("d13", "socket");
		for (const id of ["a", "b"]) await deliver(withFcm, [phone], { kind: "item", id });
		await deliver(withFcm, [phone], { kind: "notice", id: "a" });
		const hub = hubFor(env, "d13");
		expect(await hub.waiting(phone.sessionId)).toEqual(["a", "b"]);
		await hub.discard(phone.sessionId, ["a"]);
		expect(await waiting("d13")).toEqual([{ kind: "item", id: "b" }, { kind: "notice", id: "a" }]);
	});

	it("reports whether a socket phone got it now or gets it when it connects", async () => {
		const phone = target("d-away", "socket");
		const results: unknown[] = [];
		const report = (_: unknown, r: unknown) => void results.push(r);
		await deliver(withFcm, [phone], { kind: "sync" }, report);
		await waiting("d-away");
		await deliver(withFcm, [phone], { kind: "notice" }, report);
		expect(results).toEqual([{ ok: true, waiting: true }, { ok: true, waiting: false }]);
	});

	it("skips phones of a transport this deployment lost, without forgetting them", async () => {
		const sent = fakeGoogle();
		expect(await deliver({ PUSH_HUB: env.PUSH_HUB }, [target("d6", "fcm", "good-token")], { kind: "sync" })).toEqual([]);
		expect(sent).toEqual([]);
	});

	it("keepContainers empties a socket phone's queue of other containers and does nothing for the others", async () => {
		const phone = target("d10", "socket");
		for (const container of ["1", "2"]) await deliver(withFcm, [phone], { kind: "item", container });
		await keepContainers(withFcm, phone, ["2"]);
		expect(await waiting("d10")).toEqual([{ kind: "item", container: "2" }]);
		await keepContainers(withFcm, target("d11", "fcm", "good-token"), []);
		await keepContainers(withFcm, target("d12", "none"), []);
	});

	it("endPush empties a socket phone's queue and does nothing for the others", async () => {
		await deliver(withFcm, [target("d7", "socket")], { kind: "sync" });
		await endPush(withFcm, target("d7", "socket"));
		expect(await waiting("d7")).toEqual([]);
		await endPush(withFcm, target("d8", "fcm", "good-token"));
		await endPush(withFcm, target("d9", "none"));
	});
});
