CREATE TABLE mail_accounts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  email TEXT NOT NULL UNIQUE,
  refresh_token_enc TEXT NOT NULL,
  scopes TEXT NOT NULL DEFAULT '',
  history_id TEXT,
  watch_expiration INTEGER,
  created_at INTEGER NOT NULL DEFAULT (unixepoch())
, status TEXT NOT NULL DEFAULT 'ok', last_error TEXT, provider TEXT NOT NULL DEFAULT 'google', subscription_id TEXT, client_state TEXT, folder_map TEXT, proton_state TEXT, event_id TEXT, imap_config TEXT, imap_state TEXT, at_enc TEXT, at_exp INTEGER, tier TEXT NOT NULL DEFAULT 'liked', refresh_lock INTEGER, catch_all INTEGER NOT NULL DEFAULT 1, bf_done INTEGER NOT NULL DEFAULT 0, bf_fail INTEGER NOT NULL DEFAULT 0, open_prefix TEXT);

CREATE TABLE mail_messages (
  account_id INTEGER NOT NULL REFERENCES mail_accounts(id) ON DELETE CASCADE,
  id TEXT NOT NULL,
  thread_id TEXT NOT NULL,
  internal_date INTEGER NOT NULL,
  subject TEXT, from_addr TEXT, to_addr TEXT, snippet TEXT,
  labels TEXT NOT NULL DEFAULT '[]',
  unread INTEGER NOT NULL DEFAULT 0, tier TEXT, delivery TEXT, stored_at INTEGER,
  PRIMARY KEY (account_id, id)
);

CREATE INDEX mail_messages_thread ON mail_messages(account_id, thread_id, internal_date);

CREATE INDEX mail_messages_date ON mail_messages(account_id, internal_date DESC);

CREATE TABLE mail_proton_pending (          -- proton: login in progress (CAPTCHA / 2FA); deleted when done
  id TEXT PRIMARY KEY,
  payload_enc TEXT NOT NULL,
  created_at INTEGER NOT NULL DEFAULT (unixepoch())
);

CREATE TABLE mail_msg_images (
  account_id INTEGER NOT NULL REFERENCES mail_accounts(id) ON DELETE CASCADE,
  msg_id TEXT NOT NULL,
  url_hash TEXT NOT NULL,         -- sha256(url)
  r2_key TEXT,                    -- NULL = fetch failed / not an image / too big (do not retry)
  mime TEXT,
  PRIMARY KEY (account_id, msg_id, url_hash)
);

CREATE TABLE mail_prefetch_queue (
  account_id INTEGER NOT NULL REFERENCES mail_accounts(id) ON DELETE CASCADE,
  msg_id TEXT NOT NULL,
  tries INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (account_id, msg_id)
);

CREATE TABLE mail_connect_tickets (jti TEXT PRIMARY KEY, exp INTEGER NOT NULL);

CREATE TRIGGER mail_accounts_default_tier AFTER INSERT ON mail_accounts WHEN NEW.tier = 'liked' BEGIN UPDATE mail_accounts SET tier = 'updates' WHERE id = NEW.id; END;

CREATE TABLE mail_aliases (
  account_id INTEGER NOT NULL REFERENCES mail_accounts(id) ON DELETE CASCADE,
  address TEXT NOT NULL,                  -- full lowercase address, e.g. amazon@mydomain.example
  enabled INTEGER NOT NULL DEFAULT 1,     -- 0 = mail is rejected at SMTP time
  tier TEXT,                              -- NULL = the domain account's tier
  note TEXT,
  created_at INTEGER NOT NULL DEFAULT (unixepoch()),
  last_at INTEGER,
  count INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (account_id, address)
);

CREATE TABLE mail_push_log (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, device TEXT, event TEXT NOT NULL, detail TEXT);

CREATE TABLE mail_counters (key TEXT PRIMARY KEY, n INTEGER NOT NULL DEFAULT 0, flag INTEGER NOT NULL DEFAULT 0);

CREATE TABLE mail_outbound (account_id INTEGER NOT NULL, id TEXT NOT NULL, msgid TEXT NOT NULL, PRIMARY KEY (account_id, id));

CREATE INDEX mail_outbound_msgid ON mail_outbound(msgid);

CREATE TABLE mail_delivery (
  account_id INTEGER NOT NULL, id TEXT NOT NULL, recipient TEXT NOT NULL,
  status TEXT NOT NULL, detail TEXT, ts INTEGER NOT NULL,
  PRIMARY KEY (account_id, id, recipient)
);

CREATE TABLE mail_people (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  auth_user_id INTEGER NOT NULL UNIQUE,
  kind TEXT NOT NULL CHECK (kind IN ('member', 'agent')),
  scopes TEXT NOT NULL DEFAULT '[]',          -- JSON: read | seen | organize | send | connect
  accounts TEXT,                              -- JSON account ids, NULL = all
  perspective TEXT NOT NULL DEFAULT 'agent',  -- 'agent' = own unread state; 'human' = shares the real read state
  created_at INTEGER NOT NULL                 -- ms; also the agent-unread baseline
);

CREATE TABLE mail_person_seen (
  person_id INTEGER NOT NULL,
  account_id INTEGER NOT NULL,
  msg_id TEXT NOT NULL,
  PRIMARY KEY (person_id, account_id, msg_id)
);

CREATE VIRTUAL TABLE mail_msg_fts USING fts5(subject, from_addr, to_addr, snippet, tokenize='unicode61 remove_diacritics 2');

CREATE TRIGGER mail_msg_fts_ai AFTER INSERT ON mail_messages BEGIN
  INSERT INTO mail_msg_fts(rowid,subject,from_addr,to_addr,snippet) VALUES (new.rowid,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.subject,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.from_addr,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.to_addr,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.snippet,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END);
END;

CREATE TRIGGER mail_msg_fts_ad AFTER DELETE ON mail_messages BEGIN
  DELETE FROM mail_msg_fts WHERE rowid=old.rowid;
END;

CREATE TRIGGER mail_msg_fts_au AFTER UPDATE OF subject, from_addr, to_addr, snippet ON mail_messages BEGIN
  DELETE FROM mail_msg_fts WHERE rowid=old.rowid;
  INSERT INTO mail_msg_fts(rowid,subject,from_addr,to_addr,snippet) VALUES (new.rowid,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.subject,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.from_addr,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.to_addr,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(COALESCE(new.snippet,''),char(1570),char(1575)),char(1571),char(1575)),char(1572),char(1608)),char(1573),char(1575)),char(1577),char(1607)),char(1603),char(1705)),char(1609),char(1740)),char(1610),char(1740)),char(1649),char(1575)),char(1776),char(48)),char(1777),char(49)),char(1778),char(50)),char(1779),char(51)),char(1780),char(52)),char(1781),char(53)),char(1782),char(54)),char(1783),char(55)),char(1784),char(56)),char(1785),char(57)),char(1632),char(48)),char(1633),char(49)),char(1634),char(50)),char(1635),char(51)),char(1636),char(52)),char(1637),char(53)),char(1638),char(54)),char(1639),char(55)),char(1640),char(56)),char(1641),char(57)),char(1600),''),char(8204),''),char(8205),''),char(8203),''),char(65279),''),char(1611),''),char(1612),''),char(1613),''),char(1614),''),char(1615),''),char(1616),''),char(1617),''),char(1618),''),char(1619),''),char(1620),''),char(1621),''),char(1622),''),char(1623),''),char(1624),''),char(1625),''),char(1626),''),char(1627),''),char(1628),''),char(1629),''),char(1630),''),char(1631),''),char(1648),'') END);
END;

CREATE TABLE mail_devices (
  session_id TEXT PRIMARY KEY,
  auth_user_id INTEGER NOT NULL,          -- Coco Auth user id
  transport TEXT NOT NULL,                -- 'fcm' | 'socket' | 'none'
  token TEXT,                             -- fcm: the phone's registration token
  preview INTEGER NOT NULL DEFAULT 1,
  created_at INTEGER NOT NULL,
  last_seen INTEGER NOT NULL              -- the session last called the API (kept to the hour)
);

CREATE UNIQUE INDEX mail_devices_token ON mail_devices(token) WHERE token IS NOT NULL;

CREATE TABLE mail_pushed (
  session_id TEXT NOT NULL REFERENCES mail_devices(session_id) ON DELETE CASCADE,
  account_id INTEGER NOT NULL,
  msg_id TEXT NOT NULL,
  at INTEGER NOT NULL,
  PRIMARY KEY (session_id, account_id, msg_id)
) WITHOUT ROWID;

CREATE INDEX mail_messages_stored ON mail_messages(stored_at);

CREATE TRIGGER mail_messages_stored_kept AFTER INSERT ON mail_messages BEGIN
  UPDATE mail_messages SET stored_at = MAX(
    CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER),
    COALESCE((SELECT MAX(stored_at) FROM mail_messages), 0) + 1
  ) WHERE account_id = new.account_id AND id = new.id;
END;

CREATE INDEX mail_messages_recent ON mail_messages(internal_date DESC);

CREATE INDEX mail_messages_unread ON mail_messages(internal_date DESC) WHERE unread=1;

CREATE TABLE mail_unread_counts (
  account_id INTEGER NOT NULL REFERENCES mail_accounts(id) ON DELETE CASCADE,
  tier TEXT NOT NULL,
  inbox INTEGER NOT NULL DEFAULT 0,
  starred INTEGER NOT NULL DEFAULT 0,
  anywhere INTEGER NOT NULL DEFAULT 0,   -- all but spam and trash
  PRIMARY KEY (account_id, tier)
) WITHOUT ROWID;

CREATE TRIGGER mail_unread_counts_ai AFTER INSERT ON mail_messages WHEN new.unread=1 BEGIN
  INSERT INTO mail_unread_counts (account_id, tier, inbox, starred, anywhere)
    VALUES (new.account_id, COALESCE(new.tier,''), new.labels LIKE '%"INBOX"%', new.labels LIKE '%"STARRED"%', new.labels NOT LIKE '%"SPAM"%' AND new.labels NOT LIKE '%"TRASH"%')
    ON CONFLICT(account_id, tier) DO UPDATE SET inbox=inbox+excluded.inbox, starred=starred+excluded.starred, anywhere=anywhere+excluded.anywhere;
END;

CREATE TRIGGER mail_unread_counts_ad AFTER DELETE ON mail_messages WHEN old.unread=1 BEGIN
  UPDATE mail_unread_counts SET inbox=inbox-(old.labels LIKE '%"INBOX"%'), starred=starred-(old.labels LIKE '%"STARRED"%'), anywhere=anywhere-(old.labels NOT LIKE '%"SPAM"%' AND old.labels NOT LIKE '%"TRASH"%')
    WHERE account_id=old.account_id AND tier=COALESCE(old.tier,'');
END;

CREATE TRIGGER mail_unread_counts_au AFTER UPDATE OF unread, labels, tier ON mail_messages
  WHEN (old.unread=1 OR new.unread=1) AND (old.unread<>new.unread OR old.labels<>new.labels OR old.tier IS NOT new.tier) BEGIN
  UPDATE mail_unread_counts SET inbox=inbox-(old.labels LIKE '%"INBOX"%'), starred=starred-(old.labels LIKE '%"STARRED"%'), anywhere=anywhere-(old.labels NOT LIKE '%"SPAM"%' AND old.labels NOT LIKE '%"TRASH"%')
    WHERE old.unread=1 AND account_id=old.account_id AND tier=COALESCE(old.tier,'');
  INSERT INTO mail_unread_counts (account_id, tier, inbox, starred, anywhere)
    SELECT new.account_id, COALESCE(new.tier,''), new.labels LIKE '%"INBOX"%', new.labels LIKE '%"STARRED"%', new.labels NOT LIKE '%"SPAM"%' AND new.labels NOT LIKE '%"TRASH"%' WHERE new.unread=1
    ON CONFLICT(account_id, tier) DO UPDATE SET inbox=inbox+excluded.inbox, starred=starred+excluded.starred, anywhere=anywhere+excluded.anywhere;
END;

CREATE TABLE mail_drafts (
  id TEXT PRIMARY KEY,                    -- made by the client, so that repeating a request changes nothing
  user_id INTEGER NOT NULL,               -- Coco Auth user id
  rev INTEGER NOT NULL DEFAULT 1,         -- goes up with every saved change
  state TEXT NOT NULL DEFAULT 'draft',    -- 'draft' | 'queued' (goes at send_at) | 'sending' | 'sent' | 'discarded'
  content TEXT,                           -- encrypted JSON; none once sent or discarded
  send_at INTEGER,                        -- queued: when it goes; sending: when that began
  error TEXT,                             -- why the last attempt to send it failed
  updated_at INTEGER NOT NULL
);

CREATE INDEX mail_drafts_user ON mail_drafts(user_id, updated_at DESC);

CREATE INDEX mail_drafts_due ON mail_drafts(send_at) WHERE state IN ('queued','sending');
