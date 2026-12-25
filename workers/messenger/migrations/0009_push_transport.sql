-- How each phone gets its pushes: 'fcm' (push_token = its Firebase token), 'socket' (its own connection, held by the
-- PushHub object of that device) or 'none'. docs/messenger/API.md §5
ALTER TABLE devices RENAME COLUMN fcm_token TO push_token;
ALTER TABLE devices ADD COLUMN push_transport TEXT NOT NULL DEFAULT 'none';
UPDATE devices SET push_transport = 'fcm' WHERE push_token IS NOT NULL;
