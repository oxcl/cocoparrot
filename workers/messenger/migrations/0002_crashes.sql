-- Crash reports uploaded by the app (for debugging).
CREATE TABLE crashes (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	device_id TEXT NOT NULL,
	report TEXT NOT NULL,
	created_at INTEGER NOT NULL
);
