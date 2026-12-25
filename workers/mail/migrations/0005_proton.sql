ALTER TABLE accounts ADD COLUMN proton_state TEXT;   -- proton: AES-GCM encrypted JSON {uid,at,rt,pass,keys[]}
ALTER TABLE accounts ADD COLUMN event_id TEXT;       -- proton: last processed event id (events API = change feed)
CREATE TABLE IF NOT EXISTS proton_pending (          -- proton: login in progress (CAPTCHA / 2FA); deleted when done
  id TEXT PRIMARY KEY,
  payload_enc TEXT NOT NULL,
  created_at INTEGER NOT NULL DEFAULT (unixepoch())
);
