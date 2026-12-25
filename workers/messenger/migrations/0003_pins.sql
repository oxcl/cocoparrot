-- Pinned conversations (shared by the phone and the web app).
CREATE TABLE pins (
	address_key TEXT PRIMARY KEY,
	address TEXT NOT NULL,
	pinned_at INTEGER NOT NULL
);
