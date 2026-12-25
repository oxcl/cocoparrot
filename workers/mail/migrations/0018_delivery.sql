-- Delivery status for mail sent from domain accounts (Cloudflare Email Sending events -> queue -> here)
ALTER TABLE messages ADD COLUMN delivery TEXT;   -- NULL (not tracked) | sent | delivered | deferred | bounced | failed | rejected | complained
CREATE TABLE outbound (account_id INTEGER NOT NULL, id TEXT NOT NULL, msgid TEXT NOT NULL, PRIMARY KEY (account_id, id));
CREATE INDEX idx_outbound_msgid ON outbound(msgid);
CREATE TABLE delivery (
  account_id INTEGER NOT NULL, id TEXT NOT NULL, recipient TEXT NOT NULL,
  status TEXT NOT NULL, detail TEXT, ts INTEGER NOT NULL,
  PRIMARY KEY (account_id, id, recipient)
);
