CREATE TABLE push_phones (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	session_id TEXT NOT NULL UNIQUE,
	installation_id TEXT NOT NULL,
	-- 'fcm' (push_token = its Firebase token), 'socket' (its own connection, held by its PushHub object) or 'none'.
	push_transport TEXT NOT NULL DEFAULT 'none',
	push_token TEXT,
	UNIQUE (user_id, installation_id)
);

CREATE TABLE push_addresses (
	id TEXT PRIMARY KEY,
	phone_id TEXT NOT NULL REFERENCES push_phones (id) ON DELETE CASCADE
);

CREATE INDEX push_addresses_phone ON push_addresses (phone_id);

CREATE TABLE push_firebase (
	user_id INTEGER PRIMARY KEY,
	project TEXT NOT NULL,
	sealed_key TEXT NOT NULL
);
