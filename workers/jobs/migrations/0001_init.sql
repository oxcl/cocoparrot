-- Coco Jobs. One owner (the Coco Auth owner), so rows carry no user id. docs/jobs/API.md describes what the columns mean.
-- No foreign keys: tables can be rebuilt in place. Times are epoch milliseconds, months are YYYY-MM.

-- One row (id = 1): the owner's basics, the Search instructions, the settings and the open batch of Today.
CREATE TABLE basics (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	name TEXT NOT NULL DEFAULT '',
	email TEXT NOT NULL DEFAULT '',
	phone TEXT NOT NULL DEFAULT '',
	location TEXT NOT NULL DEFAULT '',
	links TEXT NOT NULL DEFAULT '[]',       -- JSON [{label, url}]
	visa TEXT NOT NULL DEFAULT '',
	earliest_start TEXT NOT NULL DEFAULT '',
	intros TEXT NOT NULL DEFAULT '[]'       -- JSON [{id, label, text}], the owner's own text
);
INSERT INTO basics (id) VALUES (1);

CREATE TABLE search (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	instructions TEXT NOT NULL DEFAULT '',
	minimums TEXT NOT NULL DEFAULT '',
	roles TEXT NOT NULL DEFAULT '[]',       -- JSON string lists
	countries TEXT NOT NULL DEFAULT '[]',
	sources TEXT NOT NULL DEFAULT '[]',
	companies TEXT NOT NULL DEFAULT '[]',
	avoid TEXT NOT NULL DEFAULT '[]'
);
INSERT INTO search (id, minimums) VALUES (1, 'Starting minimums for 2027:
- Germany: €48,108.60 a year.
- Netherlands: €4,523 a month (under 30, before holiday pay), and the employer must be an IND recognised sponsor.');

CREATE TABLE settings (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	website_url TEXT NOT NULL DEFAULT '',   -- the homepage CVs link to
	guide_text TEXT NOT NULL DEFAULT '',    -- the owner's own words, added to the agents' guide
	today_batch TEXT NOT NULL DEFAULT '[]'  -- JSON item ids, the five that Today was last filled with, done ones included
);
INSERT INTO settings (id) VALUES (1);

CREATE TABLE languages (
	id TEXT PRIMARY KEY,
	language TEXT NOT NULL,
	level TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	deleted_at INTEGER
);

CREATE TABLE entries (
	id TEXT PRIMARY KEY,
	type TEXT NOT NULL CHECK (type IN ('job', 'volunteer', 'project', 'education', 'writing')),
	visibility TEXT NOT NULL CHECK (visibility IN ('cv', 'forms', 'private')),
	data TEXT NOT NULL,                     -- JSON, the fields of the type
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);

-- What is known about an entry, piece by piece. entry_id NULL = general, about the owner.
CREATE TABLE material (
	id TEXT PRIMARY KEY,
	entry_id TEXT,
	text TEXT NOT NULL,
	added_by TEXT NOT NULL,                 -- 'owner' or the agent's name
	agent_id TEXT,
	source TEXT,                            -- JSON {repository?, commit?, link?}, agents only
	hash TEXT NOT NULL,                     -- of the entry and text as first sent; edits and moves leave it
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE INDEX material_entry ON material (entry_id, created_at);
-- An agent repeating itself adds nothing.
CREATE UNIQUE INDEX material_agent_once ON material (agent_id, hash) WHERE agent_id IS NOT NULL;

CREATE TABLE bullets (
	id TEXT PRIMARY KEY,
	entry_id TEXT NOT NULL,
	text TEXT NOT NULL,
	author TEXT NOT NULL CHECK (author IN ('ai', 'owner')),
	draft TEXT,                             -- the agent's draft the owner rewrote
	draft_job_id TEXT,                      -- the job it was drafted for
	sources TEXT NOT NULL DEFAULT '[]',     -- JSON material ids
	skills TEXT NOT NULL DEFAULT '[]',      -- JSON strings
	angle TEXT NOT NULL DEFAULT '',
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE INDEX bullets_entry ON bullets (entry_id);

CREATE TABLE documents (
	id TEXT PRIMARY KEY,
	entry_id TEXT NOT NULL,
	name TEXT NOT NULL,
	mime TEXT NOT NULL,
	size INTEGER NOT NULL,
	r2_key TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE INDEX documents_entry ON documents (entry_id);

-- An agent: one Coco Auth agent user with one API key. What the key may do here is `rights`.
CREATE TABLE agents (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	auth_user_id INTEGER NOT NULL,
	key_id INTEGER NOT NULL UNIQUE,
	rights TEXT NOT NULL,                   -- JSON subset of jobs, judge, research, write, mail, material, manage
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER,
	quiet_since INTEGER,                    -- set once an update said it went quiet; cleared when it is seen again
	revoked_at INTEGER
);

CREATE TABLE runs (
	id TEXT PRIMARY KEY,
	agent_id TEXT NOT NULL,
	key TEXT NOT NULL,                      -- the agent's own name for the run: opening it twice is one run
	purpose TEXT NOT NULL,
	opened_at INTEGER NOT NULL,
	closed_at INTEGER,
	summary TEXT,                           -- JSON {looked, found, skipped, problems}
	UNIQUE (agent_id, key)
);

CREATE TABLE companies (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	name_key TEXT NOT NULL UNIQUE,
	research TEXT,                          -- JSON {product, stack, news, funding, blog, github, contactsNote}
	researched_at INTEGER,
	researched_by TEXT
);

CREATE TABLE contacts (
	id TEXT PRIMARY KEY,
	company_id TEXT NOT NULL,
	name TEXT NOT NULL,
	role TEXT NOT NULL,
	link TEXT NOT NULL,
	facts TEXT NOT NULL,
	matching TEXT NOT NULL,                 -- the owner's experience that fits this person
	current INTEGER NOT NULL DEFAULT 1      -- 0 = from an older research
);
CREATE INDEX contacts_company ON contacts (company_id);

CREATE TABLE jobs (
	id TEXT PRIMARY KEY,
	url TEXT,
	url_key TEXT UNIQUE,                    -- the URL without tracking parameters; NULL when pasted as text
	company_id TEXT,                        -- NULL, like an empty title and no posting: the owner added a bare link or text, Judge fills it in
	title TEXT NOT NULL,
	location TEXT NOT NULL DEFAULT '',
	source TEXT NOT NULL,
	posting_hash TEXT,                      -- SHA-256 of the posting, which is in R2 under it (postings/<hash>)
	posted_on TEXT,                         -- YYYY-MM-DD
	salary TEXT NOT NULL DEFAULT '',
	language TEXT NOT NULL DEFAULT '',
	visa TEXT NOT NULL DEFAULT '',
	deadline TEXT,                          -- YYYY-MM-DD
	status TEXT NOT NULL CHECK (status IN ('found', 'skipped', 'shortlisted', 'preparing', 'ready', 'submitted', 'interview', 'offer', 'rejected', 'closed')),
	status_reason TEXT NOT NULL DEFAULT '',
	verdict TEXT CHECK (verdict IN ('apply', 'maybe', 'skip')),
	verdict_line TEXT NOT NULL DEFAULT '',
	reasons TEXT NOT NULL DEFAULT '[]',     -- JSON strings
	found_by TEXT NOT NULL,                 -- 'owner' or the agent's name
	agent_id TEXT,
	run_id TEXT,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	submitted_at INTEGER,
	follow_up_at INTEGER                    -- when the Follow up item is due; NULL = no timer
);
CREATE INDEX jobs_status ON jobs (status, created_at);
CREATE INDEX jobs_company ON jobs (company_id);
CREATE INDEX jobs_posting ON jobs (posting_hash) WHERE url_key IS NULL;

CREATE TABLE notes (
	id TEXT PRIMARY KEY,
	job_id TEXT NOT NULL,
	text TEXT NOT NULL,
	added_by TEXT NOT NULL,
	agent_id TEXT,
	hash TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE INDEX notes_job ON notes (job_id);
CREATE UNIQUE INDEX notes_agent_once ON notes (agent_id, job_id, hash) WHERE agent_id IS NOT NULL;

CREATE TABLE work (
	id TEXT PRIMARY KEY,
	kind TEXT NOT NULL CHECK (kind IN ('judge', 'research', 'write')),
	job_id TEXT,                            -- judge, write
	company_id TEXT,                        -- research
	status TEXT NOT NULL CHECK (status IN ('waiting', 'claimed', 'done', 'failed', 'cancelled')),
	attempts INTEGER NOT NULL DEFAULT 0,    -- claims that ended without a result
	last_problem TEXT NOT NULL DEFAULT '',
	agent_id TEXT,
	claim TEXT,                             -- the last one; new with every claim, so a late answer to an old one is refused
	claimed_at INTEGER,                     -- of the last claim: what the owner answered later isn't in its result
	expires_at INTEGER,
	result TEXT,                            -- JSON, what completing it answered
	created_at INTEGER NOT NULL,
	done_at INTEGER
);
CREATE UNIQUE INDEX work_job_open ON work (kind, job_id) WHERE job_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');
CREATE UNIQUE INDEX work_company_open ON work (kind, company_id) WHERE company_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');
CREATE INDEX work_status ON work (status, created_at);

-- The CV of a job: which intro, entries and bullets, in which order.
CREATE TABLE cvs (
	job_id TEXT PRIMARY KEY,
	intro_id TEXT,
	entries TEXT NOT NULL,                  -- JSON [{id, bullets: [bullet id]}]
	pdf_key TEXT,                           -- R2, the rendered file, named by what is on it; frozen once submitted
	pdf_hash TEXT,                          -- SHA-256 of the file
	pdf_size INTEGER,
	pdf_problem TEXT NOT NULL DEFAULT '',   -- why there can't be a file, in plain words
	pdf_as_of INTEGER,                      -- the activity up to which the profile is in the file (or the problem)
	sent TEXT,                              -- JSON {at, key, hash, size}, the file when it was submitted: taking that back can be undone
	updated_at INTEGER NOT NULL             -- when the selection was made
);

-- Answers to the application form's questions.
CREATE TABLE answers (
	id TEXT PRIMARY KEY,
	job_id TEXT NOT NULL,
	position INTEGER NOT NULL,
	question TEXT NOT NULL,
	text TEXT NOT NULL,
	author TEXT NOT NULL CHECK (author IN ('ai', 'owner', 'basics')),
	draft TEXT,                             -- the agent's text the owner rewrote or accepted
	basics TEXT,                            -- author basics: the field it is copied from
	sources TEXT NOT NULL DEFAULT '[]',     -- JSON material ids
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);
CREATE INDEX answers_job ON answers (job_id, position);

-- Today: things to do and updates.
CREATE TABLE items (
	id TEXT PRIMARY KEY,
	key TEXT NOT NULL UNIQUE,               -- what it is about ("rewrite:<bullet>"), so nothing is asked twice
	type TEXT NOT NULL CHECK (type IN ('rewrite', 'answer', 'submit', 'message', 'followup', 'reply', 'prepare', 'rejected', 'confirmed', 'interview', 'quiet', 'failed')),
	section TEXT NOT NULL CHECK (section IN ('todo', 'update')),
	job_id TEXT,
	ref_id TEXT,                            -- by type: the bullet or answer to rewrite, the material an answer became, contact, work or agent
	data TEXT NOT NULL DEFAULT '{}',
	state TEXT NOT NULL CHECK (state IN ('open', 'done', 'cancelled')), -- cancelled: its job moved on
	created_at INTEGER NOT NULL,
	closed_at INTEGER,
	done_with TEXT                          -- JSON {action, ...what was sent}, so that a retry is known; NULL when something else closed it
);
CREATE INDEX items_open ON items (state, section);
CREATE INDEX items_job ON items (job_id);

-- What happened. A history, never read as the current state.
CREATE TABLE activity (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	at INTEGER NOT NULL,
	actor TEXT NOT NULL,                    -- 'owner', 'system' or the agent's name
	agent_id TEXT,
	action TEXT NOT NULL,                   -- 'material.add', 'job.status', …
	kind TEXT NOT NULL CHECK (kind IN ('run', 'found', 'skipped', 'email', 'error', 'other')),
	target_type TEXT NOT NULL,
	target_id TEXT NOT NULL,
	job_id TEXT,
	run_id TEXT,
	summary TEXT NOT NULL,                  -- one plain sentence
	before TEXT,                            -- JSON of the changed fields; with `after` what makes an edit undoable
	after TEXT,
	undone_at INTEGER
);
CREATE INDEX activity_kind ON activity (kind, id);
CREATE INDEX activity_job ON activity (job_id, id);
CREATE INDEX activity_target ON activity (target_type, target_id, id);
CREATE INDEX activity_run ON activity (run_id, id);
CREATE INDEX activity_type ON activity (target_type, id);

-- Phones: one installation, signed in through one Coco Auth session.
CREATE TABLE devices (
	id TEXT PRIMARY KEY,
	-- Coco Auth user id: the owner.
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	installation_id TEXT NOT NULL UNIQUE,
	session_id TEXT NOT NULL UNIQUE,
	-- How it is notified: a transport of @coco/push or 'none' (docs/SHARED.md §5), and the address that needs.
	push_transport TEXT NOT NULL,
	push_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
);
