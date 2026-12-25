-- Coco Auth: identities, app access, sessions, API keys, two-step verification and sign-in throttling.
-- All times are Unix milliseconds.

CREATE TABLE users (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	username TEXT NOT NULL UNIQUE COLLATE NOCASE,
	kind TEXT NOT NULL CHECK (kind IN ('owner', 'member', 'agent')),
	pw_hash TEXT,              -- see src/lib/password.ts; NULL = no password sign-in (agents, or not set yet)
	pw_changed_at INTEGER,
	created_at INTEGER NOT NULL,
	disabled_at INTEGER
);
-- Exactly one owner.
CREATE UNIQUE INDEX users_single_owner ON users (kind) WHERE kind = 'owner';

-- Which apps a user may use. The owner may use every app and needs no rows.
CREATE TABLE user_apps (
	user_id INTEGER NOT NULL REFERENCES users (id),
	app TEXT NOT NULL,
	PRIMARY KEY (user_id, app)
);

-- One row per sign-in (phone, browser, CLI). The refresh token is crt_<id>.<secret>; only SHA-256(secret) is kept.
CREATE TABLE sessions (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL REFERENCES users (id),
	app TEXT NOT NULL,
	client_kind TEXT NOT NULL,
	client_name TEXT NOT NULL,
	refresh_hash TEXT NOT NULL,     -- current secret
	prev_refresh_hash TEXT,         -- the secret it replaced (racing duplicate refreshes within the grace period)
	rotated_at INTEGER,
	created_at INTEGER NOT NULL,
	last_used_at INTEGER NOT NULL,  -- idle expiry counts from here
	expires_at INTEGER NOT NULL,    -- absolute expiry
	ip TEXT,
	user_agent TEXT,
	revoked_at INTEGER,
	revoke_reason TEXT
);
CREATE INDEX sessions_user ON sessions (user_id, revoked_at);

-- Secrets a session has already rotated away from. Presenting one of these again means the refresh token was
-- copied (reuse): the session is revoked. A secret that was never issued is just rejected, so knowing a session id
-- (it is in every access token's `sid`) is not enough to end someone's session.
CREATE TABLE used_refresh_hashes (
	session_id TEXT NOT NULL,
	hash TEXT NOT NULL,
	used_at INTEGER NOT NULL,
	PRIMARY KEY (session_id, hash)
);

CREATE TABLE api_keys (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL REFERENCES users (id),
	name TEXT NOT NULL,
	key_hash TEXT NOT NULL UNIQUE,  -- SHA-256 hex of the whole "ck_…" key
	created_at INTEGER NOT NULL,
	last_used_at INTEGER,
	revoked_at INTEGER
);
CREATE INDEX api_keys_user ON api_keys (user_id);

-- TOTP seed, sealed with a key derived from PASSWORD_PEPPER (src/lib/secretbox.ts). confirmed_at NULL = enrolment
-- started but not confirmed yet (not enforced at sign-in).
CREATE TABLE mfa_totp (
	user_id INTEGER PRIMARY KEY REFERENCES users (id),
	secret_sealed TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	confirmed_at INTEGER
);

-- Time steps already used per user, so a TOTP code works once.
CREATE TABLE totp_used_steps (
	user_id INTEGER NOT NULL,
	step INTEGER NOT NULL,
	used_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, step)
);

CREATE TABLE recovery_codes (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL REFERENCES users (id),
	code_hash TEXT NOT NULL,        -- SHA-256 hex of the normalised code (80 random bits)
	created_at INTEGER NOT NULL,
	used_at INTEGER
);
CREATE INDEX recovery_codes_user ON recovery_codes (user_id, code_hash);

-- A password sign-in waiting for its second step. id = SHA-256 hex of the mfa_… token.
CREATE TABLE mfa_challenges (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	app TEXT NOT NULL,
	client_kind TEXT NOT NULL,
	client_name TEXT NOT NULL,
	ip TEXT,
	user_agent TEXT,
	created_at INTEGER NOT NULL,
	expires_at INTEGER NOT NULL,
	attempts INTEGER NOT NULL DEFAULT 0,
	used_at INTEGER
);
CREATE INDEX mfa_challenges_expires ON mfa_challenges (expires_at);

-- Failed sign-ins (password or second step), counted per IP and per username in a sliding window.
CREATE TABLE auth_attempts (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	scope TEXT NOT NULL CHECK (scope IN ('ip', 'user')),
	key TEXT NOT NULL,
	ts INTEGER NOT NULL
);
CREATE INDEX auth_attempts_key ON auth_attempts (scope, key, ts);
CREATE INDEX auth_attempts_ts ON auth_attempts (ts);
