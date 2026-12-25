-- One agent does all the work and asks for what is next (src/work/claims.ts), so there are three rights left: search, work, manage.
UPDATE agents SET rights = '[' || rtrim(
	iif(rights LIKE '%"jobs"%', '"search",', '') ||
	iif(rights LIKE '%"judge"%' OR rights LIKE '%"research"%' OR rights LIKE '%"write"%', '"work",', '') ||
	iif(rights LIKE '%"manage"%', '"manage",', ''), ',') || ']';
-- Coco doesn't write by itself any more.
UPDATE work SET status = 'waiting', agent_id = NULL, claim = NULL, expires_at = NULL WHERE status = 'claimed' AND agent_id = 'coco';
DROP TABLE writer;
