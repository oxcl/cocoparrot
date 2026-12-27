-- What was heard, said and decided in a test, in pieces of a few seconds. Kept for a week (src/recordings.ts).
CREATE TABLE recordings (
	id TEXT NOT NULL,
	user_id INTEGER NOT NULL,
	kind TEXT NOT NULL, -- mic (16 kHz), voice (24 kHz), both 16 bit; notes: a JSON object a line
	part INTEGER NOT NULL,
	at INTEGER NOT NULL,
	data BLOB NOT NULL,
	PRIMARY KEY (user_id, id, kind, part)
) STRICT, WITHOUT ROWID;
CREATE INDEX recordings_at ON recordings (at);
