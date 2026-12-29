-- What a person set in Messenger, the same on all their phones. `value` is the phone's own (workers/messenger/src/settings.ts), NULL for one
-- set back to the usual; `at` is when it was changed.
CREATE TABLE messenger_settings (
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	value TEXT,
	at INTEGER NOT NULL,
	PRIMARY KEY (user_id, name)
) WITHOUT ROWID;

-- Their own pictures behind chats, which a setting names as `picture:<id>`; `data` is base64.
CREATE TABLE messenger_backgrounds (
	user_id INTEGER NOT NULL,
	id TEXT NOT NULL,
	data TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, id)
);
