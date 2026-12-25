-- Storage accounting (bytes written to R2) so we can warn before it gets silly.
CREATE TABLE counters (key TEXT PRIMARY KEY, n INTEGER NOT NULL DEFAULT 0, flag INTEGER NOT NULL DEFAULT 0);
