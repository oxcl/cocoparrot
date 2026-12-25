-- Every change is announced at once and every open screen then asks again, so that asking must cost next to nothing
-- however much mail there is.

-- The lists that go across accounts, newest first: read from the top until the page is full.
CREATE INDEX idx_messages_recent ON messages(internal_date DESC);
CREATE INDEX idx_messages_unread ON messages(internal_date DESC) WHERE unread=1;
DROP INDEX idx_messages_tier; -- nothing asked for it

-- Unread mail as people see it (messages.unread; agents have person_seen), counted by the triggers below whatever writes
-- the message. tier '' = the account's own.
CREATE TABLE unread_counts (
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  tier TEXT NOT NULL,
  inbox INTEGER NOT NULL DEFAULT 0,
  starred INTEGER NOT NULL DEFAULT 0,
  anywhere INTEGER NOT NULL DEFAULT 0,   -- all but spam and trash
  PRIMARY KEY (account_id, tier)
) WITHOUT ROWID;

INSERT INTO unread_counts (account_id, tier, inbox, starred, anywhere)
  SELECT account_id, COALESCE(tier,''), SUM(labels LIKE '%"INBOX"%'), SUM(labels LIKE '%"STARRED"%'), SUM(labels NOT LIKE '%"SPAM"%' AND labels NOT LIKE '%"TRASH"%')
  FROM messages WHERE unread=1 GROUP BY 1, 2;

CREATE TRIGGER unread_counts_ai AFTER INSERT ON messages WHEN new.unread=1 BEGIN
  INSERT INTO unread_counts (account_id, tier, inbox, starred, anywhere)
    VALUES (new.account_id, COALESCE(new.tier,''), new.labels LIKE '%"INBOX"%', new.labels LIKE '%"STARRED"%', new.labels NOT LIKE '%"SPAM"%' AND new.labels NOT LIKE '%"TRASH"%')
    ON CONFLICT(account_id, tier) DO UPDATE SET inbox=inbox+excluded.inbox, starred=starred+excluded.starred, anywhere=anywhere+excluded.anywhere;
END;
CREATE TRIGGER unread_counts_ad AFTER DELETE ON messages WHEN old.unread=1 BEGIN
  UPDATE unread_counts SET inbox=inbox-(old.labels LIKE '%"INBOX"%'), starred=starred-(old.labels LIKE '%"STARRED"%'), anywhere=anywhere-(old.labels NOT LIKE '%"SPAM"%' AND old.labels NOT LIKE '%"TRASH"%')
    WHERE account_id=old.account_id AND tier=COALESCE(old.tier,'');
END;
CREATE TRIGGER unread_counts_au AFTER UPDATE OF unread, labels, tier ON messages
  WHEN (old.unread=1 OR new.unread=1) AND (old.unread<>new.unread OR old.labels<>new.labels OR old.tier IS NOT new.tier) BEGIN
  UPDATE unread_counts SET inbox=inbox-(old.labels LIKE '%"INBOX"%'), starred=starred-(old.labels LIKE '%"STARRED"%'), anywhere=anywhere-(old.labels NOT LIKE '%"SPAM"%' AND old.labels NOT LIKE '%"TRASH"%')
    WHERE old.unread=1 AND account_id=old.account_id AND tier=COALESCE(old.tier,'');
  INSERT INTO unread_counts (account_id, tier, inbox, starred, anywhere)
    SELECT new.account_id, COALESCE(new.tier,''), new.labels LIKE '%"INBOX"%', new.labels LIKE '%"STARRED"%', new.labels NOT LIKE '%"SPAM"%' AND new.labels NOT LIKE '%"TRASH"%' WHERE new.unread=1
    ON CONFLICT(account_id, tier) DO UPDATE SET inbox=inbox+excluded.inbox, starred=starred+excluded.starred, anywhere=anywhere+excluded.anywhere;
END;
