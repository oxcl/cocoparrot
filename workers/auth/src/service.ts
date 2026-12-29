// The Coco Auth service layer. HTTP routes (http.ts) and RPC (rpc.ts) are thin adapters over this class, so every
// rule lives here once. Methods throw AuthFailure for expected failures.
import type {
	ApiKeyInfo,
	ClientInfo,
	ClientKind,
	CompleteMfaRequest,
	CreateApiKeyRequest,
	CreatedApiKey,
	CreateUserRequest,
	CreateUserResult,
	Identity,
	LoginRequest,
	MfaChallenge,
	PublicUser,
	SessionInfo,
	TokenPair,
	TokenResponse,
	UpdateUserPatch,
	UserKind,
} from "@coco/auth-sdk";
import { AuthFailure, badRequest, forbidden, notFound } from "./errors";
import { randomToken, safeEqual, sha256Hex } from "./lib/encoding";
import { loadKeyRing, signJwt, verifyJwt, type KeyRing } from "./lib/jwt";
import {
	burnPasswordTime,
	checkPasswordPolicy,
	generatePassword,
	hashPassword,
	parsePepper,
	verifyPassword,
	type Pepper,
} from "./lib/password";
import { open, seal } from "./lib/secretbox";
import { base32Encode, matchTotp, newTotpSecret, otpauthUri, totpStep } from "./lib/totp";

export const ACCESS_TTL_SEC = 10 * 60;
export const REFRESH_IDLE_MS = 30 * 86_400_000;
export const REFRESH_ABSOLUTE_MS = 180 * 86_400_000;
export const REFRESH_GRACE_MS = 30_000;
export const MFA_CHALLENGE_TTL_MS = 5 * 60_000;
export const MFA_MAX_TRIES = 5;
export const THROTTLE_WINDOW_MS = 15 * 60_000;
export const THROTTLE_IP_LIMIT = 10;
export const THROTTLE_USER_LIMIT = 20;
/** How long a code that signs in another app on the same phone may take to get there. */
export const APP_CODE_TTL_MS = 60_000;
export const RECOVERY_CODE_COUNT = 10;
/** The owner console. Every user who can sign in may open it; it is not a product app. */
export const CONSOLE_APP = "console";

const USERNAME_RE = /^[a-z0-9][a-z0-9._-]{2,63}$/;
const APP_RE = /^[a-z][a-z0-9-]{1,31}$/;
const CLIENT_KINDS: ClientKind[] = ["android", "web", "cli", "agent"];
const MAX_PASSWORD_INPUT = 1024;

type Waiter = (p: Promise<unknown>) => void;

interface UserRow {
	id: number;
	username: string;
	kind: UserKind;
	pw_hash: string | null;
	created_at: number;
	disabled_at: number | null;
	apps: string; // JSON array (user_apps)
	mfa: number;
}

interface SessionRow {
	id: string;
	user_id: number;
	app: string;
	client_kind: ClientKind;
	client_name: string;
	refresh_hash: string;
	prev_refresh_hash: string | null;
	rotated_at: number | null;
	created_at: number;
	last_used_at: number;
	expires_at: number;
	revoked_at: number | null;
}

const USER_COLUMNS = `u.id, u.username, u.kind, u.pw_hash, u.created_at, u.disabled_at,
	(SELECT json_group_array(a.app) FROM auth_user_apps a WHERE a.user_id = u.id) AS apps,
	EXISTS (SELECT 1 FROM auth_mfa_totp m WHERE m.user_id = u.id AND m.confirmed_at IS NOT NULL) AS mfa`;

// Per-isolate caches of parsed secrets (re-parsed if the secret value changes).
let ringCache: { raw: string; ring: Promise<KeyRing> } | undefined;
let pepperCache: { raw: string; pepper: Pepper } | undefined;

export class AuthCore {
	constructor(
		private readonly env: Env,
		private readonly waitUntil: Waiter = () => {},
		/** Overridable clock (tests). */
		private readonly clock: () => number = () => Date.now(),
	) {}

	// ---------------------------------------------------------------- configuration

	keyRing(): Promise<KeyRing> {
		const raw = this.env.AUTH_SIGNING_KEYS;
		if (ringCache?.raw !== raw) ringCache = { raw, ring: loadKeyRing(raw) };
		return ringCache.ring;
	}

	private get pepper(): Pepper {
		const raw = this.env.PASSWORD_PEPPER;
		if (pepperCache?.raw !== raw) pepperCache = { raw, pepper: parsePepper(raw) };
		return pepperCache.pepper;
	}

	get apps(): string[] {
		return String(this.env.APPS ?? "")
			.split(",")
			.map((a) => a.trim())
			.filter(Boolean);
	}

	private get issuer() {
		return this.env.ISSUER;
	}

	private get ownerMfaRequired() {
		return String(this.env.REQUIRE_OWNER_MFA) === "true";
	}

	private now() {
		return this.clock();
	}

	// ---------------------------------------------------------------- users

	private toPublic(r: UserRow): PublicUser {
		return {
			id: r.id,
			username: r.username,
			kind: r.kind,
			apps: r.kind === "owner" ? this.apps : (JSON.parse(r.apps ?? "[]") as string[]).filter(Boolean).sort(),
			mfa: !!r.mfa,
			disabled: r.disabled_at !== null,
			createdAt: r.created_at,
		};
	}

	private userById(id: number) {
		return this.env.DB.prepare(`SELECT ${USER_COLUMNS} FROM auth_users u WHERE u.id = ?`).bind(id).first<UserRow>();
	}

	private userByName(username: string) {
		return this.env.DB.prepare(`SELECT ${USER_COLUMNS} FROM auth_users u WHERE u.username = ?`).bind(username).first<UserRow>();
	}

	private mayUseApp(user: PublicUser, app: string) {
		return app === CONSOLE_APP || user.apps.includes(app);
	}

	private validateApps(apps: unknown): string[] {
		if (!Array.isArray(apps)) throw badRequest("apps must be an array of app names.");
		const known = this.apps;
		const unique = [...new Set(apps)];
		for (const a of unique) {
			if (typeof a !== "string" || !known.includes(a)) throw new AuthFailure(400, "unknown_app", `Unknown app: ${String(a)}. Known apps: ${known.join(", ")}.`);
		}
		return unique as string[];
	}

	private validateUsername(raw: unknown): string {
		const username = typeof raw === "string" ? raw.trim().toLowerCase() : "";
		if (!USERNAME_RE.test(username)) {
			throw new AuthFailure(400, "invalid_username", "Usernames are 3–64 characters: a–z, 0–9, '.', '_' or '-', starting with a letter or digit.");
		}
		return username;
	}

	// ---------------------------------------------------------------- throttling

	/** Throws 429 when the IP or the username has too many recent failures. */
	private async checkThrottle(ip: string | undefined, username: string) {
		const since = this.now() - THROTTLE_WINDOW_MS;
		const checks: [scope: "ip" | "user", key: string, limit: number][] = [["user", username, THROTTLE_USER_LIMIT]];
		if (ip) checks.push(["ip", ip, THROTTLE_IP_LIMIT]);
		const rows = await this.env.DB.batch(
			checks.map(([scope, key, limit]) =>
				// The limit-th most recent failure: once it leaves the window the count drops below the limit.
				this.env.DB.prepare("SELECT ts FROM auth_attempts WHERE scope = ? AND key = ? AND ts > ? ORDER BY ts DESC LIMIT 1 OFFSET ?").bind(
					scope,
					key,
					since,
					limit - 1,
				),
			),
		);
		let retryAt = 0;
		for (const r of rows) {
			const ts = (r.results[0] as { ts: number } | undefined)?.ts;
			if (ts !== undefined) retryAt = Math.max(retryAt, ts + THROTTLE_WINDOW_MS);
		}
		if (retryAt) {
			const retryAfter = Math.max(1, Math.ceil((retryAt - this.now()) / 1000));
			throw new AuthFailure(429, "rate_limited", "Too many attempts. Try again later.", { retryAfter });
		}
	}

	private async recordFailure(ip: string | undefined, username: string) {
		const ts = this.now();
		const stmts = [this.env.DB.prepare("INSERT INTO auth_attempts (scope, key, ts) VALUES ('user', ?, ?)").bind(username, ts)];
		if (ip) stmts.push(this.env.DB.prepare("INSERT INTO auth_attempts (scope, key, ts) VALUES ('ip', ?, ?)").bind(ip, ts));
		await this.env.DB.batch(stmts);
	}

	private async clearUserFailures(username: string) {
		await this.env.DB.prepare("DELETE FROM auth_attempts WHERE scope = 'user' AND key = ?").bind(username).run();
	}

	// ---------------------------------------------------------------- passwords

	/** Verifies against the stored hash; re-hashes it when its argon2 parameters or pepper id are outdated. */
	private async checkUserPassword(user: UserRow, password: string): Promise<boolean> {
		if (!user.pw_hash) {
			await burnPasswordTime(this.pepper, password);
			return false;
		}
		const result = await verifyPassword(this.pepper, password, user.pw_hash);
		if (!result.ok) return false;
		if (result.needsRehash) {
			const fresh = await hashPassword(this.pepper, password);
			await this.env.DB.prepare("UPDATE auth_users SET pw_hash = ? WHERE id = ?").bind(fresh, user.id).run();
		}
		return true;
	}

	private async setPassword(userId: number, password: string) {
		const hash = await hashPassword(this.pepper, password);
		await this.env.DB.prepare("UPDATE auth_users SET pw_hash = ?, pw_changed_at = ? WHERE id = ?").bind(hash, this.now(), userId).run();
	}

	// ---------------------------------------------------------------- setup

	async setup(body: { setupToken?: unknown; username?: unknown; password?: unknown }, ip: string | undefined): Promise<PublicUser> {
		if (!this.env.SETUP_TOKEN) throw new AuthFailure(403, "setup_disabled", "SETUP_TOKEN is not configured.");
		await this.checkThrottle(ip, "#setup");
		if (typeof body.setupToken !== "string" || !(await safeEqual(body.setupToken, this.env.SETUP_TOKEN))) {
			await this.recordFailure(ip, "#setup");
			throw new AuthFailure(403, "invalid_setup_token", "Wrong setup token.");
		}
		const existing = await this.env.DB.prepare("SELECT id FROM auth_users WHERE kind = 'owner'").first();
		if (existing) throw new AuthFailure(409, "already_set_up", "The owner already exists.");
		const username = this.validateUsername(body.username);
		checkPasswordPolicy(body.password, username);
		const hash = await hashPassword(this.pepper, body.password);
		const now = this.now();
		try {
			const r = await this.env.DB.prepare("INSERT INTO auth_users (username, kind, pw_hash, pw_changed_at, created_at) VALUES (?, 'owner', ?, ?, ?)")
				.bind(username, hash, now, now)
				.run();
			return this.toPublic((await this.userById(Number(r.meta.last_row_id)))!);
		} catch {
			throw new AuthFailure(409, "already_set_up", "The owner already exists.");
		}
	}

	// ---------------------------------------------------------------- sign-in

	private validateClient(client: unknown): ClientInfo {
		const c = (client ?? {}) as Partial<ClientInfo>;
		if (!CLIENT_KINDS.includes(c.kind as ClientKind)) throw badRequest(`client.kind must be one of ${CLIENT_KINDS.join(", ")}.`);
		const name = typeof c.name === "string" ? c.name.trim().slice(0, 100) : "";
		if (!name) throw badRequest("client.name is required.");
		return {
			kind: c.kind as ClientKind,
			name,
			ip: typeof c.ip === "string" ? c.ip.slice(0, 64) : undefined,
			userAgent: typeof c.userAgent === "string" ? c.userAgent.slice(0, 300) : undefined,
		};
	}

	async login(req: Partial<LoginRequest>): Promise<TokenResponse | MfaChallenge> {
		if (typeof req.username !== "string" || typeof req.password !== "string") throw badRequest("username and password are required.");
		if (req.password.length > MAX_PASSWORD_INPUT || req.username.length > 256) throw badRequest("Input too long.");
		if (typeof req.app !== "string" || !APP_RE.test(req.app)) throw badRequest("app is required.");
		const client = this.validateClient(req.client);
		const username = req.username.trim().toLowerCase();
		const app = req.app;

		await this.checkThrottle(client.ip, username);
		const row = await this.userByName(username);
		const canSignIn = !!row && row.kind !== "agent" && row.disabled_at === null;
		const ok = canSignIn ? await this.checkUserPassword(row!, req.password) : (await burnPasswordTime(this.pepper, req.password), false);
		if (!ok) {
			await this.recordFailure(client.ip, username);
			throw new AuthFailure(401, "invalid_credentials", "Wrong username or password.");
		}
		await this.clearUserFailures(username);
		const user = this.toPublic(row!);
		this.checkMayOpen(user, app);
		if (user.mfa) return this.createChallenge(user, app, client);
		return this.createSession(user, app, client);
	}

	/** Throws unless [user] may open a session for [app]. */
	private checkMayOpen(user: PublicUser, app: string) {
		if (!this.mayUseApp(user, app)) throw new AuthFailure(403, "app_not_allowed", `This account may not use ${app}.`);
		if (user.kind === "owner" && this.ownerMfaRequired && !user.mfa && app !== CONSOLE_APP) {
			throw new AuthFailure(403, "mfa_enrollment_required", "Turn on two-step verification in the account console first.");
		}
	}

	private async createChallenge(user: PublicUser, app: string, client: ClientInfo): Promise<MfaChallenge> {
		const token = `mfa_${randomToken(32)}`;
		const now = this.now();
		await this.env.DB.prepare(
			`INSERT INTO auth_mfa_challenges (id, user_id, app, client_kind, client_name, ip, user_agent, created_at, expires_at)
			 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		)
			.bind(await sha256Hex(token), user.id, app, client.kind, client.name, client.ip ?? null, client.userAgent ?? null, now, now + MFA_CHALLENGE_TTL_MS)
			.run();
		return { mfaRequired: true, mfaToken: token, methods: ["totp", "recovery"] };
	}

	async completeMfa(req: Partial<CompleteMfaRequest>, ip: string | undefined): Promise<TokenResponse> {
		const expired = () => new AuthFailure(401, "mfa_expired", "The sign-in expired. Start again.");
		if (typeof req.mfaToken !== "string" || !req.mfaToken.startsWith("mfa_") || req.mfaToken.length > 200) throw expired();
		if (typeof req.code !== "string" || req.code.length > 64) throw badRequest("code is required.");
		const id = await sha256Hex(req.mfaToken);
		const ch = await this.env.DB.prepare("SELECT * FROM auth_mfa_challenges WHERE id = ?").bind(id).first<{
			id: string;
			user_id: number;
			app: string;
			client_kind: ClientKind;
			client_name: string;
			ip: string | null;
			user_agent: string | null;
			expires_at: number;
			attempts: number;
			used_at: number | null;
		}>();
		if (!ch || ch.used_at !== null || ch.expires_at <= this.now() || ch.attempts >= MFA_MAX_TRIES) throw expired();
		const row = await this.userById(ch.user_id);
		if (!row || row.disabled_at !== null) throw expired();
		const clientIp = ip ?? ch.ip ?? undefined;
		await this.checkThrottle(clientIp, row.username);
		if (!(await this.checkSecondFactor(row.id, req.code))) {
			await this.env.DB.batch([
				this.env.DB.prepare(
					`UPDATE auth_mfa_challenges SET attempts = attempts + 1,
					 used_at = CASE WHEN attempts + 1 >= ? THEN ? ELSE used_at END WHERE id = ?`,
				).bind(MFA_MAX_TRIES, this.now(), id),
			]);
			await this.recordFailure(clientIp, row.username);
			throw new AuthFailure(401, "invalid_code", "Wrong code.");
		}
		const claimed = await this.env.DB.prepare("UPDATE auth_mfa_challenges SET used_at = ? WHERE id = ? AND used_at IS NULL").bind(this.now(), id).run();
		if (!claimed.meta.changes) throw expired();
		await this.clearUserFailures(row.username);
		const client: ClientInfo = { kind: ch.client_kind, name: ch.client_name, ip: clientIp, userAgent: ch.user_agent ?? undefined };
		return this.createSession(this.toPublic(row), ch.app, client);
	}

	/** A 6-digit TOTP code (each time step works once) or an unused recovery code (works once). */
	private async checkSecondFactor(userId: number, rawCode: string, requireConfirmed = true): Promise<boolean> {
		const code = rawCode.replace(/[\s-]/g, "").toLowerCase();
		const totp = await this.env.DB.prepare("SELECT secret_sealed, confirmed_at FROM auth_mfa_totp WHERE user_id = ?")
			.bind(userId)
			.first<{ secret_sealed: string; confirmed_at: number | null }>();
		if (!totp || (requireConfirmed && totp.confirmed_at === null)) return false;
		if (/^\d{6}$/.test(code)) {
			const secret = await open(this.pepper, totp.secret_sealed, `totp:${userId}`);
			return this.useTotpCode(userId, secret, code);
		}
		if (!/^[a-z2-7]{16}$/.test(code) || totp.confirmed_at === null) return false;
		const r = await this.env.DB.prepare("UPDATE auth_recovery_codes SET used_at = ? WHERE user_id = ? AND code_hash = ? AND used_at IS NULL")
			.bind(this.now(), userId, await sha256Hex(code))
			.run();
		return r.meta.changes === 1;
	}

	private async useTotpCode(userId: number, secret: string, code: string): Promise<boolean> {
		const step = await matchTotp(secret, code, this.now());
		if (step === null) return false;
		const [, inserted] = await this.env.DB.batch([
			this.env.DB.prepare("DELETE FROM auth_totp_used_steps WHERE user_id = ? AND step < ?").bind(userId, totpStep(this.now()) - 10),
			this.env.DB.prepare("INSERT INTO auth_totp_used_steps (user_id, step, used_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING").bind(userId, step, this.now()),
		]);
		return inserted.meta.changes === 1;
	}

	// ---------------------------------------------------------------- sessions and tokens

	private async accessToken(user: { id: number; username: string; kind: UserKind }, sessionId: string, app: string) {
		const iat = Math.floor(this.now() / 1000);
		const ring = await this.keyRing();
		return signJwt(ring.active, {
			iss: this.issuer,
			sub: String(user.id),
			sid: sessionId,
			usr: user.username,
			knd: user.kind,
			app,
			iat,
			exp: iat + ACCESS_TTL_SEC,
			jti: randomToken(12),
		});
	}

	private async createSession(user: PublicUser, app: string, client: ClientInfo, expiresAt = this.now() + REFRESH_ABSOLUTE_MS): Promise<TokenResponse> {
		const id = randomToken(16);
		const secret = randomToken(32);
		const now = this.now();
		await this.env.DB.prepare(
			`INSERT INTO auth_sessions (id, user_id, app, client_kind, client_name, refresh_hash, created_at, last_used_at, expires_at, ip, user_agent)
			 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		)
			.bind(id, user.id, app, client.kind, client.name, await sha256Hex(secret), now, now, expiresAt, client.ip ?? null, client.userAgent ?? null)
			.run();
		return {
			accessToken: await this.accessToken(user, id, app),
			refreshToken: `crt_${id}.${secret}`,
			tokenType: "Bearer",
			expiresIn: ACCESS_TTL_SEC,
			session: { id },
			user,
		};
	}

	private parseRefreshToken(token: unknown): { sessionId: string; secret: string } | null {
		if (typeof token !== "string" || token.length > 200) return null;
		const m = token.match(/^crt_([A-Za-z0-9_-]{16,64})\.([A-Za-z0-9_-]{32,128})$/);
		return m ? { sessionId: m[1], secret: m[2] } : null;
	}

	/** The live session whose current refresh token this is. Recognises a racing duplicate and a copied token. */
	private async presentedSession(refreshToken: unknown) {
		const invalid = () => new AuthFailure(401, "invalid_grant", "The session has ended. Sign in again.");
		const parsed = this.parseRefreshToken(refreshToken);
		if (!parsed) throw invalid();
		const s = await this.env.DB.prepare(
			`SELECT s.*, u.username, u.kind, u.disabled_at FROM auth_sessions s JOIN auth_users u ON u.id = s.user_id WHERE s.id = ?`,
		)
			.bind(parsed.sessionId)
			.first<SessionRow & { username: string; kind: UserKind; disabled_at: number | null }>();
		const now = this.now();
		if (!s || s.revoked_at !== null || s.disabled_at !== null || s.expires_at <= now || s.last_used_at + REFRESH_IDLE_MS <= now) throw invalid();
		const hash = await sha256Hex(parsed.secret);
		if (await safeEqual(hash, s.refresh_hash)) return s;
		if (s.prev_refresh_hash && (await safeEqual(hash, s.prev_refresh_hash)) && s.rotated_at !== null && now - s.rotated_at <= REFRESH_GRACE_MS) {
			throw superseded();
		}
		// A secret this session already rotated away from: the token was copied. End the session for everyone holding it.
		// A secret that was never issued (a guess built from a known session id) is only rejected.
		const used = await this.env.DB.prepare("SELECT 1 FROM auth_used_refresh_hashes WHERE session_id = ? AND hash = ?").bind(s.id, hash).first();
		if (used) await this.revokeSessions("id = ?", [s.id], "refresh_reuse");
		throw invalid();
	}

	async refresh(refreshToken: unknown, client?: Partial<ClientInfo>): Promise<TokenPair> {
		const s = await this.presentedSession(refreshToken);
		const now = this.now();
		const secret = randomToken(32);
		const [r] = await this.env.DB.batch([
			this.env.DB.prepare(
				`UPDATE auth_sessions SET prev_refresh_hash = refresh_hash, refresh_hash = ?, rotated_at = ?, last_used_at = ?, ip = COALESCE(?, ip)
				 WHERE id = ? AND refresh_hash = ? AND revoked_at IS NULL`,
			).bind(await sha256Hex(secret), now, now, client?.ip ?? null, s.id, s.refresh_hash),
			// Remember the secret just used up, so presenting it again is recognised as reuse.
			this.env.DB.prepare("INSERT INTO auth_used_refresh_hashes (session_id, hash, used_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING").bind(
				s.id,
				s.refresh_hash,
				now,
			),
		]);
		// Another request rotated it between our read and write: that one wins.
		if (!r.meta.changes) throw superseded();
		return {
			accessToken: await this.accessToken({ id: s.user_id, username: s.username, kind: s.kind }, s.id, s.app),
			refreshToken: `crt_${s.id}.${secret}`,
			tokenType: "Bearer",
			expiresIn: ACCESS_TTL_SEC,
		};
	}

	// ---------------------------------------------------------------- signing in another app on the same phone

	/**
	 * A one-time code that signs the caller's user in to `app`. It takes the refresh token, which only Coco Auth ever
	 * sees: with an access token, any product server it is sent to could open sessions for the other products.
	 */
	async createAppCode(req: { refreshToken?: unknown; app?: unknown }): Promise<{ code: string; expiresIn: number }> {
		if (typeof req.app !== "string" || !APP_RE.test(req.app) || req.app === CONSOLE_APP) throw badRequest("app is required.");
		const s = await this.presentedSession(req.refreshToken);
		if (s.client_kind !== "android" || s.app === CONSOLE_APP) throw forbidden("Only the phone apps can sign in another app.");
		const row = await this.userById(s.user_id);
		this.checkMayOpen(this.toPublic(row!), req.app);
		const code = `hop_${randomToken(32)}`;
		await this.env.DB.prepare("INSERT INTO auth_app_codes (id, session_id, app, expires_at) VALUES (?, ?, ?, ?)")
			.bind(await sha256Hex(code), s.id, req.app, this.now() + APP_CODE_TTL_MS)
			.run();
		return { code, expiresIn: APP_CODE_TTL_MS / 1000 };
	}

	/** Opens a session with a code from [createAppCode]. It ends when the first one would have: codes don't stretch a sign-in. */
	async loginWithAppCode(req: { code?: unknown; app?: unknown; client?: ClientInfo }): Promise<TokenResponse> {
		const expired = () => new AuthFailure(401, "code_expired", "That took too long. Try again.");
		if (typeof req.code !== "string" || !req.code.startsWith("hop_") || req.code.length > 200) throw expired();
		const client = this.validateClient(req.client);
		const c = await this.env.DB.prepare("DELETE FROM auth_app_codes WHERE id = ? RETURNING session_id, app, expires_at")
			.bind(await sha256Hex(req.code))
			.first<{ session_id: string; app: string; expires_at: number }>();
		if (!c || c.expires_at <= this.now() || c.app !== req.app) throw expired();
		const s = await this.env.DB.prepare("SELECT user_id, expires_at FROM auth_sessions WHERE id = ? AND revoked_at IS NULL AND expires_at > ?")
			.bind(c.session_id, this.now())
			.first<{ user_id: number; expires_at: number }>();
		const row = s && (await this.userById(s.user_id));
		if (!row || row.disabled_at !== null) throw expired();
		const user = this.toPublic(row);
		this.checkMayOpen(user, c.app);
		return this.createSession(user, c.app, client, s.expires_at);
	}

	/** Trusted callers only (RPC from our own workers, or after authenticating the session): a session id or a refresh token. */
	async logout(sessionIdOrRefreshToken: unknown): Promise<void> {
		if (typeof sessionIdOrRefreshToken !== "string") return;
		if (this.parseRefreshToken(sessionIdOrRefreshToken)) return this.logoutRefreshToken(sessionIdOrRefreshToken);
		if (/^[A-Za-z0-9_-]{16,64}$/.test(sessionIdOrRefreshToken)) await this.revokeSessions("id = ?", [sessionIdOrRefreshToken], "logout");
	}

	/** Public: ends a session only when given its current (or just-rotated) refresh token. */
	async logoutRefreshToken(refreshToken: unknown): Promise<void> {
		const parsed = this.parseRefreshToken(refreshToken);
		if (!parsed) return;
		const s = await this.env.DB.prepare("SELECT refresh_hash, prev_refresh_hash FROM auth_sessions WHERE id = ? AND revoked_at IS NULL")
			.bind(parsed.sessionId)
			.first<{ refresh_hash: string; prev_refresh_hash: string | null }>();
		if (!s) return;
		const hash = await sha256Hex(parsed.secret);
		const matches = (await safeEqual(hash, s.refresh_hash)) || (s.prev_refresh_hash !== null && (await safeEqual(hash, s.prev_refresh_hash)));
		if (matches) await this.revokeSessions("id = ?", [parsed.sessionId], "logout");
	}

	private async revokeSessions(where: string, params: unknown[], reason: string) {
		await this.env.DB.prepare(`UPDATE auth_sessions SET revoked_at = ?, revoke_reason = ? WHERE revoked_at IS NULL AND ${where}`)
			.bind(this.now(), reason, ...params)
			.run();
	}

	// ---------------------------------------------------------------- authentication

	/** Access JWT or ck_ key → Identity; null when not valid right now. */
	async authenticate(token: unknown): Promise<Identity | null> {
		if (typeof token !== "string" || !token || token.length > 4096) return null;
		const now = this.now();
		if (token.startsWith("ck_")) {
			const k = await this.env.DB.prepare(
				`SELECT k.id AS key_id, k.name AS key_name, k.last_used_at AS key_last_used, ${USER_COLUMNS}
				 FROM auth_api_keys k JOIN auth_users u ON u.id = k.user_id WHERE k.key_hash = ? AND k.revoked_at IS NULL AND u.disabled_at IS NULL`,
			)
				.bind(await sha256Hex(token))
				.first<UserRow & { key_id: number; key_name: string; key_last_used: number | null }>();
			if (!k) return null;
			if (!k.key_last_used || k.key_last_used < now - 60_000) {
				this.waitUntil(this.env.DB.prepare("UPDATE auth_api_keys SET last_used_at = ? WHERE id = ?").bind(now, k.key_id).run());
			}
			const user = this.toPublic(k);
			return { userId: user.id, username: user.username, kind: user.kind, apps: user.apps, via: "key", keyId: k.key_id, clientName: k.key_name };
		}
		const claims = await verifyJwt(await this.keyRing(), token, this.issuer, Math.floor(now / 1000));
		if (!claims) return null;
		const s = await this.env.DB.prepare(
			`SELECT s.id AS session_id, s.app AS session_app, s.client_name, s.last_used_at, ${USER_COLUMNS}
			 FROM auth_sessions s JOIN auth_users u ON u.id = s.user_id
			 WHERE s.id = ? AND s.user_id = ? AND s.revoked_at IS NULL AND s.expires_at > ? AND u.disabled_at IS NULL`,
		)
			.bind(claims.sid, Number(claims.sub), now)
			.first<UserRow & { session_id: string; session_app: string; client_name: string; last_used_at: number }>();
		if (!s) return null;
		if (s.last_used_at < now - 5 * 60_000) {
			this.waitUntil(this.env.DB.prepare("UPDATE auth_sessions SET last_used_at = MAX(last_used_at, ?) WHERE id = ?").bind(now, s.session_id).run());
		}
		const user = this.toPublic(s);
		return {
			userId: user.id,
			username: user.username,
			kind: user.kind,
			apps: user.apps,
			via: "session",
			sessionId: s.session_id,
			clientName: s.client_name,
			app: s.session_app,
		};
	}

	/**
	 * Re-checks an Identity handed in by a caller (RPC actors): its session or key must still be live and the user
	 * enabled. Returns the fresh Identity.
	 */
	async recheck(actor: Partial<Identity> | null | undefined): Promise<Identity> {
		const fail = () => new AuthFailure(401, "unauthenticated", "The acting identity is no longer valid.");
		if (!actor || typeof actor.userId !== "number") throw fail();
		let ok: unknown = null;
		if (actor.via === "session" && typeof actor.sessionId === "string") {
			ok = await this.env.DB.prepare(
				"SELECT 1 FROM auth_sessions s JOIN auth_users u ON u.id = s.user_id WHERE s.id = ? AND s.user_id = ? AND s.revoked_at IS NULL AND s.expires_at > ? AND u.disabled_at IS NULL",
			)
				.bind(actor.sessionId, actor.userId, this.now())
				.first();
		} else if (actor.via === "key" && typeof actor.keyId === "number") {
			ok = await this.env.DB.prepare(
				"SELECT 1 FROM auth_api_keys k JOIN auth_users u ON u.id = k.user_id WHERE k.id = ? AND k.user_id = ? AND k.revoked_at IS NULL AND u.disabled_at IS NULL",
			)
				.bind(actor.keyId, actor.userId)
				.first();
		}
		const row = ok ? await this.userById(actor.userId) : null;
		if (!row) throw fail();
		const user = this.toPublic(row);
		return {
			userId: user.id,
			username: user.username,
			kind: user.kind,
			apps: user.apps,
			via: actor.via!,
			sessionId: actor.via === "session" ? actor.sessionId : undefined,
			keyId: actor.via === "key" ? actor.keyId : undefined,
			clientName: String(actor.clientName ?? ""),
			app: actor.via === "session" ? actor.app : undefined,
		};
	}

	private requireOwner(actor: Identity) {
		if (actor.kind !== "owner") throw forbidden("Only the owner can do this.");
	}

	private requireSession(actor: Identity) {
		if (actor.via !== "session" || !actor.sessionId) throw new AuthFailure(403, "session_required", "Sign in with a password session for this (API keys can't).");
	}

	// ---------------------------------------------------------------- self-service

	async me(actor: Identity): Promise<{ user: PublicUser; session: SessionInfo | null }> {
		const row = await this.userById(actor.userId);
		if (!row) throw notFound();
		let session: SessionInfo | null = null;
		if (actor.via === "session" && actor.sessionId) {
			const s = await this.env.DB.prepare("SELECT * FROM auth_sessions WHERE id = ?").bind(actor.sessionId).first<SessionRow>();
			if (s) session = toSessionInfo(s);
		}
		return { user: this.toPublic(row), session };
	}

	async listSessions(actor: Identity): Promise<(SessionInfo & { current: boolean })[]> {
		this.requireSession(actor);
		const now = this.now();
		const { results } = await this.env.DB.prepare(
			"SELECT * FROM auth_sessions WHERE user_id = ? AND revoked_at IS NULL AND expires_at > ? AND last_used_at > ? ORDER BY last_used_at DESC",
		)
			.bind(actor.userId, now, now - REFRESH_IDLE_MS)
			.all<SessionRow>();
		return results.map((s) => ({ ...toSessionInfo(s), current: s.id === actor.sessionId }));
	}

	async revokeSession(actor: Identity, sessionId: string): Promise<void> {
		this.requireSession(actor);
		const s = await this.env.DB.prepare("SELECT user_id FROM auth_sessions WHERE id = ? AND revoked_at IS NULL").bind(sessionId).first<{ user_id: number }>();
		if (!s || (s.user_id !== actor.userId && actor.kind !== "owner")) throw notFound("No such session.");
		await this.revokeSessions("id = ?", [sessionId], "revoked");
	}

	async changePassword(actor: Identity, body: { currentPassword?: unknown; newPassword?: unknown }): Promise<void> {
		this.requireSession(actor);
		const row = await this.userById(actor.userId);
		if (!row) throw notFound();
		if (row.kind === "agent") throw new AuthFailure(400, "agents_have_no_password", "Agents sign in with API keys only.");
		if (typeof body.currentPassword !== "string" || body.currentPassword.length > MAX_PASSWORD_INPUT) throw badRequest("currentPassword is required.");
		await this.checkThrottle(undefined, row.username);
		if (!(await this.checkUserPassword(row, body.currentPassword))) {
			await this.recordFailure(undefined, row.username);
			throw new AuthFailure(403, "wrong_password", "The current password is wrong.");
		}
		checkPasswordPolicy(body.newPassword, row.username);
		await this.setPassword(row.id, body.newPassword);
		await this.revokeSessions("user_id = ? AND id <> ?", [row.id, actor.sessionId!], "password_changed");
	}

	async totpSetup(actor: Identity): Promise<{ secret: string; otpauthUri: string }> {
		this.requireSession(actor);
		const existing = await this.env.DB.prepare("SELECT confirmed_at FROM auth_mfa_totp WHERE user_id = ?").bind(actor.userId).first<{ confirmed_at: number | null }>();
		if (existing?.confirmed_at) throw new AuthFailure(409, "mfa_already_enabled", "Two-step verification is already on.");
		const secret = newTotpSecret();
		const sealed = await seal(this.pepper, secret, `totp:${actor.userId}`);
		await this.env.DB.prepare(
			`INSERT INTO auth_mfa_totp (user_id, secret_sealed, created_at, confirmed_at) VALUES (?, ?, ?, NULL)
			 ON CONFLICT (user_id) DO UPDATE SET secret_sealed = excluded.secret_sealed, created_at = excluded.created_at, confirmed_at = NULL`,
		)
			.bind(actor.userId, sealed, this.now())
			.run();
		return { secret, otpauthUri: otpauthUri(secret, actor.username) };
	}

	async totpConfirm(actor: Identity, body: { code?: unknown }): Promise<{ recoveryCodes: string[] }> {
		this.requireSession(actor);
		const row = await this.env.DB.prepare("SELECT secret_sealed, confirmed_at FROM auth_mfa_totp WHERE user_id = ?")
			.bind(actor.userId)
			.first<{ secret_sealed: string; confirmed_at: number | null }>();
		if (!row) throw new AuthFailure(400, "mfa_not_started", "Start with /v1/mfa/totp/setup.");
		if (row.confirmed_at) throw new AuthFailure(409, "mfa_already_enabled", "Two-step verification is already on.");
		const code = typeof body.code === "string" ? body.code.replace(/\s/g, "") : "";
		const secret = await open(this.pepper, row.secret_sealed, `totp:${actor.userId}`);
		if (!(await this.useTotpCode(actor.userId, secret, code))) throw new AuthFailure(400, "invalid_code", "Wrong code. Check the time on your phone.");
		const codes = Array.from({ length: RECOVERY_CODE_COUNT }, newRecoveryCode);
		const now = this.now();
		await this.env.DB.batch([
			this.env.DB.prepare("UPDATE auth_mfa_totp SET confirmed_at = ? WHERE user_id = ?").bind(now, actor.userId),
			this.env.DB.prepare("DELETE FROM auth_recovery_codes WHERE user_id = ?").bind(actor.userId),
			...(await Promise.all(
				codes.map(async (c) =>
					this.env.DB.prepare("INSERT INTO auth_recovery_codes (user_id, code_hash, created_at) VALUES (?, ?, ?)").bind(
						actor.userId,
						await sha256Hex(c.replace(/-/g, "")),
						now,
					),
				),
			)),
		]);
		return { recoveryCodes: codes };
	}

	async totpDisable(actor: Identity, body: { password?: unknown; code?: unknown }): Promise<void> {
		this.requireSession(actor);
		const row = await this.userById(actor.userId);
		if (!row) throw notFound();
		if (!row.mfa) throw new AuthFailure(400, "mfa_not_enabled", "Two-step verification is off.");
		if (row.kind === "owner" && this.ownerMfaRequired) throw new AuthFailure(403, "mfa_required_for_owner", "The owner must keep two-step verification on.");
		if (typeof body.password !== "string" || typeof body.code !== "string" || body.password.length > MAX_PASSWORD_INPUT) {
			throw badRequest("password and code are required.");
		}
		await this.checkThrottle(undefined, row.username);
		if (!(await this.checkUserPassword(row, body.password))) {
			await this.recordFailure(undefined, row.username);
			throw new AuthFailure(403, "wrong_password", "The password is wrong.");
		}
		if (!(await this.checkSecondFactor(row.id, body.code))) {
			await this.recordFailure(undefined, row.username);
			throw new AuthFailure(400, "invalid_code", "Wrong code.");
		}
		await this.env.DB.batch([
			this.env.DB.prepare("DELETE FROM auth_mfa_totp WHERE user_id = ?").bind(row.id),
			this.env.DB.prepare("DELETE FROM auth_recovery_codes WHERE user_id = ?").bind(row.id),
			this.env.DB.prepare("DELETE FROM auth_totp_used_steps WHERE user_id = ?").bind(row.id),
		]);
	}

	// ---------------------------------------------------------------- administration (owner)

	async listUsers(actor: Identity): Promise<PublicUser[]> {
		this.requireOwner(actor);
		const { results } = await this.env.DB.prepare(`SELECT ${USER_COLUMNS} FROM auth_users u ORDER BY u.id`).all<UserRow>();
		return results.map((r) => this.toPublic(r));
	}

	async getUsers(ids: unknown): Promise<PublicUser[]> {
		if (!Array.isArray(ids)) return [];
		const clean = [...new Set(ids.filter((i): i is number => Number.isInteger(i)))].slice(0, 500);
		if (!clean.length) return [];
		const { results } = await this.env.DB.prepare(`SELECT ${USER_COLUMNS} FROM auth_users u WHERE u.id IN (SELECT value FROM json_each(?))`)
			.bind(JSON.stringify(clean))
			.all<UserRow>();
		return results.map((r) => this.toPublic(r));
	}

	async liveCredentials(req: { sessionIds?: unknown; keyIds?: unknown } | null | undefined): Promise<{ sessionIds: string[]; keyIds: number[] }> {
		const sids = Array.isArray(req?.sessionIds)
			? [...new Set(req.sessionIds.filter((i): i is string => typeof i === "string" && /^[A-Za-z0-9_-]{16,64}$/.test(i)))].slice(0, 500)
			: [];
		const kids = Array.isArray(req?.keyIds) ? [...new Set(req.keyIds.filter((i): i is number => Number.isInteger(i)))].slice(0, 500) : [];
		const now = this.now();
		const [sessions, keys] = await Promise.all([
			sids.length
				? this.env.DB.prepare(
						`SELECT s.id FROM auth_sessions s JOIN auth_users u ON u.id = s.user_id
						 WHERE s.id IN (SELECT value FROM json_each(?)) AND s.revoked_at IS NULL AND s.expires_at > ?
						   AND s.last_used_at + ? > ? AND u.disabled_at IS NULL`,
					)
						.bind(JSON.stringify(sids), now, REFRESH_IDLE_MS, now)
						.all<{ id: string }>()
				: { results: [] as { id: string }[] },
			kids.length
				? this.env.DB.prepare(
						`SELECT k.id FROM auth_api_keys k JOIN auth_users u ON u.id = k.user_id
						 WHERE k.id IN (SELECT value FROM json_each(?)) AND k.revoked_at IS NULL AND u.disabled_at IS NULL`,
					)
						.bind(JSON.stringify(kids))
						.all<{ id: number }>()
				: { results: [] as { id: number }[] },
		]);
		const liveS = new Set(sessions.results.map((r) => r.id)), liveK = new Set(keys.results.map((r) => r.id));
		return { sessionIds: sids.filter((i) => liveS.has(i)), keyIds: kids.filter((i) => liveK.has(i)) }; // in the order asked
	}

	async createUser(actor: Identity, req: Partial<CreateUserRequest>): Promise<CreateUserResult> {
		this.requireOwner(actor);
		const username = this.validateUsername(req.username);
		if (req.kind !== "member" && req.kind !== "agent") throw badRequest('kind must be "member" or "agent".');
		const apps = this.validateApps(req.apps ?? []);
		let password: string | undefined;
		let generated: string | undefined;
		if (req.kind === "agent") {
			if (req.password !== undefined && req.password !== null && req.password !== "") {
				throw new AuthFailure(400, "agents_have_no_password", "Agents sign in with API keys only.");
			}
		} else if (req.password === undefined || req.password === null || req.password === "") {
			password = generated = generatePassword();
		} else {
			checkPasswordPolicy(req.password, username);
			password = req.password;
		}
		const now = this.now();
		const hash = password ? await hashPassword(this.pepper, password) : null;
		let id: number;
		try {
			const r = await this.env.DB.prepare("INSERT INTO auth_users (username, kind, pw_hash, pw_changed_at, created_at) VALUES (?, ?, ?, ?, ?)")
				.bind(username, req.kind, hash, hash ? now : null, now)
				.run();
			id = Number(r.meta.last_row_id);
		} catch {
			throw new AuthFailure(409, "username_taken", "That username is taken.");
		}
		if (apps.length) await this.env.DB.batch(apps.map((a) => this.env.DB.prepare("INSERT INTO auth_user_apps (user_id, app) VALUES (?, ?)").bind(id, a)));
		const user = this.toPublic((await this.userById(id))!);
		return generated ? { user, password: generated } : { user };
	}

	async updateUser(actor: Identity, id: number, patch: Partial<UpdateUserPatch>): Promise<PublicUser> {
		this.requireOwner(actor);
		if (!Number.isInteger(id)) throw notFound("No such user.");
		const row = await this.userById(id);
		if (!row) throw notFound("No such user.");
		patch ??= {};
		if (row.kind === "owner" && (patch.disabled !== undefined || patch.apps !== undefined || patch.password !== undefined)) {
			throw new AuthFailure(400, "cannot_change_owner", "The owner can't be disabled, always has every app, and changes their password with /v1/password.");
		}
		const stmts: D1PreparedStatement[] = [];
		const now = this.now();
		if (patch.password !== undefined) {
			if (row.kind === "agent") throw new AuthFailure(400, "agents_have_no_password", "Agents sign in with API keys only.");
			checkPasswordPolicy(patch.password, row.username);
		}
		if (patch.apps !== undefined) {
			const apps = this.validateApps(patch.apps);
			stmts.push(this.env.DB.prepare("DELETE FROM auth_user_apps WHERE user_id = ?").bind(id));
			for (const a of apps) stmts.push(this.env.DB.prepare("INSERT INTO auth_user_apps (user_id, app) VALUES (?, ?)").bind(id, a));
		}
		if (patch.disabled === true) {
			stmts.push(
				this.env.DB.prepare("UPDATE auth_users SET disabled_at = COALESCE(disabled_at, ?) WHERE id = ?").bind(now, id),
				this.env.DB.prepare("UPDATE auth_sessions SET revoked_at = ?, revoke_reason = 'user_disabled' WHERE user_id = ? AND revoked_at IS NULL").bind(now, id),
				this.env.DB.prepare("UPDATE auth_api_keys SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL").bind(now, id),
			);
		} else if (patch.disabled === false) {
			stmts.push(this.env.DB.prepare("UPDATE auth_users SET disabled_at = NULL WHERE id = ?").bind(id));
		} else if (patch.disabled !== undefined) {
			throw badRequest("disabled must be true or false.");
		}
		if (stmts.length) await this.env.DB.batch(stmts);
		if (typeof patch.password === "string") {
			await this.setPassword(id, patch.password);
			await this.revokeSessions("user_id = ?", [id], "password_reset");
		}
		return this.toPublic((await this.userById(id))!);
	}

	// ---------------------------------------------------------------- API keys

	async listKeys(actor: Identity, userId?: number): Promise<ApiKeyInfo[]> {
		if (userId !== undefined && userId !== actor.userId) this.requireOwner(actor);
		const target = userId ?? (actor.kind === "owner" ? undefined : actor.userId);
		const stmt =
			target === undefined
				? this.env.DB.prepare("SELECT * FROM auth_api_keys ORDER BY revoked_at IS NOT NULL, id DESC")
				: this.env.DB.prepare("SELECT * FROM auth_api_keys WHERE user_id = ? ORDER BY revoked_at IS NOT NULL, id DESC").bind(target);
		const { results } = await stmt.all<{ id: number; user_id: number; name: string; created_at: number; last_used_at: number | null; revoked_at: number | null }>();
		return results.map((k) => ({ id: k.id, userId: k.user_id, name: k.name, createdAt: k.created_at, lastUsedAt: k.last_used_at, revokedAt: k.revoked_at }));
	}

	async createKey(actor: Identity, req: Partial<CreateApiKeyRequest>): Promise<CreatedApiKey> {
		const name = typeof req.name === "string" ? req.name.trim().slice(0, 60) : "";
		if (!name) throw badRequest("name is required.");
		const userId = req.userId ?? actor.userId;
		if (!Number.isInteger(userId)) throw badRequest("userId must be an integer.");
		if (userId !== actor.userId) this.requireOwner(actor);
		const target = await this.userById(userId);
		if (!target) throw notFound("No such user.");
		if (target.disabled_at !== null) throw badRequest("That user is disabled.");
		const key = `ck_${randomToken(32)}`;
		const r = await this.env.DB.prepare("INSERT INTO auth_api_keys (user_id, name, key_hash, created_at) VALUES (?, ?, ?, ?)")
			.bind(userId, name, await sha256Hex(key), this.now())
			.run();
		return { id: Number(r.meta.last_row_id), userId, name, key };
	}

	async revokeKey(actor: Identity, id: number): Promise<void> {
		const k = Number.isInteger(id) ? await this.env.DB.prepare("SELECT user_id FROM auth_api_keys WHERE id = ?").bind(id).first<{ user_id: number }>() : null;
		if (!k || (k.user_id !== actor.userId && actor.kind !== "owner")) throw notFound("No such key.");
		await this.env.DB.prepare("UPDATE auth_api_keys SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(this.now(), id).run();
	}

	// ---------------------------------------------------------------- maintenance

	async cleanup(): Promise<void> {
		const now = this.now();
		await this.env.DB.batch([
			this.env.DB.prepare("DELETE FROM auth_attempts WHERE ts < ?").bind(now - 86_400_000),
			this.env.DB.prepare("DELETE FROM auth_mfa_challenges WHERE expires_at < ?").bind(now - 86_400_000),
			this.env.DB.prepare("DELETE FROM auth_app_codes WHERE expires_at < ?").bind(now),
			this.env.DB.prepare("DELETE FROM auth_totp_used_steps WHERE used_at < ?").bind(now - 86_400_000),
			this.env.DB.prepare("DELETE FROM auth_sessions WHERE (revoked_at IS NOT NULL AND revoked_at < ?) OR expires_at < ? OR last_used_at < ?").bind(
				now - 90 * 86_400_000,
				now - 90 * 86_400_000,
				now - REFRESH_IDLE_MS - 90 * 86_400_000,
			),
			this.env.DB.prepare("DELETE FROM auth_used_refresh_hashes WHERE session_id NOT IN (SELECT id FROM auth_sessions)"),
		]);
	}
}

const superseded = () => new AuthFailure(409, "refresh_superseded", "This refresh token was just used by another request; use the newer token.");

function toSessionInfo(s: SessionRow): SessionInfo {
	return { id: s.id, app: s.app, clientKind: s.client_kind, clientName: s.client_name, createdAt: s.created_at, lastUsedAt: s.last_used_at };
}

/** 80 random bits as 16 base32 characters, shown as xxxx-xxxx-xxxx-xxxx. */
function newRecoveryCode(): string {
	const raw = base32Encode(crypto.getRandomValues(new Uint8Array(10))).toLowerCase();
	return raw.match(/.{4}/g)!.join("-");
}
