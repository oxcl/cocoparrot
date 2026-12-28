-- What is looked for every minute or for every job in a list, so that finding nothing reads nothing (docs/jobs/API.md, "Reads").
CREATE INDEX notes_unheard ON notes (created_at, id) WHERE agent_id IS NULL AND heard_at IS NULL AND deleted_at IS NULL;
CREATE INDEX activity_interviews ON activity (job_id) WHERE target_type = 'job' AND undone_at IS NULL AND after ->> '$.status' IN ('interview', 'offer');
-- The newest row of `activity` when the website last had everything.
ALTER TABLE website_hook ADD COLUMN current_as_of INTEGER;
