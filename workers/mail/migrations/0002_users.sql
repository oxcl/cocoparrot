CREATE TABLE users (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  username TEXT NOT NULL UNIQUE,
  pw_hash TEXT NOT NULL,
  salt TEXT NOT NULL,
  created_at INTEGER NOT NULL DEFAULT (unixepoch())
);
CREATE TABLE login_attempts (ip TEXT NOT NULL, ts INTEGER NOT NULL DEFAULT (unixepoch()));
CREATE INDEX idx_login_attempts ON login_attempts(ip, ts);
