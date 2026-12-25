// A fake Coco Auth worker for product tests. Plain JavaScript on purpose: Miniflare loads auxiliary workers as-is.
// Load it with fakeAuthWorker() from "@coco/auth-sdk/testing/vitest" and bind it like the real one:
//   "services": [{ "binding": "AUTH", "service": "coco-auth", "entrypoint": "AuthService" }]
//
// Users come from the FAKE_AUTH_USERS binding (JSON array) or DEFAULT_USERS below, plus users created through
// createUser (kept in memory for the life of the fake's isolate). Tokens are predictable:
//   test-token-<userId>[.<name>][@<app>]   a valid access token. Session id "test-session-<userId>[.<name>][@<app>]",
//                                          opened for <app> (default: FAKE_AUTH_SESSION_APP, else the user's first app).
//                                          Named sessions (".<name>") are separate sessions of the same user (several
//                                          phones) and can be revoked with logout(); the unnamed default ones can't.
//   test-expired-<userId>                  an expired access token (authenticate → null)
//   test-key-<userId>                      a valid API key (keyId = userId)
//   test-key-<userId>.<keyId>              a key made by createApiKey (stops working once revoked)
//   test-refresh-<userId>[.<name>][@<app>] a refresh token: refresh() → the matching test-token / test-refresh pair
//   test-refresh-superseded-<id>           refresh() → AuthError 409 refresh_superseded
// login(): username + the user's password (default "password"); users with mfa:true get an MfaChallenge
// (mfaToken "test-mfa-<userId>[@<app>]", code "123456"). Disabled users never authenticate.
// GET /calls (through the AUTH binding's fetch()) returns the RPC calls made so far; POST /reset clears them.
import { WorkerEntrypoint } from "cloudflare:workers";

export const DEFAULT_APPS = ["mail", "messenger"];
export const DEFAULT_USERS = [
	{ id: 1, username: "owner", kind: "owner", apps: DEFAULT_APPS },
	{ id: 2, username: "alice", kind: "member", apps: ["mail", "messenger"] },
	{ id: 3, username: "bob", kind: "member", apps: ["messenger"] },
	{ id: 4, username: "robot", kind: "agent", apps: ["mail", "messenger"] },
	{ id: 5, username: "mallory", kind: "member", apps: [] },
	{ id: 6, username: "dora", kind: "member", apps: ["mail", "messenger"], disabled: true },
	{ id: 7, username: "tina", kind: "member", apps: ["mail", "messenger"], mfa: true },
];

const calls = [];
// In-memory state changed through the admin RPCs.
const created = [];
const patches = new Map(); // user id → { disabled?, apps?, password? }
const keys = []; // { id, userId, name, createdAt, lastUsedAt, revokedAt }
const revokedSessions = new Set();
let nextUserId = 1000;
let nextKeyId = 5000;

function users(env) {
	const list = env.FAKE_AUTH_USERS ? JSON.parse(env.FAKE_AUTH_USERS) : DEFAULT_USERS;
	const apps = env.FAKE_AUTH_APPS ? JSON.parse(env.FAKE_AUTH_APPS) : DEFAULT_APPS;
	return [...list, ...created].map((u) => {
		const x = { password: "password", mfa: false, disabled: false, createdAt: 0, ...u, ...(patches.get(u.id) ?? {}) };
		return { ...x, apps: x.kind === "owner" ? apps : (x.apps ?? []) };
	});
}

const publicUser = (u) => ({ id: u.id, username: u.username, kind: u.kind, apps: u.apps, mfa: !!u.mfa, disabled: !!u.disabled, createdAt: u.createdAt });

const err = (status, error, extra = {}) => ({ error, status, ...extra });

function idFrom(token, prefix) {
	const m = typeof token === "string" && token.startsWith(prefix) ? token.slice(prefix.length) : null;
	return m && /^\d+$/.test(m) ? Number(m) : null;
}

/** "<id>[.<name>][@<app>]" after `prefix` → { id, name, app } or null. */
function parse(token, prefix) {
	if (typeof token !== "string" || !token.startsWith(prefix)) return null;
	const m = token.slice(prefix.length).match(/^(\d+)(?:\.([A-Za-z0-9_-]+))?(?:@([a-z0-9-]+))?$/);
	return m ? { id: Number(m[1]), name: m[2] ?? null, app: m[3] ?? null } : null;
}

const suffix = (t) => `${t.name ? `.${t.name}` : ""}${t.app ? `@${t.app}` : ""}`;
const sessionId = (t) => `test-session-${t.id}${suffix(t)}`;
const pair = (t) => ({ accessToken: `test-token-${t.id}${suffix(t)}`, refreshToken: `test-refresh-${t.id}${suffix(t)}`, tokenType: "Bearer", expiresIn: 600 });

/** GET /calls → the RPC calls so far; POST /reset clears them. Reachable through the AUTH binding's fetch(). */
function debugFetch(request) {
	const url = new URL(request.url);
	if (url.pathname === "/calls") return Response.json(calls);
	if (url.pathname === "/reset" && request.method === "POST") {
		calls.length = 0;
		return new Response(null, { status: 204 });
	}
	return new Response("fake coco-auth", { status: 404 });
}

export class AuthService extends WorkerEntrypoint {
	fetch(request) {
		return debugFetch(request);
	}

	#find(id) {
		return users(this.env).find((u) => u.id === id && !u.disabled) ?? null;
	}

	#defaultApp(u) {
		return this.env.FAKE_AUTH_SESSION_APP || u.apps[0] || "test";
	}

	/** The token descriptor for a session of `u` opened for `app` (no "@app" when it's the default one). */
	#session(u, name, app) {
		return { id: u.id, name, app: app && app !== this.#defaultApp(u) ? app : null };
	}

	#identity(u, t) {
		return { userId: u.id, username: u.username, kind: u.kind, apps: u.apps, via: "session", sessionId: sessionId(t), clientName: "Test client", app: t.app ?? this.#defaultApp(u) };
	}

	#tokens(u, app) {
		const t = this.#session(u, null, app);
		return { ...pair(t), session: { id: sessionId(t) }, user: publicUser(u) };
	}

	async authenticate(token) {
		calls.push(["authenticate", token]);
		const st = parse(token, "test-token-");
		if (st) {
			const u = this.#find(st.id);
			if (!u || u.kind === "agent" || revokedSessions.has(sessionId(st))) return null;
			return this.#identity(u, st);
		}
		const kt = parse(token, "test-key-");
		if (kt && !kt.app) {
			const u = this.#find(kt.id);
			if (!u) return null;
			let keyId = u.id;
			let clientName = `test key ${kt.id}`;
			if (kt.name) {
				const k = keys.find((x) => String(x.id) === kt.name && x.userId === u.id && !x.revokedAt);
				if (!k) return null;
				keyId = k.id;
				clientName = k.name;
			}
			return { userId: u.id, username: u.username, kind: u.kind, apps: u.apps, via: "key", keyId, clientName };
		}
		return null;
	}

	async login(req) {
		calls.push(["login", { ...req, password: "***" }]);
		const u = users(this.env).find((x) => x.username === String(req?.username ?? "").toLowerCase());
		if (!u || u.disabled || u.kind === "agent" || u.password !== req.password) return err(401, "invalid_credentials", { message: "Wrong username or password." });
		if (req.app !== "console" && !u.apps.includes(req.app)) return err(403, "app_not_allowed");
		const t = this.#session(u, null, req.app);
		if (u.mfa) return { mfaRequired: true, mfaToken: `test-mfa-${u.id}${t.app ? `@${t.app}` : ""}`, methods: ["totp", "recovery"] };
		return this.#tokens(u, req.app);
	}

	async completeMfa(req) {
		calls.push(["completeMfa", req]);
		const t = parse(req?.mfaToken, "test-mfa-");
		const u = t === null ? null : this.#find(t.id);
		if (!u) return err(401, "mfa_expired");
		if (req.code !== "123456") return err(401, "invalid_code");
		return this.#tokens(u, t.app);
	}

	async refresh(refreshToken, client) {
		calls.push(["refresh", refreshToken, client]);
		if (idFrom(refreshToken, "test-refresh-superseded-") !== null) return err(409, "refresh_superseded");
		const t = parse(refreshToken, "test-refresh-");
		return t && this.#find(t.id) && !revokedSessions.has(sessionId(t)) ? pair(t) : err(401, "invalid_grant");
	}

	async logout(sessionIdOrRefreshToken) {
		calls.push(["logout", sessionIdOrRefreshToken]);
		const t = parse(sessionIdOrRefreshToken, "test-refresh-") ?? parse(sessionIdOrRefreshToken, "test-session-");
		// Only named sessions can be revoked, so the default test-token-<id> keeps working across tests.
		if (t?.name) revokedSessions.add(sessionId(t));
	}

	async getUsers(ids) {
		calls.push(["getUsers", ids]);
		return users(this.env).filter((u) => ids.includes(u.id)).map(publicUser);
	}

	/** Sessions are live unless revoked (named ones, via logout) or their user is unknown/disabled; keys unless revoked. */
	async liveCredentials(req) {
		calls.push(["liveCredentials", req]);
		const sessionIds = (req?.sessionIds ?? []).filter((sid) => {
			if (revokedSessions.has(sid)) return false;
			const t = parse(sid, "test-session-");
			return !!t && !!this.#find(t.id);
		});
		const keyIds = (req?.keyIds ?? []).filter((id) => {
			const k = keys.find((x) => x.id === id);
			// A key made by createApiKey, or the default test-key-<userId> (keyId = userId).
			return k ? !k.revokedAt && !!this.#find(k.userId) : !!this.#find(id);
		});
		return { sessionIds, keyIds };
	}

	#owner(actor) {
		const u = actor && this.#find(actor.userId);
		if (!u) return err(401, "unauthenticated");
		if (u.kind !== "owner") return err(403, "forbidden");
		return null;
	}

	async createUser(actor, req) {
		calls.push(["createUser", actor, { ...req, password: req?.password ? "***" : undefined }]);
		const denied = this.#owner(actor);
		if (denied) return denied;
		const username = String(req?.username ?? "").toLowerCase();
		if (!/^[a-z0-9][a-z0-9._-]{2,63}$/.test(username)) return err(400, "invalid_username");
		if (req.kind !== "member" && req.kind !== "agent") return err(400, "invalid_request");
		if (req.kind === "agent" && req.password) return err(400, "agents_have_no_password");
		if (users(this.env).some((u) => u.username === username)) return err(409, "username_taken");
		const password = req.kind === "member" ? (req.password ?? "generated-password-1") : undefined;
		const u = { id: nextUserId++, username, kind: req.kind, apps: req.apps ?? [], mfa: false, disabled: false, createdAt: Date.now(), password };
		created.push(u);
		return req.kind === "member" && !req.password ? { user: publicUser(u), password } : { user: publicUser(u) };
	}

	async updateUser(actor, id, patch) {
		calls.push(["updateUser", actor, id, { ...patch, password: patch?.password ? "***" : undefined }]);
		const denied = this.#owner(actor);
		if (denied) return denied;
		const u = users(this.env).find((x) => x.id === id);
		if (!u) return err(404, "not_found");
		if (u.kind === "owner" && (patch.disabled !== undefined || patch.apps !== undefined || patch.password !== undefined)) return err(400, "cannot_change_owner");
		if (u.kind === "agent" && patch.password !== undefined) return err(400, "agents_have_no_password");
		const next = { ...(patches.get(id) ?? {}) };
		if (patch.disabled !== undefined) next.disabled = !!patch.disabled;
		if (patch.apps !== undefined) next.apps = patch.apps;
		if (patch.password !== undefined) next.password = patch.password;
		patches.set(id, next);
		if (patch.disabled) for (const k of keys) if (k.userId === id && !k.revokedAt) k.revokedAt = Date.now();
		return { user: publicUser(users(this.env).find((x) => x.id === id)) };
	}

	async createApiKey(actor, req) {
		calls.push(["createApiKey", actor, req]);
		const userId = req.userId ?? actor?.userId;
		if (userId !== actor?.userId) {
			const denied = this.#owner(actor);
			if (denied) return denied;
		}
		const u = users(this.env).find((x) => x.id === userId);
		if (!u) return err(404, "not_found");
		if (u.disabled) return err(400, "invalid_request");
		const k = { id: nextKeyId++, userId, name: String(req.name ?? "API key"), createdAt: Date.now(), lastUsedAt: null, revokedAt: null };
		keys.push(k);
		return { id: k.id, userId, name: k.name, key: `test-key-${userId}.${k.id}` };
	}

	async revokeApiKey(actor, id) {
		calls.push(["revokeApiKey", actor, id]);
		const me = actor && this.#find(actor.userId);
		if (!me) return err(401, "unauthenticated");
		const k = keys.find((x) => x.id === id && !x.revokedAt);
		if (!k || (me.kind !== "owner" && k.userId !== me.id)) return err(404, "not_found");
		k.revokedAt = Date.now();
		return { ok: true };
	}

	async listApiKeys(actor, userId) {
		calls.push(["listApiKeys", actor, userId]);
		const me = actor && this.#find(actor.userId);
		if (!me) return err(401, "unauthenticated");
		if (userId !== undefined && userId !== me.id && me.kind !== "owner") return err(403, "forbidden");
		const forUser = userId ?? (me.kind === "owner" ? undefined : me.id);
		return { keys: keys.filter((k) => forUser === undefined || k.userId === forUser).map((k) => ({ ...k })) };
	}
}

export default { fetch: debugFetch };
