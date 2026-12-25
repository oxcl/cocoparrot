-- Reminders: events of one moment, with a Done button. done_at is when that was tapped.
ALTER TABLE events ADD COLUMN kind TEXT NOT NULL DEFAULT 'event';
ALTER TABLE events ADD COLUMN done_at INTEGER;

-- When the phone's next alarm is due (it says so itself). The server pushes at that moment, because some phones drop the
-- alarms of an app they put to sleep. NULL: nothing is coming, or the push has been sent.
ALTER TABLE devices ADD COLUMN wake_at INTEGER;
CREATE INDEX devices_wake ON devices (wake_at) WHERE wake_at IS NOT NULL;
