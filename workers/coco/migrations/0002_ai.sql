CREATE TABLE ai_translations (
  key TEXT PRIMARY KEY,
  target TEXT NOT NULL,
  text TEXT NOT NULL,        -- the translation
  source_lang TEXT NOT NULL, -- detected source language (lowercase primary code)
  model TEXT NOT NULL,       -- provider model that produced it
  created_at INTEGER NOT NULL,
  hits INTEGER NOT NULL DEFAULT 0
);
