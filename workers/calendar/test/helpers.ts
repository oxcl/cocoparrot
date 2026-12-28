import { env, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import type { ServiceError } from "@coco/calendar-sdk";
import { vi } from "vitest";
import type { AppEnv } from "../src/lib";

export { capturePushes, pushToken } from "@coco/push/testing";

export const BASE = "https://calendar.test";
export const appEnv = env as unknown as AppEnv;
let seq = 0;
const unique = () => `s${Date.now()}x${++seq}`;

/** The user without the calendar app. */
export const MALLORY = 5;

/** Users nobody else in the file has. Every spec file starts at its own number, as the fakes are shared between files. */
export const userPool = (first: number) => {
	let next = first;
	return () => next++;
};

/** A fresh Coco Auth session (access token) of a user: a new phone or browser. */
export const signIn = (userId: number) => fakeSessionToken(userId, unique());

/** The public API with a Bearer token; returns status and parsed body. */
export async function v1<T = any>(token: string, path: string, init: { method?: string; body?: unknown } = {}): Promise<{ status: number; data: T }> {
	const res = await SELF.fetch(`${BASE}/api/v1${path}`, {
		method: init.method ?? (init.body === undefined ? "GET" : "POST"),
		headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
		body: init.body === undefined ? undefined : JSON.stringify(init.body),
	});
	return { status: res.status, data: await res.json<any>() };
}

/** One /sync call from a device; everything there is without a cursor. */
export const sync = async (token: string, body: Record<string, unknown> = {}) => {
	const r = await v1(token, "/sync", { body });
	if (r.status !== 200) throw new Error(`sync failed: ${r.status} ${JSON.stringify(r.data)}`);
	return r.data;
};

/** A phone of a user that has synced once: its token, cursor and the first calendar's id. */
export async function phone(userId: number) {
	const token = signIn(userId);
	const first = await sync(token);
	return { token, cursor: first.cursor as number, calendarId: first.calendars.find((c: any) => c.isDefault).id as string };
}

export const calendar = (over: Record<string, unknown> = {}) => ({
	id: crypto.randomUUID(),
	name: "Work",
	color: "#0b8043",
	kind: "own",
	visible: true,
	isDefault: false,
	alerts: [],
	allDayAlerts: [],
	position: 1,
	updatedAt: Date.now(),
	...over,
});

/** A valid event as a phone sends it: 24 December 2026, 18:00–19:00 in Berlin. */
export const event = (calendarId: string, over: Record<string, unknown> = {}) => {
	const id = crypto.randomUUID();
	return { id, calendarId, uid: `${id}@coco`, title: "Dinner", allDay: false, start: "2026-12-24T18:00", end: "2026-12-24T19:00", timeZone: "Europe/Berlin", updatedAt: Date.now(), ...over };
};

export const alert = (before: number, style = "notification") => ({ before, style, snoozeMin: 10, nagEveryMin: 10, nagMax: 6 });

export const byId = (rows: any[], id: string) => rows.find((r) => r.id === id);

/** What the fake Mail answers to a call whose decoded path contains `path`: the first that fits, `once` until it was used. */
export interface Route {
	path: string;
	method?: string;
	accountId?: number;
	status?: number;
	body?: unknown;
	error?: ServiceError;
	once?: boolean;
}

/** Registers a phone reached through another app on it, such as Coco Cloud. */
export const registerUnified = (token: string, address: string, body: { installationId: string; name?: string; timeZone?: string }) =>
	v1(token, "/devices", { body: { ...body, push: { transport: "unified", token: address } } });
