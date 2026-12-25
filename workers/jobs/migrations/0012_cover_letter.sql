-- The cover letter that goes with a CV, by an agent; '' for none. Its sources are material ids, as those of an answer.
ALTER TABLE cvs ADD COLUMN letter TEXT NOT NULL DEFAULT '';
ALTER TABLE cvs ADD COLUMN letter_sources TEXT NOT NULL DEFAULT '[]';
