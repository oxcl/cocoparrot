// The contract between Coco Auth and the product workers. These types are the single source of truth: the auth
// worker implements them and products consume them. Keep in sync with docs/auth/API.md.
//
// Times are Unix epoch milliseconds. User ids are integers.

export type UserKind = "owner" | "member" | "agent";
export type ClientKind = "android" | "web" | "cli" | "agent";
export type MfaMethod = "totp" | "recovery";

/** Who is signing in or refreshing. `ip` feeds the sign-in throttling; pass the real client IP (CF-Connecting-IP). */
export interface ClientInfo {
	kind: ClientKind;
	name: string;
	ip?: string;
	userAgent?: string;
}

/** An authenticated caller, as returned by `authenticate`. */
export interface Identity {
	userId: number;
	username: string;
	kind: UserKind;
	/** Apps this user may use. The owner gets every app of the suite. */
	apps: string[];
	via: "session" | "key";
	sessionId?: string;
	keyId?: number;
	/** The session's client name, or the API key's name. */
	clientName: string;
	/** The app the session was opened for (sessions only). */
	app?: string;
}

export interface PublicUser {
	id: number;
	username: string;
	kind: UserKind;
	apps: string[];
	mfa: boolean;
	disabled: boolean;
	createdAt: number;
}

export interface SessionInfo {
	id: string;
	app: string;
	clientKind: ClientKind;
	clientName: string;
	createdAt: number;
	lastUsedAt: number;
}

export interface TokenPair {
	accessToken: string;
	refreshToken: string;
	tokenType: "Bearer";
	/** Seconds until the access token expires. */
	expiresIn: number;
}

export interface TokenResponse extends TokenPair {
	session: { id: string };
	user: PublicUser;
}

export interface MfaChallenge {
	mfaRequired: true;
	mfaToken: string;
	methods: MfaMethod[];
}

export type AuthErrorCode =
	| "invalid_request"
	| "invalid_credentials"
	| "app_not_allowed"
	| "rate_limited"
	| "invalid_code"
	| "mfa_expired"
	| "mfa_enrollment_required"
	| "invalid_grant"
	| "refresh_superseded"
	| "unauthenticated"
	| "session_required"
	| "forbidden"
	| "not_found"
	| "weak_password"
	| "wrong_password"
	| "username_taken"
	| "invalid_username"
	| "unknown_app"
	| "agents_have_no_password"
	| "cannot_change_owner"
	| "mfa_already_enabled"
	| "mfa_not_started"
	| "mfa_not_enabled"
	| "mfa_required_for_owner"
	| "already_set_up"
	| "invalid_setup_token"
	| "setup_disabled"
	| "internal_error";

/** A failed call. `status` is the HTTP status the public API would answer with. */
export interface AuthError {
	error: AuthErrorCode;
	message?: string;
	status: number;
	/** Seconds, with `rate_limited`. */
	retryAfter?: number;
}

export type LoginResult = TokenResponse | MfaChallenge | AuthError;

export interface LoginRequest {
	username: string;
	password: string;
	app: string;
	client: ClientInfo;
}

export interface CompleteMfaRequest {
	mfaToken: string;
	code: string;
	client: ClientInfo;
}

export interface CreateUserRequest {
	username: string;
	kind: "member" | "agent";
	/** Members only. Omitted: a random password is generated and returned once. */
	password?: string;
	apps: string[];
}

export interface CreateUserResult {
	user: PublicUser;
	/** The generated password (members created without one). Shown once. */
	password?: string;
}

export interface UpdateUserPatch {
	disabled?: boolean;
	password?: string;
	apps?: string[];
}

export interface ApiKeyInfo {
	id: number;
	userId: number;
	name: string;
	createdAt: number;
	lastUsedAt: number | null;
	revokedAt: number | null;
}

export interface CreateApiKeyRequest {
	name: string;
	/** Defaults to the actor. Another user's id needs the owner. */
	userId?: number;
}

export interface CreatedApiKey {
	id: number;
	userId: number;
	name: string;
	/** The `ck_…` key. Shown once, only its hash is stored. */
	key: string;
}

/** The methods of the `AuthService` entrypoint of the `coco-auth` worker (RPC over a service binding). */
export interface AuthServiceMethods {
	/** Access JWT or `ck_` key → the caller, or null when the token is invalid, expired, revoked or the user disabled. */
	authenticate(token: string): Promise<Identity | null>;
	login(req: LoginRequest): Promise<LoginResult>;
	completeMfa(req: CompleteMfaRequest): Promise<LoginResult>;
	refresh(refreshToken: string, client: ClientInfo): Promise<TokenPair | AuthError>;
	/** Revokes a session, given its id (from an Identity) or one of its refresh tokens. */
	logout(sessionIdOrRefreshToken: string): Promise<void>;
	/** Public profiles for display (unknown ids are left out). */
	getUsers(ids: number[]): Promise<PublicUser[]>;
	/**
	 * Which of these sessions / API keys can still authenticate right now (not revoked or expired, user enabled).
	 * Products call it before pushing message contents to a device, so a phone signed out or revoked elsewhere stops
	 * getting previews at once. At most 500 of each per call; unknown ids count as dead.
	 */
	liveCredentials(req: { sessionIds?: string[]; keyIds?: number[] }): Promise<{ sessionIds: string[]; keyIds: number[] }>;
	// Administration. The actor is re-checked inside Coco Auth (live session/key, enabled, owner where needed).
	createUser(actor: Identity, req: CreateUserRequest): Promise<CreateUserResult | AuthError>;
	updateUser(actor: Identity, id: number, patch: UpdateUserPatch): Promise<{ user: PublicUser } | AuthError>;
	createApiKey(actor: Identity, req: CreateApiKeyRequest): Promise<CreatedApiKey | AuthError>;
	revokeApiKey(actor: Identity, id: number): Promise<{ ok: true } | AuthError>;
	listApiKeys(actor: Identity, userId?: number): Promise<{ keys: ApiKeyInfo[] } | AuthError>;
}

/**
 * The RPC shape for Cloudflare's `Service<>` type. In a product:
 *   interface Env { AUTH: Service<AuthServiceRpc> }      // or: AUTH: AuthBinding
 */
export interface AuthServiceRpc extends AuthServiceMethods, Rpc.WorkerEntrypointBranded {}
export type AuthBinding = Service<AuthServiceRpc>;

export function isAuthError(x: unknown): x is AuthError {
	return !!x && typeof x === "object" && typeof (x as AuthError).error === "string";
}

export function isMfaChallenge(x: unknown): x is MfaChallenge {
	return !!x && typeof x === "object" && (x as MfaChallenge).mfaRequired === true;
}
