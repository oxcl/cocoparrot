-- What the agents look for: one row per search ("IT jobs in Germany") instead of texts that say everything at once.
CREATE TABLE searches (
	id TEXT PRIMARY KEY,
	kinds TEXT NOT NULL DEFAULT '[]',       -- JSON string lists; empty: any
	workplace TEXT NOT NULL CHECK (workplace IN ('any', 'remote', 'on_site')),
	countries TEXT NOT NULL DEFAULT '[]',
	pay TEXT NOT NULL DEFAULT 'null',       -- JSON { amount, currency, per } or null
	languages TEXT NOT NULL DEFAULT '[]',
	sponsor INTEGER NOT NULL DEFAULT 0,
	note TEXT NOT NULL DEFAULT '',
	enabled INTEGER NOT NULL DEFAULT 1,
	created_at INTEGER NOT NULL,
	deleted_at INTEGER
);

ALTER TABLE search DROP COLUMN instructions;
ALTER TABLE search DROP COLUMN minimums;
ALTER TABLE search DROP COLUMN roles;
ALTER TABLE search DROP COLUMN countries;
ALTER TABLE search RENAME TO search_lists;
