-- Coco Hub rings the reminders now, and its own server wakes the phone for them.
DROP INDEX devices_wake;
ALTER TABLE devices DROP COLUMN wake_at;
