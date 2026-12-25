import { env, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";

export const BASE = "https://birthday.test";
let seq = 0;
export const unique = () => `s${Date.now()}x${++seq}`;

/** Coco Auth users of the fake (vitest.config.mts): the owner, alice and bob (members with the app), mallory (no app). */
export const OWNER = 1;
export const ALICE = 2;
export const BOB = 3;
export const MALLORY = 5;

/** A fresh Coco Auth session (access token) of a user: a new phone or browser. */
export const signIn = (userId = OWNER) => fakeSessionToken(userId, unique().replace(/[^A-Za-z0-9_-]/g, ""));
export const sessionIdOf = (token: string) => `test-session-${token.slice("test-token-".length)}`;

/** The public API with a Bearer token; returns status and parsed body. */
export async function v1<T = any>(token: string, path: string, init: Omit<RequestInit, "body"> & { body?: unknown } = {}): Promise<{ status: number; data: T }> {
	const res = await SELF.fetch(`${BASE}/api/v1${path}`, {
		...init,
		headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
		body: init.body === undefined ? undefined : JSON.stringify(init.body),
	});
	return { status: res.status, data: await res.json<any>() };
}

/** The stand-in for Coco Calendar (fake-calendar.js): `takeTold` says whose changes it was told of since the last time. */
export const calendar = env.CALENDAR as unknown as { takeTold(): Promise<number[]> };

export const birthday = (name: string, month: number, day: number, extra: Record<string, unknown> = {}) => ({
	name,
	events: [{ kind: "birthday", month, day, year: null }],
	...extra,
});
