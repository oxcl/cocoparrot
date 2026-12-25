-- What the owner calls a search. Empty: it is called by what it looks for.
ALTER TABLE searches ADD COLUMN title TEXT NOT NULL DEFAULT '';
