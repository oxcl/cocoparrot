// Shared test helpers. Identity comes from the fake Coco Auth (@coco/auth-sdk/testing, see vitest.config.mts):
// the owner is fake user 1 ("owner", password "password"), which maps to the local owner row (id 1, "admin").
// Every phone is its own Coco Auth session (a named fake session), exactly like a real phone signing in.
import { env, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import { expect, vi } from "vitest";

export const BASE = "https://messenger.test";
export const json = { "content-type": "application/json" };
export const OWNER_AUTH_ID = 1;
let seq = 0;
export const unique = () => `s${Date.now()}x${++seq}`;

/** Coco Auth user ids of the users created through POST /api/v1/users (by username), plus the owner. */
const authIds = new Map<string, number>([
	["admin", OWNER_AUTH_ID],
	["owner", OWNER_AUTH_ID],
]);
/** Passwords of created members (the fake keeps them), for web sign-in. */
const passwords = new Map<string, string>([
	["admin", "password"],
	["owner", "password"],
]);

/** A fresh Coco Auth session (access token) for a user: a new phone, CLI or app sign-in. */
export function signIn(username = "admin"): string {
	const id = authIds.get(username);
	if (id === undefined) throw new Error(`unknown test user ${username}`);
	return fakeSessionToken(id, unique().replace(/[^A-Za-z0-9_-]/g, ""));
}

/** A new phone installation id (what the app sends as installationId: Android's ANDROID_ID). */
export const installationId = () => `inst_${unique()}_${crypto.randomUUID().slice(0, 8)}`.replace(/[^A-Za-z0-9_-]/g, "");

/** POST /api/device/register with a session's access token. */
export function register(token: string, body: { installationId?: unknown; name?: unknown; push?: unknown }) {
	return SELF.fetch(`${BASE}/api/device/register`, {
		method: "POST",
		headers: { ...json, authorization: `Bearer ${token}` },
		body: JSON.stringify(body),
	});
}

/** Pairs a phone: signs in (new session) and registers it (a new installation unless given); returns the access token. */
export async function pair(name = "Test phone", username = "admin", installation = installationId()): Promise<string> {
	const token = signIn(username);
	const res = await register(token, { installationId: installation, name });
	expect(res.status).toBe(200);
	return token;
}

/** Phone-only endpoints. */
export function device(token: string, path: string, init: RequestInit = {}) {
	return SELF.fetch(`${BASE}/api/device${path}`, {
		...init,
		headers: { authorization: `Bearer ${token}`, ...json, ...init.headers },
	});
}

/** The public API, with a Bearer token (access token or API key) or a web cookie ("coco_at=…"). */
export async function v1<T = any>(auth: string, path: string, init: Omit<RequestInit, "body"> & { body?: any } = {}): Promise<{ status: number; data: T }> {
	const headers: Record<string, string> = { ...json };
	if (auth.startsWith("coco_at=")) headers.cookie = auth;
	else headers.authorization = `Bearer ${auth}`;
	const res = await SELF.fetch(`${BASE}/api/v1${path}`, {
		...init,
		headers,
		body: init.body === undefined ? undefined : JSON.stringify(init.body),
	});
	const data = await res.json<any>();
	if (path === "/users" && init.method === "POST" && res.status === 201) {
		authIds.set(data.username, data.authUserId);
		if (typeof init.body?.password === "string") passwords.set(data.username, init.body.password);
		else if (data.password) passwords.set(data.username, data.password);
	}
	return { status: res.status, data };
}

/** Web sign-in through the product's /login form (Coco Auth behind it); returns the access cookie "coco_at=…". */
export async function login(username = "admin"): Promise<string> {
	const res = await SELF.fetch(`${BASE}/login`, {
		method: "POST",
		headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
		body: `username=${encodeURIComponent(username === "admin" ? "owner" : username)}&password=${encodeURIComponent(passwords.get(username) ?? "password")}`,
		redirect: "manual",
	});
	expect(res.status).toBe(302);
	const at = res.headers.getSetCookie().find((c) => c.startsWith("coco_at="));
	expect(at).toBeTruthy();
	return at!.split(";")[0];
}

/** A phone with one SIM; returns its token and line id. */
export async function phoneWithLine(name = "Phone", subId = 1, username?: string) {
	const token = await pair(name, username);
	const r = await device(token, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId, slot: 0, number: "+1555000" + subId }] }) });
	const { lines } = await r.json<{ lines: { id: number; subId: number }[] }>();
	return { token, lineId: lines[0].id };
}

export async function upload(token: string, messages: object[]) {
	const res = await device(token, "/messages", { method: "POST", body: JSON.stringify({ messages }) });
	expect(res.status).toBe(200);
	return res.json<{ accepted: number }>();
}

/** Creates a member (password "member-pass-1") or an agent (with a key) through the owner's admin API. */
export async function createUser(cookie: string, kind: "agent" | "member", grants: object[], feed: "new" | "all" = "all") {
	const username = `${kind}${unique()}`.toLowerCase();
	const r = await v1(cookie, "/users", { method: "POST", body: { username, kind, grants, feed, password: kind === "member" ? "member-pass-1" : undefined } });
	expect(r.status).toBe(201);
	return { id: r.data.id as number, authUserId: r.data.authUserId as number, username, key: r.data.key?.key as string };
}

export async function createAgent(cookie: string, grants: object[], feed: "new" | "all" = "all") {
	return (await createUser(cookie, "agent", grants, feed)).key;
}

/** An SMS received by a phone, as it uploads it. */
export const incoming = (localId: number, address: string, date: number, extra: object = {}) => ({
	localId,
	subId: 1,
	address,
	body: `in ${localId}`,
	type: 1,
	date,
	read: false,
	...extra,
});

export const conv = (list: { items: any[] }, key: string) => list.items.find((i) => i.addressKey === key);

/** PUT /api/device/push: how this phone gets its pushes. */
export const setPush = (token: string, push: unknown) => device(token, "/push", { method: "PUT", body: JSON.stringify(push) });

/** Turns FCM on with a throwaway service account and records the data messages sent, by FCM token. */
export async function capturePushes<T>(fn: (pushes: { token: string; data: Record<string, string> }[]) => Promise<T>): Promise<T> {
	const kp = (await crypto.subtle.generateKey(
		{ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
		true,
		["sign", "verify"],
	)) as CryptoKeyPair;
	const der = new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer);
	let bin = "";
	for (const b of der) bin += String.fromCharCode(b);
	const e = env as unknown as { FCM_SERVICE_ACCOUNT?: string };
	e.FCM_SERVICE_ACCOUNT = JSON.stringify({
		project_id: "test",
		client_email: "test@test",
		private_key: `-----BEGIN PRIVATE KEY-----\n${btoa(bin)}\n-----END PRIVATE KEY-----`,
	});
	const pushes: { token: string; data: Record<string, string> }[] = [];
	const realFetch = globalThis.fetch;
	const spy = vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
		const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
		if (url.startsWith("https://oauth2.googleapis.com/")) return new Response(JSON.stringify({ access_token: "t", expires_in: 3600 }));
		if (url.startsWith("https://fcm.googleapis.com/")) {
			const { message } = JSON.parse(String(init?.body));
			pushes.push({ token: message.token, data: message.data });
			return new Response("{}");
		}
		return realFetch(input, init);
	});
	try {
		return await fn(pushes);
	} finally {
		spy.mockRestore();
		delete e.FCM_SERVICE_ACCOUNT;
	}
}

/** Pushes are sent from waitUntil, after the response: give them a moment. */
export const settle = () => new Promise((r) => setTimeout(r, 150));
