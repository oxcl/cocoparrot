// Helpers for product tests that run against the fake AuthService (see fake-auth-service.js and ./vitest.ts).
import type { Identity, UserKind } from "../types";

export interface FakeUser {
	id: number;
	username: string;
	kind: UserKind;
	apps?: string[];
	/** Default "password". */
	password?: string;
	mfa?: boolean;
	disabled?: boolean;
	createdAt?: number;
}

/** The fake's default users (same as DEFAULT_USERS in fake-auth-service.js). */
export const FAKE_USERS = {
	owner: 1,
	alice: 2, // member: mail + messenger
	bob: 3, // member: messenger
	robot: 4, // agent: mail + messenger (API key only)
	mallory: 5, // member: no apps
	dora: 6, // disabled member
	tina: 7, // member with two-step verification (code 123456)
} as const;

export const FAKE_MFA_CODE = "123456";
export const fakeAccessToken = (userId: number) => `test-token-${userId}`;
/**
 * An access token of a separate, named session of the user (several phones of one user), optionally opened for another
 * app than the fake's default session app. Named sessions can be revoked with logout(sessionId or refresh token).
 */
export const fakeSessionToken = (userId: number, name?: string, app?: string) => `test-token-${userId}${name ? `.${name}` : ""}${app ? `@${app}` : ""}`;
/** The session id the fake reports for fakeSessionToken(userId, name, app). */
export const fakeSessionId = (userId: number, name?: string, app?: string) => `test-session-${userId}${name ? `.${name}` : ""}${app ? `@${app}` : ""}`;
/** The refresh token of that session. */
export const fakeSessionRefreshToken = (userId: number, name?: string, app?: string) => `test-refresh-${userId}${name ? `.${name}` : ""}${app ? `@${app}` : ""}`;
export const fakeExpiredToken = (userId: number) => `test-expired-${userId}`;
export const fakeApiKey = (userId: number) => `test-key-${userId}`;
export const fakeRefreshToken = (userId: number) => `test-refresh-${userId}`;
export const fakeSupersededRefreshToken = (userId: number) => `test-refresh-superseded-${userId}`;

/** Authorization header for a fake user's access token. */
export const fakeBearer = (userId: number) => ({ Authorization: `Bearer ${fakeAccessToken(userId)}` });

/** An Identity shaped like the fake's authenticate() result for a session (handy for RPC admin calls in tests). */
export function fakeSessionIdentity(user: { id: number; username: string; kind: UserKind; apps: string[] }, app = user.apps[0] ?? "test"): Identity {
	return { userId: user.id, username: user.username, kind: user.kind, apps: user.apps, via: "session", sessionId: `test-session-${user.id}`, clientName: "Test client", app };
}
