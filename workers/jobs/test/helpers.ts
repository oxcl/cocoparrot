import { env, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import { expect, vi } from "vitest";
import type { Activity } from "../src/activity";
import { effectiveRights, RIGHTS, type Agent, type Right } from "../src/caller";
import type { AppEnv } from "../src/lib";
import { handOut, hold } from "../src/work/claims";
import { SELECT_WORK, type WorkRow } from "../src/work/lifecycle";

export const BASE = "https://jobs.test";
let seq = 0;
export const unique = () => `s${Date.now()}x${++seq}`;
export const uuid = () => crypto.randomUUID();

/** Coco Auth users of the fake (vitest.config.mts): the owner, alice (a member with the app), an agent of nobody, mallory (no app). */
export const OWNER = 1;
export const ALICE = 2;
export const ROBOT = 4;
export const MALLORY = 5;

/** A fresh Coco Auth session (access token) of a user: a new phone or browser. */
export const signIn = (userId = OWNER) => fakeSessionToken(userId, unique().replace(/[^A-Za-z0-9_-]/g, ""));
export const sessionIdOf = (token: string) => `test-session-${token.slice("test-token-".length)}`;

export const installationId = () => `inst_${unique()}_${crypto.randomUUID().slice(0, 8)}`.replace(/[^A-Za-z0-9_-]/g, "");

export interface Answer<T = any> {
	status: number;
	data: T;
}

/** The API with a Bearer token; answers status and parsed body. */
export async function call<T = any>(token: string, method: string, path: string, body?: unknown): Promise<Answer<T>> {
	const res = await SELF.fetch(`${BASE}/api${path}`, {
		method,
		headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
		body: body === undefined ? undefined : JSON.stringify(body),
	});
	const text = await res.text();
	return { status: res.status, data: res.headers.get("content-type")?.includes("json") ? JSON.parse(text) : (text as T) };
}

/** The same, for what has to succeed: answers the body. */
export async function ok<T = any>(token: string, method: string, path: string, body?: unknown): Promise<T> {
	const r = await call<T>(token, method, path, body);
	expect(r.status, `${method} ${path}: ${JSON.stringify(r.data)}`).toBeLessThan(300);
	return r.data;
}

/** Sends bytes as the body (a file, a recording). */
export const send = (token: string, path: string, bytes: Uint8Array<ArrayBuffer>, contentType: string) =>
	SELF.fetch(`${BASE}/api${path}`, { method: "POST", headers: { "content-type": contentType, authorization: `Bearer ${token}` }, body: bytes });

/** An agent made in Control: its id, name and key. */
export async function agent(rights: readonly Right[] = RIGHTS): Promise<{ id: string; name: string; key: string }> {
	const name = `Agent ${unique()}`;
	const r = await ok(signIn(), "POST", "/agents", { name, rights });
	agents.set(r.key, { kind: "agent", id: r.agent.id, name, rights: effectiveRights(rights) });
	return { id: r.agent.id, name, key: r.key };
}
const agents = new Map<string, Agent>();

/** Gives this very piece of work to the agent, as `POST /work/next` does when it is its turn: the piece, with what is for all of its kind beside it. */
export async function given(key: string, id: string): Promise<any> {
	const [e, by] = [env as unknown as AppEnv, agents.get(key)!];
	await hold(e, by, [id]);
	const row = (await e.DB.prepare(`${SELECT_WORK} WHERE work.id = ?`).bind(id).first<WorkRow>())!;
	expect({ status: row.status, agent: row.agent_id }).toEqual({ status: "claimed", agent: by.id });
	const { work, ...rest } = await handOut(e, by, [row]);
	return { ...rest, ...(work as object[])[0] };
}

export const LETTER = { text: "Dear team,\n\nI built it.\n\nKind regards,", sources: [] };

export const JOB = { organization: "Acme GmbH", title: "Engineer", start: "2023-01", end: "2024-06" };

export const entry = (over: Record<string, unknown> = {}) => ok(signIn(), "POST", "/profile/entries", { type: "job", onCv: true, data: JOB, ...over });
export const material = (entryId: string | null, text = `Material ${unique()}`) => ok(signIn(), "POST", "/profile/material", { entryId, text });

/** What an agent sends with a job; every one is another job at another company. */
export const posting = (over: Record<string, unknown> = {}) => {
	const n = unique();
	return { url: `https://jobs.example.com/${n}`, company: `Company ${n}`, title: "Engineer", location: "Berlin", source: "Example board", posting: `We look for an engineer. ${n}`, ...over };
};

/** A job the owner added, with everything known about it: it waits for Judge. */
export const job = async (over: Record<string, unknown> = {}) => (await ok(signIn(), "POST", "/jobs", posting(over))).job;

/** The open or last work of a kind for a job (research: for its company). */
export async function workFor(kind: string, jobId: string): Promise<{ id: string; status: string; attempts: number; claim: string | null }> {
	const row = await env.DB.prepare("SELECT id, status, attempts, claim FROM work WHERE kind = ?1 AND (job_id = ?2 OR company_id = (SELECT company_id FROM jobs WHERE id = ?2)) ORDER BY created_at DESC, rowid DESC").bind(kind, jobId).first();
	expect(row, `${kind} work for ${jobId}`).not.toBeNull();
	return row as { id: string; status: string; attempts: number; claim: string | null };
}

/** Marks the company of the job as researched, `days` ago, with this many contacts. */
export async function researched(jobId: string, days = 1, contacts = 0): Promise<void> {
	const { company_id } = (await env.DB.prepare("SELECT company_id FROM jobs WHERE id = ?").bind(jobId).first<{ company_id: string }>())!;
	await env.DB.prepare("UPDATE companies SET research = '{\"product\":\"Maps\"}', researched_at = ? WHERE id = ?").bind(Date.now() - days * 86_400_000, company_id).run();
	for (let i = 0; i < contacts; i++) await env.DB.prepare("INSERT INTO contacts (id, company_id, name, role, link, facts, matching) VALUES (?, ?, 'A. Example', 'Lead', 'https://example.com', 'f', 'm')").bind(uuid(), company_id).run();
}

/** An application as Write starts it: an approved job, an entry with material and a bullet by the owner, and an agent that writes. */
export async function application(contacts = 0) {
	const owner = signIn();
	const e = await entry();
	const m = await material(e.id);
	const bullet = await ok(owner, "POST", "/profile/bullets", { entryId: e.id, text: `Mine ${unique()}`, sources: [m.id] });
	const j = await job();
	await researched(j.id, 1, contacts);
	await ok(owner, "POST", "/jobs/status", { ids: [j.id], status: "shortlisted" });
	const { key } = await agent(["work"]);
	const get = () => ok(owner, "GET", `/jobs/${j.id}`);
	const claim = async () => {
		const { id } = await workFor("write", j.id);
		return given(key, id);
	};
	const draft = (name: string, over: object = {}) => ({ key: name, entryId: e.id, text: `Draft ${name}`, sources: [m.id], ...over });
	/** The CV: the owner's bullet, and these. */
	const cv = (...bullets: string[]) => ({ entries: [{ id: e.id, bullets: [bullet.id, ...bullets] }] });
	/** Hands in a result for the open work. */
	const complete = async (result: object) => {
		const w = await claim();
		return call(key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, ...result });
	};
	/** The open item of a type, the first or the one about `text`. */
	const item = async (type: string, text = "") => (await get()).items.find((i: { type: string; data: object }) => i.type === type && JSON.stringify(i.data).includes(text));
	return { owner, job: j, entry: e, material: m, bullet, key, get, claim, draft, cv, complete, item };
}

/** Does something with an item, as the owner. */
export const act = (id: string, action: string, body: object = {}) => call(signIn(), "POST", `/today/${id}/${action}`, body);

/** The newest activity, as the owner sees it. */
export const lastActivity = async (): Promise<Activity> => (await ok(signIn(), "GET", "/activity")).activity[0];
export const undo = (id: number) => call<{ activity: Activity; error?: string }>(signIn(), "POST", `/activity/${id}/undo`);

/** An open run of the agent. */
export async function run(agentId: string, closed = false): Promise<string> {
	const id = uuid();
	await env.DB.prepare("INSERT INTO runs (id, agent_id, key, purpose, opened_at, closed_at) VALUES (?, ?, ?, 'test', 1, ?)").bind(id, agentId, id, closed ? 2 : null).run();
	return id;
}

/** A phone: a new session that registered with a way to be notified. `fcm` works inside {@link capturePushes} only. */
export async function phone(transport = "fcm", pushToken: string | undefined = transport === "fcm" ? `fcm-${unique()}-xxxxxxxx` : undefined) {
	const token = signIn();
	const installation = installationId();
	const { deviceId } = await ok(token, "POST", "/devices", { installationId: installation, name: "Test phone", push: { transport, token: pushToken } });
	return { token, installation, pushToken, deviceId: deviceId as string };
}

/** Asks for the socket of a session. */
export const askSocket = (token: string, headers: Record<string, string> = {}) =>
	SELF.fetch(`${BASE}/api/push/socket`, { headers: { upgrade: "websocket", authorization: `Bearer ${token}`, ...headers } });

/** The open socket of a phone, with what arrived on it. */
export async function connect(token: string, headers: Record<string, string> = {}) {
	const res = await askSocket(token, headers);
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	const frames: { id: string; data: Record<string, string> }[] = [];
	let pongs = 0;
	let code: number | null = null;
	ws.addEventListener("message", ({ data }) => {
		if (data === "pong") pongs++;
		else frames.push(JSON.parse(String(data)));
	});
	ws.addEventListener("close", (e) => {
		code = e.code;
	});
	ws.accept();
	return {
		ws,
		frames,
		messages: () => frames.map((f) => f.data.message),
		/** Waits until everything the server sent so far is here. */
		settled: async () => {
			const before = pongs;
			ws.send("ping");
			await vi.waitFor(() => expect(pongs).toBeGreaterThan(before));
		},
		closed: async () => {
			await vi.waitFor(() => expect(code).not.toBeNull());
			return code;
		},
	};
}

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
