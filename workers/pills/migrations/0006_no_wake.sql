-- Coco Calendar rings the reminders and has its own wake-up; a phone with Pills has no alarms any more.
DROP INDEX devices_wake;
ALTER TABLE devices DROP COLUMN wake_at;
