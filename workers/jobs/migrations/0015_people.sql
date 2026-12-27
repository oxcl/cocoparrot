-- The people a person knows at a job, or keeps for it. Theirs, of one job: research finds others, about a company (`contacts`).
CREATE TABLE people (
	id TEXT PRIMARY KEY,
	job_id TEXT NOT NULL,
	name TEXT NOT NULL,
	role TEXT NOT NULL,
	link TEXT NOT NULL,                     -- an address of any kind: email, phone, web
	facts TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE INDEX people_job ON people (job_id);

-- A deleted job is closed and seen by nobody. It gives up its address (`url_key`), so that the same one can be added anew.
ALTER TABLE jobs ADD COLUMN deleted_at INTEGER;
