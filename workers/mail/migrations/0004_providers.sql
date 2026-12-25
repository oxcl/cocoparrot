ALTER TABLE accounts ADD COLUMN provider TEXT NOT NULL DEFAULT 'google';   -- 'google' | 'microsoft'
ALTER TABLE accounts ADD COLUMN subscription_id TEXT;                      -- microsoft: Graph change-notification subscription
ALTER TABLE accounts ADD COLUMN client_state TEXT;                         -- microsoft: secret echoed back in every notification
ALTER TABLE accounts ADD COLUMN folder_map TEXT;                           -- microsoft: JSON {folderId: LABEL}
