-- Users, phone lines, permissions and per-user conversation state.
-- Every person or agent is a user. Read state, stars, archive, pins and drafts belong to a user and are shared by
-- all of that user's clients (phones, web sessions, API keys). Spam and trash are shared by everyone.

CREATE TABLE users (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	username TEXT NOT NULL UNIQUE COLLATE NOCASE,
	kind TEXT NOT NULL CHECK (kind IN ('owner', 'member', 'agent')),
	pw_hash TEXT,              -- PBKDF2; NULL = no password login (agents) or, for the owner, the WEB_PASSWORD secret
	salt TEXT,
	feed_since INTEGER NOT NULL, -- incoming messages older than this start out read for this user
	created_at INTEGER NOT NULL,
	disabled_at INTEGER
);

-- The existing single login becomes the owner. Its feed starts at 0: everything not read on the phone is unread.
INSERT INTO users (id, username, kind, feed_since, created_at) VALUES (1, 'admin', 'owner', 0, CAST(strftime('%s', 'now') AS INTEGER) * 1000);

-- Phones belong to the user who paired them.
ALTER TABLE devices ADD COLUMN user_id INTEGER NOT NULL DEFAULT 1;

-- A line is one SIM subscription on one phone. sub_id -1 = "the phone's SMS" when SIMs are unknown.
CREATE TABLE lines (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	device_id TEXT NOT NULL,
	sub_id INTEGER NOT NULL,
	slot INTEGER,
	number TEXT,
	carrier TEXT,
	label TEXT,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	removed_at INTEGER,
	UNIQUE (device_id, sub_id)
);

INSERT INTO lines (device_id, sub_id, label, created_at, updated_at)
SELECT id, -1, name, created_at, created_at FROM devices;

ALTER TABLE messages ADD COLUMN line_id INTEGER;
ALTER TABLE messages ADD COLUMN sub_id INTEGER;
UPDATE messages SET line_id = (SELECT l.id FROM lines l WHERE l.device_id = messages.device_id AND l.sub_id = -1);
CREATE INDEX messages_conversation ON messages (line_id, address_key, date);
CREATE INDEX messages_updated ON messages (updated_at);

-- What a non-owner user may do on a line. line_id 0 = every line, now and future.
CREATE TABLE grants (
	user_id INTEGER NOT NULL,
	line_id INTEGER NOT NULL,
	can_read INTEGER NOT NULL DEFAULT 1,
	can_send INTEGER NOT NULL DEFAULT 0,
	can_organize INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (user_id, line_id)
);

-- Bearer keys for agents, CLIs and other apps. A key acts as its user.
CREATE TABLE api_keys (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	key_hash TEXT NOT NULL UNIQUE,
	created_at INTEGER NOT NULL,
	last_used_at INTEGER,
	revoked_at INTEGER
);

-- One row per (user, conversation) once the user has touched it.
CREATE TABLE conv_state (
	user_id INTEGER NOT NULL,
	line_id INTEGER NOT NULL,
	address_key TEXT NOT NULL,
	read_until INTEGER NOT NULL DEFAULT 0, -- incoming messages at or before this time are read
	starred INTEGER NOT NULL DEFAULT 0,
	archived_at INTEGER,                   -- archived until an incoming message newer than this arrives
	pinned_at INTEGER,
	updated_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, line_id, address_key)
);
CREATE INDEX conv_state_updated ON conv_state (user_id, updated_at);

-- Owner state from what the phone already knew: read flags and the old global pins.
INSERT INTO conv_state (user_id, line_id, address_key, read_until, pinned_at, updated_at)
SELECT 1, m.line_id, m.address_key,
	COALESCE(MAX(CASE WHEN m.type <> 1 OR m.read = 1 THEN m.date END), 0),
	(SELECT p.pinned_at FROM pins p WHERE p.address_key = m.address_key),
	CAST(strftime('%s', 'now') AS INTEGER) * 1000
FROM messages m WHERE m.line_id IS NOT NULL
GROUP BY m.line_id, m.address_key;

DROP TABLE pins;

CREATE TABLE drafts (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	line_id INTEGER NOT NULL DEFAULT 0, -- 0 = no line chosen yet
	address TEXT NOT NULL,
	address_key TEXT NOT NULL,
	body TEXT NOT NULL,
	updated_at INTEGER NOT NULL,
	UNIQUE (user_id, line_id, address_key)
);

ALTER TABLE outbox ADD COLUMN line_id INTEGER;
ALTER TABLE outbox ADD COLUMN user_id INTEGER;
