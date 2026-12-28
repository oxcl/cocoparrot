-- Pictures and other files of MMS: of a message (device_id, local_id), of one waiting to be sent (outbox_id), or uploaded
-- by user_id to go with one. The phone says what a message has first and brings the file after.
CREATE TABLE attachments (
	id TEXT PRIMARY KEY,
	device_id TEXT,
	local_id INTEGER,
	outbox_id TEXT,
	user_id INTEGER,
	n INTEGER NOT NULL DEFAULT 0,    -- its place in the message
	type TEXT NOT NULL,
	name TEXT,
	size INTEGER NOT NULL DEFAULT 0,
	state TEXT NOT NULL,             -- waiting (for the phone to bring it) | stored | gone (only on the phone, or sent)
	date INTEGER NOT NULL            -- of its message; when it was uploaded, for one to send
);
CREATE UNIQUE INDEX attachments_message ON attachments (device_id, local_id, n) WHERE device_id IS NOT NULL;
CREATE INDEX attachments_outbox ON attachments (outbox_id, n) WHERE outbox_id IS NOT NULL;
CREATE INDEX attachments_state ON attachments (state, date);

-- The files, in base64 pieces: a row can hold 2 MB, and D1 hands out binary data one number a byte.
CREATE TABLE attachment_data (
	id TEXT NOT NULL,
	n INTEGER NOT NULL,
	data TEXT NOT NULL,
	PRIMARY KEY (id, n)
);
