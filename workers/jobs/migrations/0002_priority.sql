-- How much a job is worth the owner's time next to the others: 1 (last) to 5 (first), set by Judge. NULL = nobody said.
ALTER TABLE jobs ADD COLUMN priority INTEGER CHECK (priority BETWEEN 1 AND 5);
