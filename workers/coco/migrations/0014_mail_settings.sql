-- What a person set in Mail, the same on all their phones (packages/worker-kit/src/settings.ts). `value` is the phone's own, NULL for one
-- set back to the usual; `at` is when it was changed. `user_id` is of auth_users.
CREATE TABLE mail_settings (
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	value TEXT,
	at INTEGER NOT NULL,
	PRIMARY KEY (user_id, name)
) WITHOUT ROWID;
