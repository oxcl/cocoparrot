-- Search: each message keeps a normalized copy of its text (lowercase, no accents, Persian/Arabic letter variants
-- unified, digits ASCII) plus its sender, so one LIKE per search term finds it whatever the spelling variant.
-- search_v = 0 marks rows the Worker hasn't normalized yet (it backfills them on the next search).
ALTER TABLE messages ADD COLUMN search TEXT NOT NULL DEFAULT '';
ALTER TABLE messages ADD COLUMN search_v INTEGER NOT NULL DEFAULT 0;
CREATE INDEX messages_search_pending ON messages (search_v) WHERE search_v = 0;
CREATE INDEX messages_by_date_id ON messages (date, device_id, local_id);
