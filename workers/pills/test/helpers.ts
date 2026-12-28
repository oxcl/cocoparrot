import { env, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import { pushToken } from "@coco/push/testing";
import { vi } from "vitest";

export { capturePushes, pushToken } from "@coco/push/testing";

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

/** A phone reached through another app on it, such as Coco Cloud ({@link capturePushes}). */
export async function unifiedPhone(userId = OWNER) {
	const address = pushToken();
	return { ...(await phone(userId, { transport: "unified", token: address })), address };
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

