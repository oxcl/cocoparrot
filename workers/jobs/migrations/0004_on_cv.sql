-- One question per entry instead of three audiences: may it be on a CV? Agents read the whole profile.
ALTER TABLE entries ADD COLUMN on_cv INTEGER NOT NULL DEFAULT 1;
UPDATE entries SET on_cv = visibility = 'cv';
ALTER TABLE entries DROP COLUMN visibility;
