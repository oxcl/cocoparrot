-- How each phone is told (docs/SHARED.md §5): through Google, its own connection, or not at all.
-- Phones that already have a Firebase token keep using it. One without a session could not be told anything: it registers again.
CREATE TABLE phones (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	installation_id TEXT NOT NULL,
	-- The Coco Auth session it is signed in with.
	session_id TEXT NOT NULL,
	push_transport TEXT NOT NULL CHECK (push_transport IN ('fcm', 'socket', 'none')),
	-- What the transport needs to reach it (the FCM token), NULL for one that needs nothing.
	push_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
);
INSERT INTO phones
	SELECT id, user_id, name, installation_id, session_id, CASE WHEN fcm_token IS NULL THEN 'none' ELSE 'fcm' END, fcm_token, created_at, last_seen_at
	FROM devices WHERE session_id IS NOT NULL;
DROP TABLE devices;
ALTER TABLE phones RENAME TO devices;
CREATE UNIQUE INDEX devices_installation ON devices (user_id, installation_id);
CREATE INDEX devices_session ON devices (session_id);
