CREATE TABLE pills_settings (
	user_id INTEGER PRIMARY KEY,
	-- IANA zone the web app works in; the phone sends its own when it registers.
	time_zone TEXT NOT NULL DEFAULT 'UTC',
	-- Revision counter: every sync that changes something takes the next number and stamps the rows it wrote.
	rev INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE pills_pills (
	user_id INTEGER NOT NULL,
	id TEXT NOT NULL,
	name TEXT NOT NULL DEFAULT '',
	strength TEXT NOT NULL DEFAULT '',
	form TEXT NOT NULL DEFAULT 'tablet',
	dose_amount REAL NOT NULL DEFAULT 1,
	dose_unit TEXT NOT NULL DEFAULT 'tablet',
	color TEXT NOT NULL DEFAULT '#3a7bd5',
	notes TEXT NOT NULL DEFAULT '',
	-- JSON, see docs/pills/API.md "Schedule".
	schedule TEXT NOT NULL DEFAULT '{}',
	start_at INTEGER NOT NULL DEFAULT 0,
	reminder TEXT NOT NULL DEFAULT 'alarm',
	snooze_min INTEGER NOT NULL DEFAULT 10,
	nag_every_min INTEGER NOT NULL DEFAULT 10,
	nag_max INTEGER NOT NULL DEFAULT 6,
	missed_after_min INTEGER NOT NULL DEFAULT 120,
	-- NULL = a temporary pill (archived by itself when the stock runs out).
	restock_threshold REAL,
	archived_at INTEGER,
	updated_at INTEGER NOT NULL,
	-- A deleted pill stays as a tombstone so other devices learn of it.
	deleted INTEGER NOT NULL DEFAULT 0,
	rev INTEGER NOT NULL, night_alarm INTEGER NOT NULL DEFAULT 0, icon TEXT NOT NULL DEFAULT '💊',
	PRIMARY KEY (user_id, id)
);

CREATE INDEX pills_rev ON pills_pills (user_id, rev);

CREATE TABLE pills_doses (
	user_id INTEGER NOT NULL,
	pill_id TEXT NOT NULL,
	due_at INTEGER NOT NULL,
	status TEXT NOT NULL CHECK (status IN ('taken', 'skipped', 'missed')),
	at INTEGER NOT NULL,
	amount REAL NOT NULL,
	updated_at INTEGER NOT NULL,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, pill_id, due_at)
);

CREATE INDEX pills_doses_rev ON pills_doses (user_id, rev);

CREATE INDEX pills_doses_due ON pills_doses (user_id, due_at);

CREATE TABLE pills_stock_entries (
	user_id INTEGER NOT NULL,
	id TEXT NOT NULL,
	pill_id TEXT NOT NULL,
	kind TEXT NOT NULL CHECK (kind IN ('start', 'refill', 'adjust')),
	delta REAL NOT NULL,
	at INTEGER NOT NULL,
	note TEXT NOT NULL DEFAULT '',
	updated_at INTEGER NOT NULL,
	deleted INTEGER NOT NULL DEFAULT 0,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, id)
);

CREATE INDEX pills_stock_rev ON pills_stock_entries (user_id, rev);

CREATE INDEX pills_stock_pill ON pills_stock_entries (user_id, pill_id);

CREATE TABLE pills_devices (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	installation_id TEXT NOT NULL,
	session_id TEXT,
	push_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
, push_transport TEXT NOT NULL DEFAULT 'none');

CREATE UNIQUE INDEX pills_devices_installation ON pills_devices (user_id, installation_id);

CREATE INDEX pills_devices_session ON pills_devices (session_id);
