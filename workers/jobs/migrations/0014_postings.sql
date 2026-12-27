-- The texts of ads live in the database: a server without R2 has them too. NULL: this one is still in R2, from before;
-- the worker fetches it from there (src/jobs/posting.ts). Undo may bring a text back that no job has any more.
CREATE TABLE postings (
	hash TEXT PRIMARY KEY,                  -- SHA-256 of the text: the same text is there once, and a text never changes
	text TEXT
);
CREATE INDEX postings_in_r2 ON postings (hash) WHERE text IS NULL;

INSERT INTO postings (hash)
SELECT posting_hash FROM jobs WHERE posting_hash IS NOT NULL
UNION SELECT before ->> '$.posting' FROM activity WHERE target_type = 'job' AND before ->> '$.posting' IS NOT NULL
UNION SELECT after ->> '$.posting' FROM activity WHERE target_type = 'job' AND after ->> '$.posting' IS NOT NULL;
