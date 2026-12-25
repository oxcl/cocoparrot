-- People (not the owner) who log in with a username + password and get limited access. Same permission model as API keys.
CREATE TABLE members (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  username TEXT NOT NULL UNIQUE,
  pw_hash TEXT NOT NULL,
  salt TEXT NOT NULL,
  scopes TEXT NOT NULL,                      -- JSON: read | seen | organize | send
  accounts TEXT,                             -- JSON account ids, NULL = all
  perspective TEXT NOT NULL DEFAULT 'agent', -- 'agent' = own unread state (default for other people); 'human' = shares the owner's real read state
  created_at INTEGER NOT NULL,
  last_login INTEGER,
  disabled_at INTEGER
);
