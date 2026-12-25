-- One-time codes with which an app that is signed in on a phone signs in another Coco app there. id = SHA-256 hex of
-- the hop_… code.
CREATE TABLE app_codes (
	id TEXT PRIMARY KEY,
	session_id TEXT NOT NULL,       -- the session that asked for it; it must still be live when the code is used
	app TEXT NOT NULL,              -- the only app it signs in to
	expires_at INTEGER NOT NULL
);
CREATE INDEX app_codes_expires ON app_codes (expires_at);
