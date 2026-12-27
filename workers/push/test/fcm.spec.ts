import { beforeEach, describe, expect, it, vi } from "vitest";
import { base64, fromBase64url, utf8Decode } from "@coco/worker-kit";
import { clearGoogleTokenCache, createFcm, FCM_SCOPE, isUnregistered, parseServiceAccount, serviceAccountJwt, type ServiceAccount } from "../src/fcm";

async function serviceAccount(email = "push@proj.iam.gserviceaccount.com") {
	const kp = (await crypto.subtle.generateKey(
		{ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
		true,
		["sign", "verify"],
	)) as CryptoKeyPair;
	const pkcs8 = new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer);
	const pem = `-----BEGIN PRIVATE KEY-----\n${base64(pkcs8).replace(/(.{64})/g, "$1\n")}\n-----END PRIVATE KEY-----\n`;
	const sa: ServiceAccount = { project_id: "proj-1", client_email: email, private_key: pem };
	return { sa, publicKey: kp.publicKey };
}

const decodeJson = (part: string) => JSON.parse(utf8Decode(fromBase64url(part)));

/** A fake Google: token endpoint + FCM send endpoint, recording every call. */
function fakeGoogle(sendStatus: (token: string) => { status: number; body: unknown } = () => ({ status: 200, body: { name: "projects/proj-1/messages/1" } })) {
	const calls: { url: string; init?: RequestInit }[] = [];
	let issued = 0;
	const fetch = async (url: string, init?: RequestInit) => {
		calls.push({ url, init });
		if (url === "https://oauth2.googleapis.com/token") {
			return Response.json({ access_token: `at-${++issued}`, expires_in: 3600 });
		}
		const msg = JSON.parse(String(init?.body)).message;
		const r = sendStatus(msg.token);
		return new Response(typeof r.body === "string" ? r.body : JSON.stringify(r.body), { status: r.status });
	};
	return { fetch, calls, tokenCalls: () => calls.filter((c) => c.url.includes("oauth2")).length };
}

beforeEach(() => clearGoogleTokenCache());

describe("service-account JWT", () => {
	it("has the Google JWT-bearer shape and a valid RS256 signature", async () => {
		const { sa, publicKey } = await serviceAccount();
		const jwt = await serviceAccountJwt(sa, "scope-a", 1000);
		const [h, b, s] = jwt.split(".");
		expect(decodeJson(h)).toEqual({ alg: "RS256", typ: "JWT" });
		expect(decodeJson(b)).toEqual({ iss: sa.client_email, scope: "scope-a", aud: "https://oauth2.googleapis.com/token", iat: 1000, exp: 4600 });
		expect(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", publicKey, fromBase64url(s), new TextEncoder().encode(`${h}.${b}`))).toBe(true);
	});

	it("uses the key file's token_uri as audience when present", async () => {
		const { sa } = await serviceAccount();
		const jwt = await serviceAccountJwt({ ...sa, token_uri: "https://example.test/token" }, FCM_SCOPE, 5);
		expect(decodeJson(jwt.split(".")[1]).aud).toBe("https://example.test/token");
	});

	it("validates service-account JSON", async () => {
		const { sa } = await serviceAccount();
		expect(parseServiceAccount(JSON.stringify(sa)).project_id).toBe("proj-1");
		expect(() => parseServiceAccount("{}")).toThrow(/project_id/);
	});
});

describe("createFcm", () => {
	it("gives up on a Google that doesn't answer, and asks again the next time", async () => {
		const { sa } = await serviceAccount();
		const google = fakeGoogle();
		// The time limit is ours to pull.
		let limit = new AbortController();
		const timeout = vi.spyOn(AbortSignal, "timeout").mockImplementation(() => (limit = new AbortController()).signal);
		let silent = "";
		let asked = () => {};
		const fcm = createFcm(sa, {
			fetch: (url, init) => {
				if (!silent || !url.includes(silent)) return google.fetch(url, init);
				return new Promise((_, reject) => {
					init!.signal!.addEventListener("abort", () => reject(init!.signal!.reason));
					asked();
				});
			},
		});
		try {
			for (const half of ["oauth2", "messages:send"]) {
				clearGoogleTokenCache();
				silent = half;
				const waiting = new Promise<void>((resolve) => (asked = resolve));
				const sent = fcm.send("device-token", {});
				await waiting;
				limit.abort(new Error("timed out"));
				await expect(sent).rejects.toThrow("timed out");
				silent = "";
				expect((await fcm.send("device-token", {})).ok).toBe(true);
			}
		} finally {
			timeout.mockRestore();
		}
	});

	it("exchanges the JWT once and reuses the access token across senders", async () => {
		const { sa } = await serviceAccount();
		const g = fakeGoogle();
		const fcm = createFcm(JSON.stringify(sa), { fetch: g.fetch });
		expect(await fcm.send("device-a", { type: "sync" })).toEqual({ ok: true, name: "projects/proj-1/messages/1" });
		expect(await fcm.send("device-b", { type: "sync" })).toMatchObject({ ok: true });
		// a new sender for the same account (next request in the same isolate) reuses the cached token
		expect(await createFcm(sa, { fetch: g.fetch }).send("device-c", { a: "1" })).toMatchObject({ ok: true });
		expect(g.tokenCalls()).toBe(1);

		const exchange = g.calls[0];
		const form = new URLSearchParams(String(exchange.init?.body));
		expect(form.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
		expect(decodeJson(form.get("assertion")!.split(".")[1]).scope).toBe(FCM_SCOPE);

		const send = g.calls[1];
		expect(send.url).toBe("https://fcm.googleapis.com/v1/projects/proj-1/messages:send");
		expect((send.init?.headers as Record<string, string>).authorization).toBe("Bearer at-1");
		expect(JSON.parse(String(send.init?.body))).toEqual({ message: { token: "device-a", data: { type: "sync" }, android: { priority: "HIGH" } } });
	});

	it("shares one in-flight token exchange between concurrent sends", async () => {
		const { sa } = await serviceAccount();
		const g = fakeGoogle();
		const fcm = createFcm(sa, { fetch: g.fetch });
		await Promise.all(["a", "b", "c", "d"].map((t) => fcm.send(t, {})));
		expect(g.tokenCalls()).toBe(1);
	});

	it("keeps tokens separate per service account", async () => {
		const one = await serviceAccount("one@x.iam");
		const two = await serviceAccount("two@x.iam");
		const g = fakeGoogle();
		await createFcm(one.sa, { fetch: g.fetch }).send("t", {});
		await createFcm(two.sa, { fetch: g.fetch }).send("t", {});
		expect(g.tokenCalls()).toBe(2);
	});

	it("reports unregistered tokens and other errors without throwing", async () => {
		const { sa } = await serviceAccount();
		const g = fakeGoogle((token) =>
			token === "dead"
				? { status: 404, body: { error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } } }
				: { status: 503, body: "Service\n unavailable" },
		);
		const fcm = createFcm(sa, { fetch: g.fetch });
		expect(await fcm.send("dead", {})).toMatchObject({ ok: false, status: 404, unregistered: true });
		expect(await fcm.send("busy", {})).toEqual({ ok: false, status: 503, error: "Service unavailable", unregistered: false });
		expect(isUnregistered(400, '{"errorCode":"UNREGISTERED"}')).toBe(true);
		expect(isUnregistered(500, "UNREGISTERED")).toBe(false);
	});

	it("passes Android options through", async () => {
		const { sa } = await serviceAccount();
		const g = fakeGoogle();
		await createFcm(sa, { fetch: g.fetch }).send("t", { k: "v" }, { priority: "NORMAL", ttlSec: 3600, collapseKey: "sync" });
		expect(JSON.parse(String(g.calls[1].init?.body)).message.android).toEqual({ priority: "NORMAL", ttl: "3600s", collapse_key: "sync" });
	});

	it("throws (and does not cache) when the token exchange fails", async () => {
		const { sa } = await serviceAccount();
		let fail = true;
		const fetch = async (url: string) =>
			url.includes("oauth2")
				? fail
					? new Response("invalid_grant", { status: 400 })
					: Response.json({ access_token: "ok", expires_in: 3600 })
				: Response.json({ name: "n" });
		const fcm = createFcm(sa, { fetch });
		await expect(fcm.send("t", {})).rejects.toThrow(/token exchange failed: 400 invalid_grant/);
		fail = false;
		expect(await fcm.accessToken()).toBe("ok");
	});
});
