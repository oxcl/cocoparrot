-- What the owner writes on a job is said to Coco, who acts on it and answers (src/jobs/talk.ts). NULL: not heard yet.
ALTER TABLE notes ADD COLUMN heard_at INTEGER;
UPDATE notes SET heard_at = unixepoch() * 1000;

-- The owner's photo: '' or the hash its file in R2 is named by (src/profile/photo.ts), and which CVs have it.
ALTER TABLE basics ADD COLUMN photo TEXT NOT NULL DEFAULT '';
ALTER TABLE cvs ADD COLUMN photo INTEGER NOT NULL DEFAULT 0;
