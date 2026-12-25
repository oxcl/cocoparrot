/**
 * Firebase Cloud Messaging, HTTP v1 API, from a Worker.
 *
 * A Google service account signs a short JWT (RS256), Google exchanges it for an OAuth access token (cached per
 * isolate until shortly before it expires), and data messages are POSTed to fcm.googleapis.com. Products keep their
 * own decision logic (who to notify, which payload, what to do with dead tokens); this module only delivers.
 *
 * ```ts
 * const fcm = env.FCM_SERVICE_ACCOUNT ? createFcm(env.FCM_SERVICE_ACCOUNT) : null;
 * const r = await fcm?.send(deviceToken, { type: "sync" });
 * if (r && !r.ok && r.unregistered) await forgetToken(deviceToken);
 * ```
 */
import { base64url, pemToDer, utf8Encode } from "./encoding";

/** The fields of a Google service-account JSON key file that are used here. */
export interface ServiceAccount {
	project_id: string;
	client_email: string;
	private_key: string;
	token_uri?: string;
}

export const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
export const GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token";

/** Parses (and minimally validates) a service-account JSON key, e.g. the `FCM_SERVICE_ACCOUNT` secret. */
export function parseServiceAccount(json: string | ServiceAccount): ServiceAccount {
	const sa = typeof json === "string" ? (JSON.parse(json) as ServiceAccount) : json;
	if (!sa?.project_id || !sa.client_email || !sa.private_key) {
		throw new Error("service account JSON needs project_id, client_email and private_key");
	}
	return sa;
}

/** The signed RS256 JWT a service account exchanges for an access token (Google's "JWT bearer" grant). */
export async function serviceAccountJwt(sa: ServiceAccount, scope: string, now = Math.floor(Date.now() / 1000)): Promise<string> {
	const head = base64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
	const body = base64url(
		JSON.stringify({ iss: sa.client_email, scope, aud: sa.token_uri ?? GOOGLE_TOKEN_URI, iat: now, exp: now + 3600 }),
	);
	const key = await crypto.subtle.importKey("pkcs8", pemToDer(sa.private_key), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, [
		"sign",
	]);
	const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, utf8Encode(`${head}.${body}`));
	return `${head}.${body}.${base64url(sig)}`;
}

type FetchLike = (input: string, init?: RequestInit) => Promise<Response>;

/** A Google call that hasn't answered by then has failed: senders wait for it, and so does what they are part of. */
export const GOOGLE_TIMEOUT_MS = 10_000;
/** Access tokens are reused until this long before they expire. */
const TOKEN_MARGIN_MS = 120_000;
const tokenCache = new Map<string, { token: string; expiresAt: number; pending?: undefined } | { pending: Promise<string> }>();

/** Forgets cached access tokens (tests, or after rotating a key). */
export function clearGoogleTokenCache(): void {
	tokenCache.clear();
}

/**
 * An OAuth access token for `scope`, cached per service account + scope for the lifetime of the isolate.
 * Concurrent callers share one in-flight exchange.
 */
export async function googleAccessToken(sa: ServiceAccount, scope: string, fetchImpl: FetchLike = fetch): Promise<string> {
	const cacheKey = `${sa.client_email} ${scope}`;
	const hit = tokenCache.get(cacheKey);
	if (hit?.pending) return hit.pending;
	if (hit && "token" in hit && hit.expiresAt > Date.now() + TOKEN_MARGIN_MS) return hit.token;

	const pending = (async () => {
		const res = await fetchImpl(sa.token_uri ?? GOOGLE_TOKEN_URI, {
			method: "POST",
			signal: AbortSignal.timeout(GOOGLE_TIMEOUT_MS),
			headers: { "content-type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams({
				grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
				assertion: await serviceAccountJwt(sa, scope),
			}).toString(),
		});
		if (!res.ok) throw new Error(`Google token exchange failed: ${res.status} ${(await res.text()).slice(0, 200)}`);
		const json = (await res.json()) as { access_token: string; expires_in: number };
		tokenCache.set(cacheKey, { token: json.access_token, expiresAt: Date.now() + json.expires_in * 1000 });
		return json.access_token;
	})();
	tokenCache.set(cacheKey, { pending });
	try {
		return await pending;
	} catch (err) {
		tokenCache.delete(cacheKey);
		throw err;
	}
}

export interface FcmSendOptions {
	/** Android delivery priority. Default "HIGH" (wakes the device, needed for data-only messages). */
	priority?: "HIGH" | "NORMAL";
	/** Seconds FCM keeps the message for an offline device, e.g. 3600. */
	ttlSec?: number;
	/** Messages with the same collapse key replace each other while the device is offline. */
	collapseKey?: string;
}

export type FcmResult =
	| { ok: true; name?: string }
	| {
			ok: false;
			status: number;
			/** FCM's error body (trimmed). */
			error: string;
			/** The token is dead (app uninstalled / token rotated): the caller should forget it. */
			unregistered: boolean;
	  };

export interface Fcm {
	readonly projectId: string;
	/** Sends one data message. HTTP errors are returned as `{ ok: false }`; network/auth failures throw. */
	send(token: string, data: Record<string, string>, options?: FcmSendOptions): Promise<FcmResult>;
	/** The current access token (mostly for diagnostics and tests). */
	accessToken(): Promise<string>;
}

/** Did FCM say this registration token no longer exists? */
export function isUnregistered(status: number, body: string): boolean {
	return (status === 404 || status === 400) && /UNREGISTERED/.test(body);
}

/** An FCM sender for one service account (the JSON string from a secret, or the parsed object). */
export function createFcm(serviceAccount: string | ServiceAccount, options: { fetch?: FetchLike } = {}): Fcm {
	const sa = parseServiceAccount(serviceAccount);
	const fetchImpl: FetchLike = options.fetch ?? ((input, init) => fetch(input, init));
	const accessToken = () => googleAccessToken(sa, FCM_SCOPE, fetchImpl);
	return {
		projectId: sa.project_id,
		accessToken,
		async send(token, data, opts = {}) {
			const android: Record<string, unknown> = { priority: opts.priority ?? "HIGH" };
			if (opts.ttlSec !== undefined) android.ttl = `${Math.max(0, Math.floor(opts.ttlSec))}s`;
			if (opts.collapseKey) android.collapse_key = opts.collapseKey;
			const res = await fetchImpl(`https://fcm.googleapis.com/v1/projects/${encodeURIComponent(sa.project_id)}/messages:send`, {
				method: "POST",
				headers: { authorization: `Bearer ${await accessToken()}`, "content-type": "application/json" },
				signal: AbortSignal.timeout(GOOGLE_TIMEOUT_MS),
				body: JSON.stringify({ message: { token, data, android } }),
			});
			if (res.ok) {
				const json = (await res.json().catch(() => ({}))) as { name?: string };
				return { ok: true, name: json.name };
			}
			const error = (await res.text()).replace(/\s+/g, " ").slice(0, 500);
			return { ok: false, status: res.status, error, unregistered: isUnregistered(res.status, error) };
		},
	};
}
