-- Drafts another SMS app left on a phone (type 3, often without an address) are not messages.
DELETE FROM messages WHERE type = 3;
