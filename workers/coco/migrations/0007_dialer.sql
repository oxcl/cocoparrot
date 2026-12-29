CREATE TABLE dialer_counters (
	user_id INTEGER PRIMARY KEY,
	rev INTEGER NOT NULL
);

CREATE TABLE dialer_contacts (
	user_id INTEGER NOT NULL,
	-- A UUID made by whoever added it, a phone or the web.
	id TEXT NOT NULL,
	name TEXT NOT NULL DEFAULT '',
	company TEXT NOT NULL DEFAULT '',
	notes TEXT NOT NULL DEFAULT '',
	starred INTEGER NOT NULL DEFAULT 0,
	-- JSON: [{"value":"+37477123456","label":"Mobile"}]
	phones TEXT NOT NULL DEFAULT '[]',
	emails TEXT NOT NULL DEFAULT '[]',
	-- A deleted contact stays as an empty row, so that phones hear of it.
	deleted INTEGER NOT NULL DEFAULT 0,
	rev INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, id)
) WITHOUT ROWID;

CREATE UNIQUE INDEX dialer_contacts_rev ON dialer_contacts (user_id, rev);
