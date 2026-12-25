ALTER TABLE accounts ADD COLUMN imap_config TEXT;  -- imap: AES-GCM encrypted JSON {host,port,security,user,pass,smtp:{...},appendSent}
ALTER TABLE accounts ADD COLUMN imap_state TEXT;   -- imap: plain JSON per-folder sync cursors {folders:{LABEL:{name,uv,uidnext,messages,unseen}}, lastOther, lastReconcile}
