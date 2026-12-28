-- The talk with Coco about everything (src/chat): one row per message of the owner, with Coco's answer to it.
CREATE TABLE chat (
	id TEXT PRIMARY KEY,
	said TEXT NOT NULL,
	-- NULL while Coco is at it.
	reply TEXT,
	-- What Coco is at meanwhile, in a few words.
	doing TEXT NOT NULL DEFAULT '',
	-- JSON lists: the rows of `activity` Coco wrote for it, and the jobs the answer is about.
	did TEXT NOT NULL DEFAULT '[]',
	jobs TEXT NOT NULL DEFAULT '[]',
	-- Whoever answers it is given up on after this, and the cron answers it.
	busy_until INTEGER NOT NULL,
	created_at INTEGER NOT NULL,
	answered_at INTEGER
);
CREATE INDEX chat_created ON chat (created_at);
CREATE INDEX chat_waiting ON chat (busy_until) WHERE reply IS NULL;
