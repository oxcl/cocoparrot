-- The trash is emptied after 30 days now (core.ts emptyTrash), counted from updated_at. What is in it already gets its 30 days from here.
UPDATE messages SET updated_at = CAST(strftime('%s', 'now') AS INTEGER) * 1000 WHERE deleted = 1;
