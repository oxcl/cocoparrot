CREATE TABLE birthday_settings (
	user_id INTEGER PRIMARY KEY,
	-- IANA zone the reminders are timed in; the phone sends its own when it registers.
	time_zone TEXT NOT NULL DEFAULT 'UTC',
	-- Local hour (0-23) at which the day's reminders go out.
	days_before INTEGER NOT NULL DEFAULT 3,
	-- The user's local date (YYYY-MM-DD) whose reminders were last handled.
	notify_hours TEXT NOT NULL DEFAULT '9');

CREATE TABLE birthday_people (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	starred INTEGER NOT NULL DEFAULT 0,
	-- Own "days before" for a starred person; NULL = the user's default.
	contact_key TEXT,
	notes TEXT NOT NULL DEFAULT '',
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL
, presents TEXT NOT NULL DEFAULT '[]');

CREATE INDEX birthday_people_user ON birthday_people (user_id);

CREATE UNIQUE INDEX birthday_people_contact ON birthday_people (user_id, contact_key) WHERE contact_key IS NOT NULL;

CREATE TABLE birthday_events (
	id TEXT PRIMARY KEY,
	person_id TEXT NOT NULL,
	user_id INTEGER NOT NULL,
	kind TEXT NOT NULL CHECK (kind IN ('birthday', 'anniversary', 'death', 'other')),
	label TEXT NOT NULL DEFAULT '',
	calendar TEXT NOT NULL DEFAULT 'gregorian' CHECK (calendar IN ('gregorian', 'jalali')),
	month INTEGER NOT NULL CHECK (month BETWEEN 1 AND 12),
	day INTEGER NOT NULL CHECK (day BETWEEN 1 AND 31),
	year INTEGER
);

CREATE INDEX birthday_events_person ON birthday_events (person_id);

CREATE INDEX birthday_events_user ON birthday_events (user_id);
