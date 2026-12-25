// Hono middleware and web sign-in helpers for product workers. Products never see passwords' hashes or signing keys:
// everything goes through the AUTH service binding (RPC to the coco-auth worker's AuthService entrypoint).
import type { Context, MiddlewareHandler } from "hono";
import { deleteCookie, getCookie, setCookie } from "hono/cookie";
import { createMiddleware } from "hono/factory";
import {
	isAuthError,
	isMfaChallenge,
	type AuthBinding,
	type AuthError,
	type ClientInfo,
	type Identity,
	type LoginResult,
	type MfaChallenge,
	type PublicUser,
	type TokenPair,
} from "./types";

/** Access-token cookie (HttpOnly; Secure; SameSite=Lax; Path=/), lives as long as the access token. */
export const ACCESS_COOKIE = "coco_at";
/** Refresh-token cookie (same flags), lives as long as the refresh token's idle lifetime. */
export const REFRESH_COOKIE = "coco_rt";
/** Coco Auth refresh tokens expire after 30 days without use (180 days absolute). */
export const REFRESH_COOKIE_MAX_AGE = 30 * 86_400;

/** Bindings and variables the middleware needs. Product env types only have to include these. */
export type CocoAuthEnv = {
	Bindings: { AUTH: AuthBinding };
	Variables: { identity: Identity };
};

export interface CocoAuthOptions {
	/** The product's app name (e.g. "mail"). Users whose `apps` lack it get 403 app_not_allowed. */
	app: string;
	/**
	 * true: requests without credentials (or whose user may not use the app) continue without `identity` instead of
	 * failing. A present but invalid Bearer token still fails with 401.
	 */
	optional?: boolean;
}

const UNSAFE = new Set(["POST", "PUT", "PATCH", "DELETE"]);

/**
 * CSRF defence for cookie-authenticated unsafe requests (Bearer requests are not affected, browsers never add
 * Authorization headers on their own):
 *   - a request that says it comes from another site (Sec-Fetch-Site other than "same-origin", or an Origin header
 *     that differs from the request's origin) is refused;
 *   - otherwise it needs either a same-origin signal (Sec-Fetch-Site: same-origin or a matching Origin) or
 *     Content-Type: application/json (which a cross-site form can't send without a CORS preflight).
 */
export function csrfAllowed(c: Context): boolean {
	if (!UNSAFE.has(c.req.method)) return true;
	const site = c.req.header("Sec-Fetch-Site");
	const origin = c.req.header("Origin");
	const own = new URL(c.req.url).origin;
	if (site && site !== "same-origin") return false;
	if (origin && origin !== own) return false;
	if (site === "same-origin" || origin === own) return true;
	return (c.req.header("Content-Type") ?? "").toLowerCase().startsWith("application/json");
}

/** ClientInfo for a browser request: kind web, a short name from the User-Agent, the real client IP. */
export function webClientInfo(c: Context): ClientInfo {
	const ua = c.req.header("User-Agent") ?? "";
	return { kind: "web", name: describeUserAgent(ua), ip: c.req.header("CF-Connecting-IP") ?? undefined, userAgent: ua.slice(0, 300) || undefined };
}

export function describeUserAgent(ua: string): string {
	const browser = /Edg\//.test(ua) ? "Edge" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : "";
	const os = /Android/.test(ua) ? "Android" : /iPhone|iPad/.test(ua) ? "iOS" : /Windows/.test(ua) ? "Windows" : /Mac OS X/.test(ua) ? "macOS" : /Linux/.test(ua) ? "Linux" : "";
	return browser && os ? `${browser} on ${os}` : browser || os || "Web browser";
}

const cookieBase = { httpOnly: true, secure: true, sameSite: "Lax" as const, path: "/" };

export function setTokenCookies(c: Context, tokens: TokenPair): void {
	setCookie(c, ACCESS_COOKIE, tokens.accessToken, { ...cookieBase, maxAge: tokens.expiresIn });
	setCookie(c, REFRESH_COOKIE, tokens.refreshToken, { ...cookieBase, maxAge: REFRESH_COOKIE_MAX_AGE });
}

export function clearTokenCookies(c: Context): void {
	deleteCookie(c, ACCESS_COOKIE, cookieBase);
	deleteCookie(c, REFRESH_COOKIE, cookieBase);
}

/** True when `token` is a JWT whose exp has passed (or passes within 5 s). Unknown formats: false (ask AUTH). */
function expiredLocally(token: string): boolean {
	const part = token.split(".")[1];
	if (!part) return false;
	try {
		const json = JSON.parse(atob(part.replace(/-/g, "+").replace(/_/g, "/")));
		return typeof json.exp === "number" && json.exp * 1000 <= Date.now() + 5_000;
	} catch {
		return false;
	}
}

const bearerOf = (c: Context) => c.req.header("Authorization")?.match(/^Bearer\s+(\S+)\s*$/i)?.[1];

type Outcome = { identity: Identity | null; reject?: Response };

async function fromCookies(c: Context<CocoAuthEnv>): Promise<Outcome> {
	const at = getCookie(c, ACCESS_COOKIE);
	const rt = getCookie(c, REFRESH_COOKIE);
	if (!at && !rt) return { identity: null };
	if (!csrfAllowed(c)) return { identity: null, reject: c.json({ error: "csrf_rejected", message: "Cross-site request refused." }, 403) };
	if (at && !expiredLocally(at)) {
		const identity = (await c.env.AUTH.authenticate(at)) as Identity | null;
		if (identity) return { identity };
	}
	if (!rt) {
		deleteCookie(c, ACCESS_COOKIE, cookieBase);
		return { identity: null };
	}
	const pair = (await c.env.AUTH.refresh(rt, webClientInfo(c))) as TokenPair | AuthError;
	if (isAuthError(pair)) {
		// A parallel request of the same browser rotated the pair a moment ago; its response carries the new cookies.
		// Don't clear them here (this response may arrive later and would wipe the fresh ones): the client retries.
		if (pair.error === "refresh_superseded") {
			return { identity: null, reject: c.json({ error: "unauthenticated", message: "Session refreshed by a parallel request; retry." }, 401) };
		}
		clearTokenCookies(c);
		return { identity: null };
	}
	setTokenCookies(c, pair);
	return { identity: (await c.env.AUTH.authenticate(pair.accessToken)) as Identity | null };
}

/**
 * Authenticates every request through Coco Auth and sets `c.var.identity`.
 * Credentials: `Authorization: Bearer <access JWT | ck_ key>` (apps, agents) or the coco_at / coco_rt cookies (web;
 * an expired access cookie is refreshed transparently and both cookies are re-set).
 * Fails with 401 {error:"unauthenticated"} (also for a session opened for another app: tokens are app-bound; API
 * keys are not) or 403 {error:"app_not_allowed"} (or 403 csrf_rejected, see csrfAllowed).
 */
export function cocoAuth(options: CocoAuthOptions): MiddlewareHandler<CocoAuthEnv> {
	return createMiddleware<CocoAuthEnv>(async (c, next) => {
		const token = bearerOf(c);
		let outcome: Outcome;
		if (token) {
			const identity = (await c.env.AUTH.authenticate(token)) as Identity | null;
			if (!identity) {
				c.header("WWW-Authenticate", 'Bearer realm="coco"');
				return c.json({ error: "unauthenticated" }, 401);
			}
			outcome = { identity };
		} else {
			outcome = await fromCookies(c);
			if (outcome.reject) return outcome.reject;
		}
		const { identity } = outcome;
		if (!identity) {
			if (options.optional) return next();
			return c.json({ error: "unauthenticated" }, 401);
		}
		if (!identity.apps.includes(options.app)) {
			if (options.optional) return next();
			return c.json({ error: "app_not_allowed", message: `This account may not use ${options.app}.` }, 403);
		}
		// Sessions are bound to the app they were opened for: a console or mail token must not work against messenger,
		// even for a user who may use both. API keys are not app-bound (they still need the app in `apps`, above).
		if (identity.via === "session" && identity.app !== options.app) {
			if (options.optional) return next();
			c.header("WWW-Authenticate", 'Bearer realm="coco", error="invalid_token"');
			return c.json({ error: "unauthenticated", message: `This session was opened for another app, not ${options.app}.` }, 401);
		}
		c.set("identity", identity);
		await next();
	});
}

export type WebLoginResult = { ok: true; user: PublicUser; session: { id: string } } | MfaChallenge | AuthError;

function finishWebLogin(c: Context<CocoAuthEnv>, r: LoginResult): WebLoginResult {
	if (isAuthError(r) || isMfaChallenge(r)) return r;
	setTokenCookies(c, r);
	return { ok: true, user: r.user, session: r.session };
}

/**
 * For a product's own sign-in form: signs in through Coco Auth with the real client IP and, on success, sets the
 * coco_at / coco_rt cookies. With two-step verification on, returns the MfaChallenge: show a code field and call
 * webCompleteMfa with its mfaToken.
 */
// The helpers take any Hono context whose env includes CocoAuthEnv (a product's env has more bindings and variables).
export async function webLogin<E extends CocoAuthEnv>(ctx: Context<E>, req: { username: string; password: string; app: string }): Promise<WebLoginResult> {
	const c = ctx as unknown as Context<CocoAuthEnv>;
	const r = (await c.env.AUTH.login({ username: req.username, password: req.password, app: req.app, client: webClientInfo(c) })) as LoginResult;
	return finishWebLogin(c, r);
}

export async function webCompleteMfa<E extends CocoAuthEnv>(ctx: Context<E>, req: { mfaToken: string; code: string }): Promise<WebLoginResult> {
	const c = ctx as unknown as Context<CocoAuthEnv>;
	const r = (await c.env.AUTH.completeMfa({ mfaToken: req.mfaToken, code: req.code, client: webClientInfo(c) })) as LoginResult;
	return finishWebLogin(c, r);
}

/** Ends the browser's Coco Auth session and clears the cookies. */
export async function webLogout<E extends CocoAuthEnv>(ctx: Context<E>): Promise<void> {
	const c = ctx as unknown as Context<CocoAuthEnv>;
	const rt = getCookie(c, REFRESH_COOKIE);
	const sessionId = c.get("identity")?.sessionId;
	if (rt) await c.env.AUTH.logout(rt);
	else if (sessionId) await c.env.AUTH.logout(sessionId);
	else {
		const at = getCookie(c, ACCESS_COOKIE);
		const identity = at ? ((await c.env.AUTH.authenticate(at)) as Identity | null) : null;
		if (identity?.sessionId) await c.env.AUTH.logout(identity.sessionId);
	}
	clearTokenCookies(c);
}
