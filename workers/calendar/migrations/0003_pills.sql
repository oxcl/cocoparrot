-- The Pills calendar: one more kind, and when it was last read. SQLite can't change a CHECK, so the table is made again.
CREATE TABLE calendars_new (
	user_id INTEGER NOT NULL,
	id TEXT NOT NULL,
	name TEXT NOT NULL,
	color TEXT NOT NULL,
	kind TEXT NOT NULL CHECK (kind IN ('own', 'external', 'birthdays', 'pills')),
	visible INTEGER NOT NULL,
	-- External calendars only.
	account_id INTEGER,
	account_email TEXT,
	provider TEXT,
	error TEXT,
	is_default INTEGER NOT NULL,
	-- JSON lists of alerts.
	alerts TEXT NOT NULL,
	all_day_alerts TEXT NOT NULL,
	position INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	-- A deleted calendar stays as a tombstone so other devices learn of it.
	deleted INTEGER NOT NULL,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, id)
);
INSERT INTO calendars_new (user_id, id, name, color, kind, visible, account_id, account_email, provider, error, is_default, alerts, all_day_alerts, position, updated_at, deleted, rev)
SELECT user_id, id, name, color, kind, visible, account_id, account_email, provider, error, is_default, alerts, all_day_alerts, position, updated_at, deleted, rev FROM calendars;
DROP TABLE calendars;
ALTER TABLE calendars_new RENAME TO calendars;
CREATE INDEX calendars_rev ON calendars (user_id, rev);

ALTER TABLE settings ADD COLUMN pills_at INTEGER NOT NULL DEFAULT 0;
