-- What Coco's writer (src/work/writer.ts) remembers from minute to minute. One row.
CREATE TABLE writer (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	failures INTEGER NOT NULL DEFAULT 0,    -- times in a row that the AI couldn't be reached
	paused_until INTEGER NOT NULL DEFAULT 0, -- it isn't tried before
	idle_as_of INTEGER                      -- the activity up to which there is nothing to write
);
INSERT INTO writer (id) VALUES (1);
