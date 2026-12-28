-- Who wrote a message of a group (an MMS to several people); NULL where the conversation is with one person.
ALTER TABLE messages ADD COLUMN sender TEXT;
