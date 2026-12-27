-- A message to somebody at a company: an agent drafts it (work of the new kind `message`), the owner says it in their own words.
CREATE TABLE messages (
	id TEXT PRIMARY KEY,                    -- the Message item it is for
	draft TEXT NOT NULL DEFAULT '',
	sources TEXT NOT NULL DEFAULT '[]',     -- JSON, ids of the material the draft uses
	reach TEXT NOT NULL DEFAULT '',         -- where to write to them: a web or mail address; '' while nobody knows one
	text TEXT NOT NULL DEFAULT '',          -- the owner's words
	updated_at INTEGER NOT NULL
);

-- SQLite can't change a CHECK, so the table is made anew.
CREATE TABLE work_new (
	id TEXT PRIMARY KEY,
	kind TEXT NOT NULL CHECK (kind IN ('judge', 'research', 'write', 'message')),
	job_id TEXT,                            -- judge, write, message
	company_id TEXT,                        -- research
	status TEXT NOT NULL CHECK (status IN ('waiting', 'claimed', 'done', 'failed', 'cancelled')),
	attempts INTEGER NOT NULL DEFAULT 0,    -- claims that ended without a result
	last_problem TEXT NOT NULL DEFAULT '',
	agent_id TEXT,
	claim TEXT,                             -- the last one; new with every claim, so a late answer to an old one is refused
	claimed_at INTEGER,                     -- of the last claim: what the owner answered later isn't in its result
	expires_at INTEGER,
	result TEXT,                            -- JSON, what completing it answered
	created_at INTEGER NOT NULL,
	done_at INTEGER
);
INSERT INTO work_new (id, kind, job_id, company_id, status, attempts, last_problem, agent_id, claim, claimed_at, expires_at, result, created_at, done_at)
SELECT id, kind, job_id, company_id, status, attempts, last_problem, agent_id, claim, claimed_at, expires_at, result, created_at, done_at FROM work;
DROP TABLE work;
ALTER TABLE work_new RENAME TO work;
CREATE UNIQUE INDEX work_job_open ON work (kind, job_id) WHERE job_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');
CREATE UNIQUE INDEX work_company_open ON work (kind, company_id) WHERE company_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');
CREATE INDEX work_status ON work (status, created_at);

-- The messages that wait already get a draft too.
INSERT INTO work (id, kind, job_id, status, created_at)
SELECT lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)), 2) || '-a' || substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6))), 'message', job_id, 'waiting', unixepoch() * 1000
FROM items WHERE type = 'message' AND state = 'open' GROUP BY job_id;
