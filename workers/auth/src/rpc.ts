// RPC entrypoint for product workers (service binding with entrypoint "AuthService"). Not reachable over HTTP.
// Every method is a thin adapter over AuthCore; expected failures come back as AuthError values, not exceptions.
import { WorkerEntrypoint } from "cloudflare:workers";
import type {
	ApiKeyInfo,
	AuthError,
	AuthServiceMethods,
	ClientInfo,
	CompleteMfaRequest,
	CreateApiKeyRequest,
	CreatedApiKey,
	CreateUserRequest,
	CreateUserResult,
	Identity,
	LoginRequest,
	LoginResult,
	PublicUser,
	TokenPair,
	UpdateUserPatch,
} from "@coco/auth-sdk";
import { AuthFailure } from "./errors";
import { AuthCore } from "./service";

export function toAuthError(e: unknown): AuthError {
	if (e instanceof AuthFailure) {
		const out: AuthError = { error: e.code as AuthError["error"], status: e.status };
		if (e.hasMessage) out.message = e.message;
		if (typeof e.extra.retryAfter === "number") out.retryAfter = e.extra.retryAfter;
		return out;
	}
	throw e;
}

async function attempt<T>(fn: () => Promise<T>): Promise<T | AuthError> {
	try {
		return await fn();
	} catch (e) {
		return toAuthError(e);
	}
}

export class AuthService extends WorkerEntrypoint<Env> implements AuthServiceMethods {
	private get core() {
		return new AuthCore(this.env, (p) => this.ctx.waitUntil(p));
	}

	authenticate(token: string): Promise<Identity | null> {
		return this.core.authenticate(token);
	}

	login(req: LoginRequest): Promise<LoginResult> {
		return attempt(() => this.core.login(req ?? {}));
	}

	completeMfa(req: CompleteMfaRequest): Promise<LoginResult> {
		return attempt(() => this.core.completeMfa(req ?? {}, req?.client?.ip));
	}

	refresh(refreshToken: string, client: ClientInfo): Promise<TokenPair | AuthError> {
		return attempt(() => this.core.refresh(refreshToken, client));
	}

	async logout(sessionIdOrRefreshToken: string): Promise<void> {
		await this.core.logout(sessionIdOrRefreshToken);
	}

	getUsers(ids: number[]): Promise<PublicUser[]> {
		return this.core.getUsers(ids);
	}

	liveCredentials(req: { sessionIds?: string[]; keyIds?: number[] }): Promise<{ sessionIds: string[]; keyIds: number[] }> {
		return this.core.liveCredentials(req);
	}

	createUser(actor: Identity, req: CreateUserRequest): Promise<CreateUserResult | AuthError> {
		return attempt(async () => this.core.createUser(await this.core.recheck(actor), req ?? {}));
	}

	updateUser(actor: Identity, id: number, patch: UpdateUserPatch): Promise<{ user: PublicUser } | AuthError> {
		return attempt(async () => ({ user: await this.core.updateUser(await this.core.recheck(actor), id, patch ?? {}) }));
	}

	createApiKey(actor: Identity, req: CreateApiKeyRequest): Promise<CreatedApiKey | AuthError> {
		return attempt(async () => this.core.createKey(await this.core.recheck(actor), req ?? {}));
	}

	revokeApiKey(actor: Identity, id: number): Promise<{ ok: true } | AuthError> {
		return attempt(async () => {
			await this.core.revokeKey(await this.core.recheck(actor), id);
			return { ok: true as const };
		});
	}

	listApiKeys(actor: Identity, userId?: number): Promise<{ keys: ApiKeyInfo[] } | AuthError> {
		return attempt(async () => ({ keys: await this.core.listKeys(await this.core.recheck(actor), userId) }));
	}
}
