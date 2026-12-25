-- What the month shows of an event, for a whole series: an icon and a short name. Of every kind of calendar, so apart from
-- the event; a provider's refresh never touches it.
CREATE TABLE event_marks (
	user_id INTEGER NOT NULL,
	-- The series' id, else the event's.
	key TEXT NOT NULL,
	-- NULL: whatever fits the event by itself; 'none': not in the month.
	icon TEXT,
	label TEXT NOT NULL,
	updated_at INTEGER NOT NULL,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, key)
);
CREATE INDEX event_marks_rev ON event_marks (user_id, rev);
