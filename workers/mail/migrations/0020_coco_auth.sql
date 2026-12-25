-- Sign-in moves to Coco Auth (docs/ARCHITECTURE.md §4). Mail keeps only what each person may do; passwords, sessions,
-- API keys and login throttling are Coco Auth's. The owner needs no row: the Coco Auth owner may do everything.

-- One row per Coco Auth user (person or agent) other than the owner that uses mail, created on their first request or
-- when the owner grants them something.
CREATE TABLE people (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  auth_user_id INTEGER NOT NULL UNIQUE,
  kind TEXT NOT NULL CHECK (kind IN ('member', 'agent')),
  scopes TEXT NOT NULL DEFAULT '[]',          -- JSON: read | seen | organize | send | connect
  accounts TEXT,                              -- JSON account ids, NULL = all
  perspective TEXT NOT NULL DEFAULT 'agent',  -- 'agent' = own unread state; 'human' = shares the real read state
  created_at INTEGER NOT NULL                 -- ms; also the agent-unread baseline
);

-- Agent-perspective "seen" marks, per person.
CREATE TABLE person_seen (
  person_id INTEGER NOT NULL,
  account_id INTEGER NOT NULL,
  msg_id TEXT NOT NULL,
  PRIMARY KEY (person_id, account_id, msg_id)
);

-- Push devices belong to the Coco Auth user that registered them, through a session (the app) or an API key. Devices
-- registered by the old logins belong to nobody: the app registers its token again after signing in.
DROP TABLE devices;
CREATE TABLE devices (
  token TEXT PRIMARY KEY,
  auth_user_id INTEGER NOT NULL,
  session_id TEXT,
  key_id INTEGER,
  platform TEXT NOT NULL DEFAULT 'android',
  preview INTEGER NOT NULL DEFAULT 1,   -- 1 = include sender + subject in the push payload
  created_at INTEGER NOT NULL,
  last_seen INTEGER
);
CREATE INDEX idx_devices_auth_user ON devices(auth_user_id);
CREATE INDEX idx_devices_session ON devices(session_id);

-- The old logins: the owner's password (users), members, API keys with their seen marks, and login throttling.
DROP TABLE users;
DROP TABLE members;
DROP TABLE api_keys;
DROP TABLE agent_seen;
DROP TABLE login_attempts;
