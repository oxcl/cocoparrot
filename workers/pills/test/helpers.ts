import { env, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import { vi } from "vitest";

export const BASE = "https://pills.test";
let seq = 0;
export const unique = () => `s${Date.now()}x${++seq}`;

/** Coco Auth users of the fake (vitest.config.mts): the owner, alice (member with the app), mallory (no app). */
export const OWNER = 1;
export const ALICE = 2;
export const MALLORY = 5;

/** A fresh Coco Auth session (access token) of a user: a new phone or browser. */
export const signIn = (userId = OWNER) => fakeSessionToken(userId, unique().replace(/[^A-Za-z0-9_-]/g, ""));
export const sessionIdOf = (token: string) => `test-session-${token.slice("test-token-".length)}`;

export const installationId = () => `inst_${unique()}_${crypto.randomUUID().slice(0, 8)}`.replace(/[^A-Za-z0-9_-]/g, "");

/** The public API with a Bearer token; returns status and parsed body. */
export async function v1<T = any>(token: string, path: string, init: Omit<RequestInit, "body"> & { body?: unknown } = {}): Promise<{ status: number; data: T }> {
	const res = await SELF.fetch(`${BASE}/api/v1${path}`, {
		...init,
		headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
		body: init.body === undefined ? undefined : JSON.stringify(init.body),
	});
	return { status: res.status, data: await res.json<any>() };
}

type Push = { transport: string; token?: string };
export const SOCKET = { transport: "socket" };
export const NONE = { transport: "none" };

/** One POST /devices of a phone. */
export const register = (token: string, body: { installationId: string; push?: unknown; timeZone?: string }) =>
	v1(token, "/devices", { method: "POST", body: { name: "Test phone", ...body } });

/** A phone: a new session that registered with a push transport (left out: none yet). */
export async function phone(userId: number, push?: Push, timeZone?: string) {
	const token = signIn(userId);
	const installation = installationId();
	const r = await register(token, { installationId: installation, push, timeZone });
	if (r.status !== 200) throw new Error(`register failed: ${r.status} ${JSON.stringify(r.data)}`);
	return { token, installation, deviceId: r.data.deviceId as string };
}

/** A phone reached through FCM (inside capturePushes only: the server must be able to). */
export async function fcmPhone(userId = OWNER) {
	const fcmToken = `fcm-${unique()}-xxxxxxxx`;
	return { ...(await phone(userId, { transport: "fcm", token: fcmToken })), fcmToken };
}

export const socketRequest = (headers: Record<string, string>) => SELF.fetch(`${BASE}/api/v1/push/socket`, { headers: { upgrade: "websocket", ...headers } });

/** Opens the phone's push socket and records the data of what arrives on it (and "pong"), and how it was closed. */
export async function connect(token: string) {
	const res = await socketRequest({ authorization: `Bearer ${token}` });
	if (res.status !== 101) throw new Error(`socket failed: ${res.status} ${await res.text()}`);
	const ws = res.webSocket!;
	const got: (Record<string, string> | string)[] = [];
	const ids: string[] = [];
	const closed: number[] = [];
	ws.addEventListener("message", (e) => {
		const text = e.data as string;
		if (!text.startsWith("{")) return void got.push(text);
		const frame = JSON.parse(text) as { id: string; data: Record<string, string> };
		ids.push(frame.id);
		got.push(frame.data);
	});
	ws.addEventListener("close", (e) => void closed.push(e.code));
	ws.accept();
	return { ws, got, ids, closed, headers: res.headers };
}

/** Time for frames to cross. */
export const settle = () => new Promise((r) => setTimeout(r, 50));

const id = () => crypto.randomUUID();

/** A valid pill as a phone sends it (the schedule is daily at 08:00 from today unless overridden). */
export function pill(over: Record<string, unknown> = {}) {
	return {
		id: id(),
		name: `Pill ${unique()}`,
		strength: "",
		form: "tablet",
		doseAmount: 1,
		doseUnit: "tablet",
		color: "#3a7bd5",
		notes: "",
		schedule: { type: "calendar", every: 1, unit: "day", times: ["08:00"], start: "2026-01-01" },
		startAt: Date.parse("2026-01-01T00:00:00Z"),
		reminder: "alarm",
		icon: "💊",
		nightAlarm: false,
		snoozeMin: 10,
		nagEveryMin: 10,
		nagMax: 6,
		missedAfterMin: 120,
		restockThreshold: 10,
		archivedAt: null,
		updatedAt: Date.now(),
		...over,
	};
}

export const dose = (pillId: string, dueAt: number, status = "taken", over: Record<string, unknown> = {}) => ({ pillId, dueAt, status, at: dueAt + 60_000, amount: status === "taken" ? 1 : 0, updatedAt: Date.now(), ...over });

export const stockEntry = (pillId: string, delta: number, kind = "refill", over: Record<string, unknown> = {}) => ({ id: id(), pillId, kind, delta, at: Date.now(), note: "", updatedAt: Date.now(), deleted: false, ...over });

/** One /sync call from a device. */
export const sync = (token: string, body: Record<string, unknown> = {}) => v1(token, "/sync", { method: "POST", body });

/** Turns FCM on with a throwaway service account and records the data messages sent, by FCM token. `fail` makes FCM answer 500. */
export async function capturePushes<T>(fn: (pushes: { token: string; data: Record<string, string> }[], control: { fail: boolean }) => Promise<T>): Promise<T> {
	const kp = (await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"])) as CryptoKeyPair;
	const der = new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer);
	let bin = "";
	for (const b of der) bin += String.fromCharCode(b);
	const e = env as unknown as { FCM_SERVICE_ACCOUNT?: string };
	e.FCM_SERVICE_ACCOUNT = JSON.stringify({ project_id: "test", client_email: "test@test", private_key: `-----BEGIN PRIVATE KEY-----\n${btoa(bin)}\n-----END PRIVATE KEY-----` });
	const pushes: { token: string; data: Record<string, string> }[] = [];
	const control = { fail: false };
	const realFetch = globalThis.fetch;
	const spy = vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
		const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
		if (url.startsWith("https://oauth2.googleapis.com/")) return new Response(JSON.stringify({ access_token: "t", expires_in: 3600 }));
		if (url.startsWith("https://fcm.googleapis.com/")) {
			if (control.fail) return new Response("{}", { status: 500 });
			const { message } = JSON.parse(String(init?.body));
			pushes.push({ token: message.token, data: message.data });
			return new Response("{}");
		}
		return realFetch(input, init);
	});
	try {
		return await fn(pushes, control);
	} finally {
		spy.mockRestore();
		delete e.FCM_SERVICE_ACCOUNT;
	}
}
