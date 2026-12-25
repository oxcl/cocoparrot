-- Idempotent sends (a client retrying a send gets the same outbox item) and re-handing items a phone claimed but
-- never confirmed.
ALTER TABLE outbox ADD COLUMN client_id TEXT;
ALTER TABLE outbox ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0;
CREATE UNIQUE INDEX outbox_client ON outbox (user_id, client_id) WHERE client_id IS NOT NULL;
