-- Several reminder hours a day; no per-person days-ahead number (starred people use the user's one); no calendar
-- preference (every date shows and is written in its own calendar, with the other beside it).

-- "9,18": the local hours (0-23) at which the day's reminders go out, ascending.
ALTER TABLE settings ADD COLUMN notify_hours TEXT NOT NULL DEFAULT '9';
UPDATE settings SET notify_hours = CAST(notify_hour AS TEXT);
ALTER TABLE settings DROP COLUMN calendar;
ALTER TABLE settings RENAME COLUMN default_days_before TO days_before;
-- The slot ("2026-12-19#09": local date and hour) whose reminders were last handled; replaces last_run_date.
ALTER TABLE settings ADD COLUMN last_run_slot TEXT;
UPDATE settings SET last_run_slot = last_run_date || '#' || printf('%02d', notify_hour) WHERE last_run_date IS NOT NULL;
ALTER TABLE settings DROP COLUMN notify_hour;
ALTER TABLE settings DROP COLUMN last_run_date;

ALTER TABLE people DROP COLUMN days_before;

-- A reminder is remembered per hour too, so every hour of the day sends it again. Only today's rows matter: start empty.
DROP TABLE sent;
CREATE TABLE sent (
	user_id INTEGER NOT NULL,
	event_key TEXT NOT NULL,
	occurrence TEXT NOT NULL,
	moment TEXT NOT NULL CHECK (moment IN ('day', 'ahead')),
	hour INTEGER NOT NULL,
	sent_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, event_key, occurrence, moment, hour)
);
