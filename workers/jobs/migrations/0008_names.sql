-- Every application, and every resume but the general one, has a name of its own: the address and the page on the website
-- that its CV shows (src/cv/names.ts). A row is never deleted, so a name never comes to mean something else.
CREATE TABLE names (
	name TEXT PRIMARY KEY,
	job_id TEXT UNIQUE,
	resume_id TEXT UNIQUE,
	CHECK ((job_id IS NULL) <> (resume_id IS NULL))
);
INSERT INTO names (name, resume_id)
SELECT 'jh-' || (SELECT value FROM json_each('["desk","hello","studio","letters","direct","corner","notes","garden"]') WHERE key = n), id
FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY created_at, id) - 1 AS n FROM resumes WHERE general = 0 AND deleted_at IS NULL) WHERE n < 8;

-- The owner's domain for those addresses; '' while there is none, then the email of the basics stands everywhere.
ALTER TABLE settings ADD COLUMN mail_domain TEXT NOT NULL DEFAULT '';
