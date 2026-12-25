-- single-use tickets for starting an OAuth connect flow from the app
CREATE TABLE connect_tickets (jti TEXT PRIMARY KEY, exp INTEGER NOT NULL);
-- phones registered for push (FCM). principal = who the device logged in as, so unread is judged from THEIR point of view.
CREATE TABLE devices (
  token TEXT PRIMARY KEY,
  kind TEXT NOT NULL,         -- 'owner' | 'member' | 'key'
  ref INTEGER NOT NULL,       -- member id / key id (0 for the owner)
  platform TEXT NOT NULL DEFAULT 'android',
  preview INTEGER NOT NULL DEFAULT 1,   -- 1 = include sender + subject in the push payload
  created_at INTEGER NOT NULL,
  last_seen INTEGER
);
CREATE INDEX idx_devices_principal ON devices(kind, ref);
