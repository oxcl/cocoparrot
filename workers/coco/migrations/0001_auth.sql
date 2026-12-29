CREATE TABLE auth_users (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	username TEXT NOT NULL UNIQUE COLLATE NOCASE,
	kind TEXT NOT NULL CHECK (kind IN ('owner', 'member', 'agent')),
	pw_hash TEXT,              -- see src/lib/password.ts; NULL = no password sign-in (agents, or not set yet)
	pw_changed_at INTEGER,
	created_at INTEGER NOT NULL,
	disabled_at INTEGER
);

CREATE UNIQUE INDEX auth_users_single_owner ON auth_users (kind) WHERE kind = 'owner';

CREATE TABLE auth_user_apps (
	user_id INTEGER NOT NULL REFERENCES auth_users (id),
	app TEXT NOT NULL,
	PRIMARY KEY (user_id, app)
);

CREATE TABLE auth_sessions (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL REFERENCES auth_users (id),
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

CREATE INDEX auth_sessions_user ON auth_sessions (user_id, revoked_at);

CREATE TABLE auth_used_refresh_hashes (
	session_id TEXT NOT NULL,
	hash TEXT NOT NULL,
	used_at INTEGER NOT NULL,
	PRIMARY KEY (session_id, hash)
);

CREATE TABLE auth_api_keys (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL REFERENCES auth_users (id),
	name TEXT NOT NULL,
	key_hash TEXT NOT NULL UNIQUE,  -- SHA-256 hex of the whole "ck_…" key
	created_at INTEGER NOT NULL,
	last_used_at INTEGER,
	revoked_at INTEGER
);

CREATE INDEX auth_api_keys_user ON auth_api_keys (user_id);

CREATE TABLE auth_mfa_totp (
	user_id INTEGER PRIMARY KEY REFERENCES auth_users (id),
	secret_sealed TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	confirmed_at INTEGER
);

CREATE TABLE auth_totp_used_steps (
	user_id INTEGER NOT NULL,
	step INTEGER NOT NULL,
	used_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, step)
);

CREATE TABLE auth_recovery_codes (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL REFERENCES auth_users (id),
	code_hash TEXT NOT NULL,        -- SHA-256 hex of the normalised code (80 random bits)
	created_at INTEGER NOT NULL,
	used_at INTEGER
);

CREATE INDEX auth_recovery_codes_user ON auth_recovery_codes (user_id, code_hash);

CREATE TABLE auth_mfa_challenges (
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

CREATE INDEX auth_mfa_challenges_expires ON auth_mfa_challenges (expires_at);

CREATE TABLE auth_attempts (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	scope TEXT NOT NULL CHECK (scope IN ('ip', 'user')),
	key TEXT NOT NULL,
	ts INTEGER NOT NULL
);

CREATE INDEX auth_attempts_key ON auth_attempts (scope, key, ts);

CREATE INDEX auth_attempts_ts ON auth_attempts (ts);

CREATE TABLE auth_app_codes (
	id TEXT PRIMARY KEY,
	session_id TEXT NOT NULL,       -- the session that asked for it; it must still be live when the code is used
	app TEXT NOT NULL,              -- the only app it signs in to
	expires_at INTEGER NOT NULL
);

CREATE INDEX auth_app_codes_expires ON auth_app_codes (expires_at);
