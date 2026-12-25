-- Full-text index over subject/from/to/snippet (Proton rows are encrypted at rest ("enc:"): left out of the index, searched by decrypt-scan instead)
CREATE VIRTUAL TABLE msg_fts USING fts5(subject, from_addr, to_addr, snippet, tokenize='unicode61 remove_diacritics 2');
INSERT INTO msg_fts(rowid,subject,from_addr,to_addr,snippet)
  SELECT rowid, CASE WHEN subject LIKE 'enc:%' THEN '' ELSE COALESCE(subject,'') END, CASE WHEN from_addr LIKE 'enc:%' THEN '' ELSE COALESCE(from_addr,'') END,
         CASE WHEN to_addr LIKE 'enc:%' THEN '' ELSE COALESCE(to_addr,'') END, CASE WHEN subject LIKE 'enc:%' THEN '' ELSE COALESCE(snippet,'') END FROM messages;
CREATE TRIGGER msg_fts_ai AFTER INSERT ON messages BEGIN
  INSERT INTO msg_fts(rowid,subject,from_addr,to_addr,snippet) VALUES (new.rowid,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE COALESCE(new.subject,'') END, CASE WHEN new.from_addr LIKE 'enc:%' THEN '' ELSE COALESCE(new.from_addr,'') END,
    CASE WHEN new.to_addr LIKE 'enc:%' THEN '' ELSE COALESCE(new.to_addr,'') END, CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE COALESCE(new.snippet,'') END);
END;
CREATE TRIGGER msg_fts_ad AFTER DELETE ON messages BEGIN
  DELETE FROM msg_fts WHERE rowid=old.rowid;
END;
CREATE TRIGGER msg_fts_au AFTER UPDATE OF subject, from_addr, to_addr, snippet ON messages BEGIN
  DELETE FROM msg_fts WHERE rowid=old.rowid;
  INSERT INTO msg_fts(rowid,subject,from_addr,to_addr,snippet) VALUES (new.rowid,
    CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE COALESCE(new.subject,'') END, CASE WHEN new.from_addr LIKE 'enc:%' THEN '' ELSE COALESCE(new.from_addr,'') END,
    CASE WHEN new.to_addr LIKE 'enc:%' THEN '' ELSE COALESCE(new.to_addr,'') END, CASE WHEN new.subject LIKE 'enc:%' THEN '' ELSE COALESCE(new.snippet,'') END);
END;
-- initial load: newest ~1000 inbox messages per account, filled in by the cron
ALTER TABLE accounts ADD COLUMN bf_done INTEGER NOT NULL DEFAULT 0; -- 0 pending, 1 done, 2 gave up
ALTER TABLE accounts ADD COLUMN bf_fail INTEGER NOT NULL DEFAULT 0;
UPDATE accounts SET bf_done=1 WHERE provider='domain';
