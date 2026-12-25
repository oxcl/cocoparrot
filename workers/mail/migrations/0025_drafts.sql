-- What people write, from the first word until it is sent (src/drafts.ts): each their own, on every device they use.
CREATE TABLE drafts (
  id TEXT PRIMARY KEY,                    -- made by the client, so that repeating a request changes nothing
  user_id INTEGER NOT NULL,               -- Coco Auth user id
  rev INTEGER NOT NULL DEFAULT 1,         -- goes up with every saved change
  state TEXT NOT NULL DEFAULT 'draft',    -- 'draft' | 'queued' (goes at send_at) | 'sending' | 'sent' | 'discarded'
  content TEXT,                           -- encrypted JSON; none once sent or discarded
  send_at INTEGER,                        -- queued: when it goes; sending: when that began
  error TEXT,                             -- why the last attempt to send it failed
  updated_at INTEGER NOT NULL
);
CREATE INDEX idx_drafts_user ON drafts(user_id, updated_at DESC);
CREATE INDEX idx_drafts_due ON drafts(send_at) WHERE state IN ('queued','sending');
