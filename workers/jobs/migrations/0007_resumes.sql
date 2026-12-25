-- Resumes: each a selection from the profile. The general one is always there; the owner's website is made of it and of
-- those with a path.
CREATE TABLE resumes (
	id TEXT PRIMARY KEY,
	general INTEGER NOT NULL DEFAULT 0,
	name TEXT NOT NULL,
	path TEXT NOT NULL DEFAULT '',          -- its page on the website, "/" for the general one, '' for none
	headline TEXT NOT NULL DEFAULT '',
	intro_id TEXT,
	sections TEXT NOT NULL,                 -- JSON, their names in order
	entries TEXT NOT NULL DEFAULT '[]',     -- JSON [{id, title?, bullets: [bullet id], coursework?: [name]}]
	skill_groups TEXT NOT NULL DEFAULT '[]', -- JSON [{id, name?, items: [skill id]}]
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE UNIQUE INDEX resumes_general ON resumes (general) WHERE general = 1;
INSERT INTO resumes (id, general, name, path, sections, created_at, updated_at)
VALUES ('00000000-0000-4000-8000-000000000001', 1, 'General', '/', '["intro","experience","projects","volunteering","education","writing","skills","languages"]', 0, 0);

-- The CV of a job is such a selection too.
ALTER TABLE cvs ADD COLUMN headline TEXT NOT NULL DEFAULT '';
ALTER TABLE cvs ADD COLUMN sections TEXT NOT NULL DEFAULT '["intro","experience","projects","volunteering","education","writing","skills","languages"]';
ALTER TABLE cvs ADD COLUMN skill_groups TEXT NOT NULL DEFAULT '[]';

-- What the owner can do, in groups: JSON [{id, name, items: [{id, name, icon?}]}].
ALTER TABLE basics ADD COLUMN skill_groups TEXT NOT NULL DEFAULT '[]';

-- Education says when with a month, or with a year where that is all that is known; in the history too.
UPDATE entries SET data = json_remove(json_set(data, '$.start', CAST(data ->> '$.startYear' AS TEXT)), '$.startYear') WHERE json_type(data, '$.startYear') IS NOT NULL;
UPDATE entries SET data = json_remove(json_set(data, '$.end', CAST(data ->> '$.endYear' AS TEXT)), '$.endYear') WHERE json_type(data, '$.endYear') IS NOT NULL;
UPDATE activity SET before = json_remove(json_set(before, '$.start', CAST(before ->> '$.startYear' AS TEXT)), '$.startYear') WHERE target_type = 'entry' AND json_type(before, '$.startYear') IS NOT NULL;
UPDATE activity SET before = json_remove(json_set(before, '$.end', CAST(before ->> '$.endYear' AS TEXT)), '$.endYear') WHERE target_type = 'entry' AND json_type(before, '$.endYear') IS NOT NULL;
UPDATE activity SET after = json_remove(json_set(after, '$.start', CAST(after ->> '$.startYear' AS TEXT)), '$.startYear') WHERE target_type = 'entry' AND json_type(after, '$.startYear') IS NOT NULL;
UPDATE activity SET after = json_remove(json_set(after, '$.end', CAST(after ->> '$.endYear' AS TEXT)), '$.endYear') WHERE target_type = 'entry' AND json_type(after, '$.endYear') IS NOT NULL;
