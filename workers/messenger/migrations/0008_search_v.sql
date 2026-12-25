-- Every message row is written with its folded search text (production re-uploaded everything after 0007), so the
-- "not normalized yet" marker and its backfill go.
DROP INDEX messages_search_pending;
ALTER TABLE messages DROP COLUMN search_v;
