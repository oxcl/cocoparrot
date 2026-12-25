-- Push through @coco/push (docs/mail/API.md §6b): a device is one Coco Auth session of the app and chooses how it is
-- reached. The old rows (keyed by FCM token) go: phones register again at their next start.
DROP TABLE devices;
CREATE TABLE devices (
  session_id TEXT PRIMARY KEY,
  auth_user_id INTEGER NOT NULL,          -- Coco Auth user id
  transport TEXT NOT NULL,                -- 'fcm' | 'socket' | 'none'
  token TEXT,                             -- fcm: the phone's registration token
  preview INTEGER NOT NULL DEFAULT 1,
  created_at INTEGER NOT NULL,
  last_seen INTEGER NOT NULL              -- the session last called the API (kept to the hour)
);
-- One Firebase token is one phone.
CREATE UNIQUE INDEX idx_devices_token ON devices(token) WHERE token IS NOT NULL;

-- What each device has just been sent, so a repeated or concurrent announcement doesn't buzz twice (kept 6 h).
CREATE TABLE pushed (
  session_id TEXT NOT NULL REFERENCES devices(session_id) ON DELETE CASCADE,
  account_id INTEGER NOT NULL,
  msg_id TEXT NOT NULL,
  at INTEGER NOT NULL,
  PRIMARY KEY (session_id, account_id, msg_id)
) WITHOUT ROWID;

-- The diagnostics now name a device by its session, not by an FCM token.
ALTER TABLE push_log RENAME COLUMN token TO device;

-- When the server stored a message (GET /api/device/new): milliseconds, strictly increasing, so it pages without gaps.
-- Set by a trigger, whatever writes the message; a later update of the row leaves it.
ALTER TABLE messages ADD COLUMN stored_at INTEGER;
CREATE INDEX idx_messages_stored ON messages(stored_at);
CREATE TRIGGER messages_stored AFTER INSERT ON messages BEGIN
  UPDATE messages SET stored_at = MAX(
    CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER),
    COALESCE((SELECT MAX(stored_at) FROM messages), 0) + 1
  ) WHERE account_id = new.account_id AND id = new.id;
END;
