-- Translation cache, shared by every user and product (keyed only by content): sha256(normalized text + "\n" + target).
CREATE TABLE translations (
  key TEXT PRIMARY KEY,
  target TEXT NOT NULL,
  text TEXT NOT NULL,        -- the translation
  source_lang TEXT NOT NULL, -- detected source language (lowercase primary code)
  model TEXT NOT NULL,       -- provider model that produced it
  created_at INTEGER NOT NULL,
  hits INTEGER NOT NULL DEFAULT 0
);

-- Per-user daily budget of translated (cache-miss) characters. day = UTC date "YYYY-MM-DD".
CREATE TABLE usage (
  user_id INTEGER NOT NULL,
  day TEXT NOT NULL,
  chars INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (user_id, day)
);
