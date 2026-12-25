-- Phones paired with this backend.
CREATE TABLE devices (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	token_hash TEXT NOT NULL UNIQUE,
	fcm_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
);

-- Every SMS the phone has seen (incoming and outgoing). `local_id` is the row id in
-- the phone's SMS database, so uploads are idempotent upserts.
CREATE TABLE messages (
	device_id TEXT NOT NULL,
	local_id INTEGER NOT NULL,
	thread_id INTEGER,
	address TEXT NOT NULL,
	address_key TEXT NOT NULL,
	body TEXT NOT NULL DEFAULT '',
	type INTEGER NOT NULL,         -- Android Telephony.Sms type: 1 inbox, 2 sent, 4 outbox, 5 failed, 6 queued
	date INTEGER NOT NULL,         -- epoch millis
	read INTEGER NOT NULL DEFAULT 0,
	spam INTEGER NOT NULL DEFAULT 0,
	deleted INTEGER NOT NULL DEFAULT 0,
	updated_at INTEGER NOT NULL,
	PRIMARY KEY (device_id, local_id)
);
CREATE INDEX messages_by_address ON messages (address_key, date);
CREATE INDEX messages_by_date ON messages (date);

-- Messages written in the web app, waiting for the phone to send them.
CREATE TABLE outbox (
	id TEXT PRIMARY KEY,
	address TEXT NOT NULL,
	address_key TEXT NOT NULL,
	body TEXT NOT NULL,
	status TEXT NOT NULL,          -- pending | sending | sent | failed
	error TEXT,
	device_id TEXT,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL
);
CREATE INDEX outbox_by_status ON outbox (status, created_at);
