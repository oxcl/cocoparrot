-- Coco does the work itself (src/work/engine.ts), when the owner wants that. On for whoever had an assistant do it.
ALTER TABLE settings ADD COLUMN coco_works INTEGER NOT NULL DEFAULT 0;
ALTER TABLE settings ADD COLUMN rests_until INTEGER;                -- the AI couldn't be asked: not before then again
ALTER TABLE settings ADD COLUMN rests_why TEXT NOT NULL DEFAULT ''; -- ai_used_up, ai_off or ai_unavailable
UPDATE settings SET coco_works = 1 WHERE EXISTS (SELECT 1 FROM agents WHERE revoked_at IS NULL AND EXISTS (SELECT 1 FROM json_each(agents.rights) WHERE value = 'work'));
ALTER TABLE settings ADD COLUMN told_at INTEGER;                    -- when the owner was last told of a new application (src/push.ts)
