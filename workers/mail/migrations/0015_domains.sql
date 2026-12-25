-- Own domains (receive-only for now): one account per domain, many aliases inside it.
ALTER TABLE accounts ADD COLUMN catch_all INTEGER NOT NULL DEFAULT 1;   -- domain accounts: 1 = any address creates its alias on first mail
CREATE TABLE aliases (
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  address TEXT NOT NULL,                  -- full lowercase address, e.g. amazon@mydomain.example
  enabled INTEGER NOT NULL DEFAULT 1,     -- 0 = mail is rejected at SMTP time
  tier TEXT,                              -- NULL = the domain account's tier
  note TEXT,
  created_at INTEGER NOT NULL DEFAULT (unixepoch()),
  last_at INTEGER,
  count INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (account_id, address)
);
