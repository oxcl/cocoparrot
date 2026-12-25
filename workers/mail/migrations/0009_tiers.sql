ALTER TABLE accounts ADD COLUMN tier TEXT NOT NULL DEFAULT 'liked';  -- people | paid | liked | meh | disposable  (the rigid rule: the address decides)
ALTER TABLE messages ADD COLUMN tier TEXT;                            -- NULL = inherit the account's tier; set when a message is moved by hand (or later, by the agent)
CREATE INDEX idx_messages_tier ON messages(account_id, tier);
