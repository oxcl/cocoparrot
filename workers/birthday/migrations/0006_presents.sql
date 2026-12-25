-- What the user plans to give someone: a JSON list of texts.
ALTER TABLE people ADD COLUMN presents TEXT NOT NULL DEFAULT '[]';
