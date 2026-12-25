import { env, exports } from "cloudflare:workers";
import type { TokenResponse } from "@coco/auth-sdk";

export const OWNER = { username: "owner", password: "Tr0ub4dor-horse-91" };

let ipCounter = 0;
/** A fresh client IP, so tests don't share the per-IP throttle. */
export const freshIp = () => `10.${Math.floor(Math.random() * 200)}.${(ipCounter >> 8) & 255}.${ipCounter++ & 255}`;

export interface CallOptions {
	body?: unknown;
	token?: string;
	ip?: string;
	headers?: Record<string, string>;
}

export async function call(method: string, path: string, opts: CallOptions = {}) {
	const headers: Record<string, string> = { "CF-Connecting-IP": opts.ip ?? freshIp(), ...opts.headers };
	if (opts.body !== undefined) headers["Content-Type"] = "application/json";
	if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
	const res = await exports.default.fetch(
		new Request(`https://auth.cocoparrot.com${path}`, {
			method,
			headers,
			body: opts.body === undefined ? undefined : JSON.stringify(opts.body),
		}),
	);
	const text = await res.text();
	// eslint-disable-next-line @typescript-eslint/no-explicit-any
	const json: any = text ? JSON.parse(text) : null;
	return { status: res.status, json, headers: res.headers };
}

export const client = { kind: "android", name: "Pixel test" } as const;

export async function login(username: string, password: string, app = "messenger", ip?: string) {
	return call("POST", "/v1/login", { body: { username, password, app, client }, ip });
}

/** Creates the owner once per test file (storage is per file), returns a signed-in owner session. */
export async function ownerSession(): Promise<TokenResponse> {
	const s = await call("POST", "/v1/setup", { body: { setupToken: "test-setup-token", ...OWNER } });
	if (s.status !== 201 && s.status !== 409) throw new Error(`setup failed: ${s.status} ${JSON.stringify(s.json)}`);
	const r = await login(OWNER.username, OWNER.password, "console");
	if (r.status !== 200) throw new Error(`owner login failed: ${r.status} ${JSON.stringify(r.json)}`);
	return r.json;
}

export async function createMember(ownerToken: string, username: string, apps: string[] = ["messenger"], password = "Member-W0rd-" + Math.random().toString(36).slice(2, 10)) {
	const r = await call("POST", "/v1/users", { token: ownerToken, body: { username, kind: "member", password, apps } });
	if (r.status !== 201) throw new Error(`create member failed: ${r.status} ${JSON.stringify(r.json)}`);
	return { user: r.json.user, password };
}

export { env };
