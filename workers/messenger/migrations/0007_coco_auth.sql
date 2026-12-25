-- Sign-in moves to Coco Auth (docs/ARCHITECTURE.md §4). Passwords, API keys and device tokens live there or nowhere;
-- this database keeps only messenger's own data. The schema has no foreign keys, so tables can be rebuilt in place.

-- Users: one local row per Coco Auth user (grants, conv_state, drafts and the outbox keep using the local id). The
-- Coco Auth owner always maps to row 1, whatever its username; everyone else gets a new row on their first request.
-- Rows other than the owner's can never be linked to a Coco Auth user, so they go, with their per-user data.
DELETE FROM grants WHERE user_id <> 1;
DELETE FROM conv_state WHERE user_id <> 1;
DELETE FROM drafts WHERE user_id <> 1;
DELETE FROM users WHERE id <> 1;
ALTER TABLE users DROP COLUMN pw_hash;
ALTER TABLE users DROP COLUMN salt;
ALTER TABLE users DROP COLUMN disabled_at;
ALTER TABLE users ADD COLUMN auth_user_id INTEGER;
CREATE UNIQUE INDEX users_auth_user ON users (auth_user_id) WHERE auth_user_id IS NOT NULL;

DROP TABLE api_keys;

-- Phones: a device is one phone installation of one user (installation_id, sent by the app), signed in through one
-- Coco Auth session (session_id, NULL once that session is replaced). Signing in again on the same phone moves the row
-- to the new session, so its lines and messages stay on the same device id. Phones paired with the old device tokens
-- can't sign in that way, so they go with everything they synced (lines, messages, read state, drafts, outbox, crash
-- reports): a phone uploads its whole SMS history again after it signs in, so nothing is lost and nothing is doubled.
DELETE FROM messages;
DELETE FROM lines;
DELETE FROM conv_state;
DELETE FROM drafts;
DELETE FROM grants;
DELETE FROM crashes;
DELETE FROM outbox;
DROP TABLE devices;
CREATE TABLE devices (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	installation_id TEXT NOT NULL,
	session_id TEXT,
	fcm_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX devices_session ON devices (session_id) WHERE session_id IS NOT NULL;
CREATE UNIQUE INDEX devices_installation ON devices (user_id, installation_id);

-- Outbox: every item is sent on a line, for a user.
CREATE TABLE outbox_new (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	line_id INTEGER NOT NULL,
	address TEXT NOT NULL,
	address_key TEXT NOT NULL,
	body TEXT NOT NULL,
	status TEXT NOT NULL,          -- pending | sending | sent | failed
	error TEXT,
	device_id TEXT,                -- the phone that claimed it
	client_id TEXT,                -- the sender's idempotency key
	attempts INTEGER NOT NULL DEFAULT 0,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL
);
INSERT INTO outbox_new (id, user_id, line_id, address, address_key, body, status, error, device_id, client_id, attempts, created_at, updated_at)
SELECT id, user_id, line_id, address, address_key, body, status, error, device_id, client_id, attempts, created_at, updated_at
FROM outbox;
DROP TABLE outbox;
ALTER TABLE outbox_new RENAME TO outbox;
CREATE INDEX outbox_by_status ON outbox (status, created_at);
CREATE UNIQUE INDEX outbox_client ON outbox (user_id, client_id) WHERE client_id IS NOT NULL;
