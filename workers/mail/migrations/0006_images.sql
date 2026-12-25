-- Remote images found in received mail are fetched once, at delivery, into R2 (content-addressed); the client only ever talks to us.
CREATE TABLE msg_images (
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  msg_id TEXT NOT NULL,
  url_hash TEXT NOT NULL,         -- sha256(url)
  r2_key TEXT,                    -- NULL = fetch failed / not an image / too big (do not retry)
  mime TEXT,
  PRIMARY KEY (account_id, msg_id, url_hash)
);
CREATE TABLE prefetch_queue (
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  msg_id TEXT NOT NULL,
  tries INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (account_id, msg_id)
);
