-- A new kind of date, 'death': the day someone passed away. SQLite can't change a CHECK in place, so the table is rebuilt.
CREATE TABLE dates (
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
INSERT INTO dates SELECT id, person_id, user_id, kind, label, calendar, month, day, year FROM events;
DROP TABLE events;
ALTER TABLE dates RENAME TO events;
CREATE INDEX events_person ON events (person_id);
CREATE INDEX events_user ON events (user_id);
