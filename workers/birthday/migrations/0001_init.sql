-- Coco Birthday. Identity is Coco Auth's; every row here belongs to one Coco Auth user (user_id = their id).
-- No foreign keys: tables can be rebuilt in place.

-- Per-user settings, created on a user's first request.
CREATE TABLE settings (
	user_id INTEGER PRIMARY KEY,
	-- IANA zone the reminders are timed in; the phone sends its own when it registers.
	time_zone TEXT NOT NULL DEFAULT 'UTC',
	-- Local hour (0-23) at which the day's reminders go out.
	notify_hour INTEGER NOT NULL DEFAULT 9,
	-- How many days ahead a starred person is announced, unless the person has their own number (0 = never ahead).
	default_days_before INTEGER NOT NULL DEFAULT 3,
	-- The user's local date (YYYY-MM-DD) whose reminders were last handled.
	last_run_date TEXT
);

CREATE TABLE people (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	starred INTEGER NOT NULL DEFAULT 0,
	-- Own "days before" for a starred person; NULL = the user's default.
	days_before INTEGER,
	-- Android's lookup key of the linked phone contact (survives contact merges and edits); NULL = not a contact.
	contact_key TEXT,
	notes TEXT NOT NULL DEFAULT '',
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL
);
CREATE INDEX people_user ON people (user_id);
CREATE UNIQUE INDEX people_contact ON people (user_id, contact_key) WHERE contact_key IS NOT NULL;

-- A date to remember about a person: a birthday, an anniversary or something else with a label. Every person has at
-- least one. year is the year it began (birth year, wedding year), NULL when unknown.
CREATE TABLE events (
	id TEXT PRIMARY KEY,
	person_id TEXT NOT NULL,
	user_id INTEGER NOT NULL,
	kind TEXT NOT NULL CHECK (kind IN ('birthday', 'anniversary', 'other')),
	label TEXT NOT NULL DEFAULT '',
	month INTEGER NOT NULL CHECK (month BETWEEN 1 AND 12),
	day INTEGER NOT NULL CHECK (day BETWEEN 1 AND 31),
	year INTEGER
);
CREATE INDEX events_person ON events (person_id);
CREATE INDEX events_user ON events (user_id);

-- Reminders already sent (one row per event date, occurrence and moment), so an hour that runs twice or a retry after a
-- failed push never notifies twice. event_key = person id + kind + label + month-day, so editing the date starts afresh.
CREATE TABLE sent (
	user_id INTEGER NOT NULL,
	event_key TEXT NOT NULL,
	occurrence TEXT NOT NULL,
	moment TEXT NOT NULL CHECK (moment IN ('day', 'ahead')),
	sent_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, event_key, occurrence, moment)
);

-- Phones: one installation of one user, signed in through one Coco Auth session.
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
CREATE UNIQUE INDEX devices_installation ON devices (user_id, installation_id);
CREATE INDEX devices_session ON devices (session_id);
