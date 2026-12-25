ALTER TABLE accounts ADD COLUMN status TEXT NOT NULL DEFAULT 'ok';   -- 'ok' | 'needs_reconnect'
ALTER TABLE accounts ADD COLUMN last_error TEXT;
