-- A phone with Coco Push. A new sign-in on it is a new row, and the apps get new addresses.
CREATE TABLE phones (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	session_id TEXT NOT NULL UNIQUE,
	installation_id TEXT NOT NULL,
	-- 'fcm' (push_token = its Firebase token), 'socket' (its own connection, held by its PushHub object) or 'none'.
	push_transport TEXT NOT NULL DEFAULT 'none',
	push_token TEXT,
	UNIQUE (user_id, installation_id)
);
-- An address one app on the phone gave to its server: https://<this worker>/p/<id>. Who knows it may send.
CREATE TABLE addresses (
	id TEXT PRIMARY KEY,
	phone_id TEXT NOT NULL REFERENCES phones (id) ON DELETE CASCADE
);
CREATE INDEX addresses_phone ON addresses (phone_id);
-- The person's own Firebase project: its service-account key, sealed with SEALING_KEY.
CREATE TABLE firebase (
	user_id INTEGER PRIMARY KEY,
	project TEXT NOT NULL,
	sealed_key TEXT NOT NULL
);
