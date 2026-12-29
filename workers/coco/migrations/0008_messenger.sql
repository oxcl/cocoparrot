CREATE TABLE messenger_messages (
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
	updated_at INTEGER NOT NULL, line_id INTEGER, sub_id INTEGER, search TEXT NOT NULL DEFAULT '', sender TEXT,
	PRIMARY KEY (device_id, local_id)
);

CREATE INDEX messenger_messages_by_address ON messenger_messages (address_key, date);

CREATE INDEX messenger_messages_by_date ON messenger_messages (date);

CREATE TABLE messenger_crashes (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	device_id TEXT NOT NULL,
	report TEXT NOT NULL,
	created_at INTEGER NOT NULL
);

CREATE TABLE messenger_users (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	username TEXT NOT NULL UNIQUE COLLATE NOCASE,
	kind TEXT NOT NULL CHECK (kind IN ('owner', 'member', 'agent')),
	feed_since INTEGER NOT NULL, -- incoming messages older than this start out read for this user
	created_at INTEGER NOT NULL, auth_user_id INTEGER);

CREATE TABLE messenger_lines (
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

CREATE INDEX messenger_messages_conversation ON messenger_messages (line_id, address_key, date);

CREATE INDEX messenger_messages_updated ON messenger_messages (updated_at);

CREATE TABLE messenger_grants (
	user_id INTEGER NOT NULL,
	line_id INTEGER NOT NULL,
	can_read INTEGER NOT NULL DEFAULT 1,
	can_send INTEGER NOT NULL DEFAULT 0,
	can_organize INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (user_id, line_id)
);

CREATE TABLE messenger_conv_state (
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

CREATE INDEX messenger_conv_state_updated ON messenger_conv_state (user_id, updated_at);

CREATE TABLE messenger_drafts (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	line_id INTEGER NOT NULL DEFAULT 0, -- 0 = no line chosen yet
	address TEXT NOT NULL,
	address_key TEXT NOT NULL,
	body TEXT NOT NULL,
	updated_at INTEGER NOT NULL,
	UNIQUE (user_id, line_id, address_key)
);

CREATE INDEX messenger_messages_by_date_id ON messenger_messages (date, device_id, local_id);

CREATE UNIQUE INDEX messenger_users_auth_user ON messenger_users (auth_user_id) WHERE auth_user_id IS NOT NULL;

CREATE TABLE messenger_devices (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	installation_id TEXT NOT NULL,
	session_id TEXT,
	push_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
, push_transport TEXT NOT NULL DEFAULT 'none');

CREATE UNIQUE INDEX messenger_devices_session ON messenger_devices (session_id) WHERE session_id IS NOT NULL;

CREATE UNIQUE INDEX messenger_devices_installation ON messenger_devices (user_id, installation_id);

CREATE TABLE messenger_outbox (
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

CREATE INDEX messenger_outbox_by_status ON messenger_outbox (status, created_at);

CREATE UNIQUE INDEX messenger_outbox_client ON messenger_outbox (user_id, client_id) WHERE client_id IS NOT NULL;

CREATE TABLE messenger_attachments (
	id TEXT PRIMARY KEY,
	device_id TEXT,
	local_id INTEGER,
	outbox_id TEXT,
	user_id INTEGER,
	n INTEGER NOT NULL DEFAULT 0,    -- its place in the message
	type TEXT NOT NULL,
	name TEXT,
	size INTEGER NOT NULL DEFAULT 0,
	state TEXT NOT NULL,             -- waiting (for the phone to bring it) | stored | gone (only on the phone, or sent)
	date INTEGER NOT NULL            -- of its message; when it was uploaded, for one to send
);

CREATE UNIQUE INDEX messenger_attachments_message ON messenger_attachments (device_id, local_id, n) WHERE device_id IS NOT NULL;

CREATE INDEX messenger_attachments_outbox ON messenger_attachments (outbox_id, n) WHERE outbox_id IS NOT NULL;

CREATE INDEX messenger_attachments_state ON messenger_attachments (state, date);

CREATE TABLE messenger_attachment_data (
	id TEXT NOT NULL,
	n INTEGER NOT NULL,
	data TEXT NOT NULL,
	PRIMARY KEY (id, n)
);

-- The owner's own row, joined with their account when they first sign in.
INSERT INTO messenger_users (id, username, kind, feed_since, created_at) VALUES (1, 'admin', 'owner', 0, CAST(strftime('%s', 'now') AS INTEGER) * 1000);
