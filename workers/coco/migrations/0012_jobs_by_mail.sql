-- An application that goes out by mail: { to, subject } as JSON, NULL when it doesn't. The letter is the text of the mail
-- then. docs/jobs/API.md "By mail".
ALTER TABLE jobs_cvs ADD COLUMN mail TEXT;
