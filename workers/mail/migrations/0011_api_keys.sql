-- Agent / device API keys: each has its own permissions and (for agents) its own idea of "unread".
CREATE TABLE api_keys (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL,
  key_hash TEXT NOT NULL UNIQUE,          -- sha256 of the key; the key itself is shown once and never stored
  scopes TEXT NOT NULL,                   -- JSON array: read | seen | organize | send
  accounts TEXT,                          -- JSON array of account ids, NULL = all accounts
  perspective TEXT NOT NULL DEFAULT 'agent', -- 'agent' = own unread state; 'human' = shares the real (provider) read state
  created_at INTEGER NOT NULL,            -- ms
  last_used INTEGER,
  revoked_at INTEGER
);
-- Per-agent "seen" marks. An agent's unread = arrived after the key was created AND no row here.
CREATE TABLE agent_seen (
  key_id INTEGER NOT NULL,
  account_id INTEGER NOT NULL,
  msg_id TEXT NOT NULL,
  PRIMARY KEY (key_id, account_id, msg_id)
);
