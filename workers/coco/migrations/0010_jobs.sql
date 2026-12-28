CREATE TABLE jobs_basics (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	name TEXT NOT NULL DEFAULT '',
	email TEXT NOT NULL DEFAULT '',
	phone TEXT NOT NULL DEFAULT '',
	location TEXT NOT NULL DEFAULT '',
	links TEXT NOT NULL DEFAULT '[]',       -- JSON [{label, url}]
	visa TEXT NOT NULL DEFAULT '',
	earliest_start TEXT NOT NULL DEFAULT '',
	intros TEXT NOT NULL DEFAULT '[]'       -- JSON [{id, label, text}], the owner's own text
, skill_groups TEXT NOT NULL DEFAULT '[]', photo TEXT NOT NULL DEFAULT '');

CREATE TABLE jobs_search_lists (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	sources TEXT NOT NULL DEFAULT '[]',
	companies TEXT NOT NULL DEFAULT '[]',
	avoid TEXT NOT NULL DEFAULT '[]'
);

CREATE TABLE jobs_settings (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	website_url TEXT NOT NULL DEFAULT '',   -- the homepage CVs link to
	guide_text TEXT NOT NULL DEFAULT '',    -- the owner's own words, added to the agents' guide
	mail_domain TEXT NOT NULL DEFAULT '', coco_works INTEGER NOT NULL DEFAULT 0, rests_until INTEGER, rests_why TEXT NOT NULL DEFAULT '', told_at INTEGER);

CREATE TABLE jobs_languages (
	id TEXT PRIMARY KEY,
	language TEXT NOT NULL,
	level TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	deleted_at INTEGER
);

CREATE TABLE jobs_entries (
	id TEXT PRIMARY KEY,
	type TEXT NOT NULL CHECK (type IN ('job', 'volunteer', 'project', 'education', 'writing')),
	data TEXT NOT NULL,                     -- JSON, the fields of the type
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
, on_cv INTEGER NOT NULL DEFAULT 1);

CREATE TABLE jobs_material (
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

CREATE INDEX jobs_material_entry ON jobs_material (entry_id, created_at);

CREATE UNIQUE INDEX jobs_material_agent_once ON jobs_material (agent_id, hash) WHERE agent_id IS NOT NULL;

CREATE TABLE jobs_bullets (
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

CREATE INDEX jobs_bullets_entry ON jobs_bullets (entry_id);

CREATE TABLE jobs_documents (
	id TEXT PRIMARY KEY,
	entry_id TEXT NOT NULL,
	name TEXT NOT NULL,
	mime TEXT NOT NULL,
	size INTEGER NOT NULL,
	r2_key TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	deleted_at INTEGER
);

CREATE INDEX jobs_documents_entry ON jobs_documents (entry_id);

CREATE TABLE jobs_agents (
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

CREATE TABLE jobs_runs (
	id TEXT PRIMARY KEY,
	agent_id TEXT NOT NULL,
	key TEXT NOT NULL,                      -- the agent's own name for the run: opening it twice is one run
	purpose TEXT NOT NULL,
	opened_at INTEGER NOT NULL,
	closed_at INTEGER,
	summary TEXT,                           -- JSON {looked, found, skipped, problems}
	UNIQUE (agent_id, key)
);

CREATE TABLE jobs_companies (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	name_key TEXT NOT NULL UNIQUE,
	research TEXT,                          -- JSON {product, stack, news, funding, blog, github, contactsNote}
	researched_at INTEGER,
	researched_by TEXT
);

CREATE TABLE jobs_contacts (
	id TEXT PRIMARY KEY,
	company_id TEXT NOT NULL,
	name TEXT NOT NULL,
	role TEXT NOT NULL,
	link TEXT NOT NULL,
	facts TEXT NOT NULL,
	matching TEXT NOT NULL,                 -- the owner's experience that fits this person
	current INTEGER NOT NULL DEFAULT 1      -- 0 = from an older research
);

CREATE INDEX jobs_contacts_company ON jobs_contacts (company_id);

CREATE TABLE jobs_jobs (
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
, priority INTEGER CHECK (priority BETWEEN 1 AND 5), deleted_at INTEGER, form TEXT, begun INTEGER NOT NULL DEFAULT 0, asks INTEGER NOT NULL DEFAULT 0, interviewed INTEGER NOT NULL DEFAULT 0);

CREATE INDEX jobs_company ON jobs_jobs (company_id);

CREATE INDEX jobs_posting ON jobs_jobs (posting_hash) WHERE url_key IS NULL;

CREATE TABLE jobs_notes (
	id TEXT PRIMARY KEY,
	job_id TEXT NOT NULL,
	text TEXT NOT NULL,
	added_by TEXT NOT NULL,
	agent_id TEXT,
	hash TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
, heard_at INTEGER);

CREATE INDEX jobs_notes_job ON jobs_notes (job_id);

CREATE UNIQUE INDEX jobs_notes_agent_once ON jobs_notes (agent_id, job_id, hash) WHERE agent_id IS NOT NULL;

CREATE TABLE jobs_cvs (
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
, headline TEXT NOT NULL DEFAULT '', sections TEXT NOT NULL DEFAULT '["intro","experience","projects","volunteering","education","writing","skills","languages"]', skill_groups TEXT NOT NULL DEFAULT '[]', photo INTEGER NOT NULL DEFAULT 0, letter TEXT NOT NULL DEFAULT '', letter_sources TEXT NOT NULL DEFAULT '[]', printed INTEGER NOT NULL DEFAULT 0, touched INTEGER NOT NULL DEFAULT 1, settled INTEGER NOT NULL DEFAULT 0);

CREATE TABLE jobs_answers (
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

CREATE INDEX jobs_answers_job ON jobs_answers (job_id, position);

CREATE TABLE jobs_items (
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

CREATE INDEX jobs_items_job ON jobs_items (job_id);

CREATE TABLE jobs_activity (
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

CREATE INDEX jobs_activity_kind ON jobs_activity (kind, id);

CREATE INDEX jobs_activity_job ON jobs_activity (job_id, id);

CREATE INDEX jobs_activity_target ON jobs_activity (target_type, target_id, id);

CREATE INDEX jobs_activity_run ON jobs_activity (run_id, id);

CREATE INDEX jobs_activity_type ON jobs_activity (target_type, id);

CREATE TABLE jobs_devices (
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

CREATE TABLE jobs_searches (
	id TEXT PRIMARY KEY,
	kinds TEXT NOT NULL DEFAULT '[]',       -- JSON string lists; empty: any
	workplace TEXT NOT NULL CHECK (workplace IN ('any', 'remote', 'on_site')),
	countries TEXT NOT NULL DEFAULT '[]',
	pay TEXT NOT NULL DEFAULT 'null',       -- JSON { amount, currency, per } or null
	languages TEXT NOT NULL DEFAULT '[]',
	sponsor INTEGER NOT NULL DEFAULT 0,
	note TEXT NOT NULL DEFAULT '',
	enabled INTEGER NOT NULL DEFAULT 1,
	created_at INTEGER NOT NULL,
	deleted_at INTEGER
, title TEXT NOT NULL DEFAULT '');

CREATE TABLE jobs_oauth_codes (
	hash TEXT PRIMARY KEY,
	client_id TEXT NOT NULL,
	redirect_uri TEXT NOT NULL,
	challenge TEXT NOT NULL,                -- PKCE, S256
	key TEXT NOT NULL,
	expires_at INTEGER NOT NULL
);

CREATE TABLE jobs_website_hook (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	url TEXT NOT NULL,
	secret TEXT NOT NULL,                   -- signs what is sent, so it is needed as it is
	sent_hash TEXT,                         -- of the profile the website has
	sent_at INTEGER,
	problem TEXT                            -- why the last try failed
, changed INTEGER NOT NULL DEFAULT 1, sent_as_of INTEGER NOT NULL DEFAULT 0);

CREATE TABLE jobs_resumes (
	id TEXT PRIMARY KEY,
	general INTEGER NOT NULL DEFAULT 0,
	name TEXT NOT NULL,
	path TEXT NOT NULL DEFAULT '',          -- its page on the website, "/" for the general one, '' for none
	headline TEXT NOT NULL DEFAULT '',
	intro_id TEXT,
	sections TEXT NOT NULL,                 -- JSON, their names in order
	entries TEXT NOT NULL DEFAULT '[]',     -- JSON [{id, title?, bullets: [bullet id], coursework?: [name]}]
	skill_groups TEXT NOT NULL DEFAULT '[]', -- JSON [{id, name?, items: [skill id]}]
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);

CREATE UNIQUE INDEX jobs_resumes_general ON jobs_resumes (general) WHERE general = 1;

CREATE TABLE jobs_names (
	name TEXT PRIMARY KEY,
	job_id TEXT UNIQUE,
	resume_id TEXT UNIQUE,
	CHECK ((job_id IS NULL) <> (resume_id IS NULL))
);

CREATE TABLE jobs_postings (
	hash TEXT PRIMARY KEY,                  -- SHA-256 of the text: the same text is there once, and a text never changes
	text TEXT
);

CREATE INDEX jobs_postings_in_r2 ON jobs_postings (hash) WHERE text IS NULL;

CREATE TABLE jobs_people (
	id TEXT PRIMARY KEY,
	job_id TEXT NOT NULL,
	name TEXT NOT NULL,
	role TEXT NOT NULL,
	link TEXT NOT NULL,                     -- an address of any kind: email, phone, web
	facts TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted_at INTEGER
);

CREATE INDEX jobs_people_job ON jobs_people (job_id);

CREATE TABLE jobs_messages (
	id TEXT PRIMARY KEY,                    -- the Message item it is for
	draft TEXT NOT NULL DEFAULT '',
	sources TEXT NOT NULL DEFAULT '[]',     -- JSON, ids of the material the draft uses
	reach TEXT NOT NULL DEFAULT '',         -- where to write to them: a web or mail address; '' while nobody knows one
	text TEXT NOT NULL DEFAULT '',          -- the owner's words
	updated_at INTEGER NOT NULL
);

CREATE TABLE jobs_work (
	id TEXT PRIMARY KEY,
	kind TEXT NOT NULL CHECK (kind IN ('judge', 'research', 'write', 'message')),
	job_id TEXT,                            -- judge, write, message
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
, priority INTEGER NOT NULL DEFAULT 3, fresh INTEGER NOT NULL DEFAULT 0, begun INTEGER NOT NULL DEFAULT 0, stage INTEGER GENERATED ALWAYS AS (
	CASE kind WHEN 'message' THEN 0 WHEN 'write' THEN CASE WHEN begun THEN 1 WHEN priority >= 4 THEN 2 ELSE 5 END WHEN 'judge' THEN 4 ELSE CASE WHEN priority >= 4 THEN 3 ELSE 6 END END
) VIRTUAL);

CREATE TABLE jobs_chat (
	id TEXT PRIMARY KEY,
	said TEXT NOT NULL,
	-- NULL while Coco is at it.
	reply TEXT,
	-- What Coco is at meanwhile, in a few words.
	doing TEXT NOT NULL DEFAULT '',
	-- JSON lists: the rows of `activity` Coco wrote for it, and the jobs the answer is about.
	did TEXT NOT NULL DEFAULT '[]',
	jobs TEXT NOT NULL DEFAULT '[]',
	-- Whoever answers it is given up on after this, and the cron answers it.
	busy_until INTEGER NOT NULL,
	created_at INTEGER NOT NULL,
	answered_at INTEGER
);

CREATE INDEX jobs_chat_created ON jobs_chat (created_at);

CREATE INDEX jobs_chat_waiting ON jobs_chat (busy_until) WHERE reply IS NULL;

CREATE INDEX jobs_notes_unheard ON jobs_notes (created_at, id) WHERE agent_id IS NULL AND heard_at IS NULL AND deleted_at IS NULL;

CREATE TABLE jobs_job_counts (
	status TEXT NOT NULL,
	begun INTEGER NOT NULL,
	n INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (status, begun)
) WITHOUT ROWID;

CREATE INDEX jobs_running ON jobs_jobs (CASE status WHEN 'offer' THEN 5 WHEN 'interview' THEN 4 WHEN 'ready' THEN 3 WHEN 'preparing' THEN 2 ELSE 1 END DESC, created_at DESC, id DESC)
	WHERE deleted_at IS NULL AND (status IN ('ready', 'submitted', 'interview', 'offer') OR status = 'preparing' AND begun = 1);

CREATE INDEX jobs_collected ON jobs_jobs (COALESCE(priority, 3) DESC, created_at DESC, id DESC) WHERE deleted_at IS NULL AND (status IN ('found', 'shortlisted') OR status = 'preparing' AND begun = 0);

CREATE INDEX jobs_active ON jobs_jobs (COALESCE(priority, 3) DESC, created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('found', 'shortlisted', 'preparing', 'ready');

CREATE INDEX jobs_submitted ON jobs_jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('submitted', 'interview', 'offer');

CREATE INDEX jobs_skipped ON jobs_jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('skipped');

CREATE INDEX jobs_closed ON jobs_jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('rejected', 'closed');

CREATE INDEX jobs_all ON jobs_jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL;

CREATE INDEX jobs_asking ON jobs_jobs (id) WHERE asks > 0;

CREATE INDEX jobs_sent ON jobs_jobs (submitted_at) WHERE submitted_at IS NOT NULL;

CREATE INDEX jobs_offered ON jobs_jobs (id) WHERE status = 'offer';

CREATE INDEX jobs_deadline ON jobs_jobs (deadline) WHERE deadline IS NOT NULL;

CREATE INDEX jobs_follow_up ON jobs_jobs (follow_up_at) WHERE follow_up_at IS NOT NULL;

CREATE INDEX jobs_formless ON jobs_jobs (COALESCE(priority, 3) DESC, created_at DESC) WHERE deleted_at IS NULL AND form IS NULL AND url IS NOT NULL AND status IN ('found', 'shortlisted', 'preparing', 'ready');

CREATE UNIQUE INDEX jobs_work_job_open ON jobs_work (job_id, kind) WHERE job_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');

CREATE UNIQUE INDEX jobs_work_company_open ON jobs_work (company_id, kind) WHERE company_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');

CREATE INDEX jobs_work_job ON jobs_work (job_id, kind, status);

CREATE INDEX jobs_work_next ON jobs_work (stage, attempts, priority DESC, fresh DESC, created_at, id) WHERE status = 'waiting';

CREATE INDEX jobs_work_claimed ON jobs_work (expires_at) WHERE status = 'claimed';

CREATE INDEX jobs_items_open ON jobs_items (type, job_id) WHERE state = 'open';

CREATE INDEX jobs_items_ref ON jobs_items (ref_id);

CREATE INDEX jobs_cvs_unsettled ON jobs_cvs (job_id) WHERE settled < touched;

INSERT INTO jobs_basics (id, name, email, phone, location, links, visa, earliest_start, intros, skill_groups, photo) VALUES (1, '', '', '', '', '[]', '', '', '[]', '[]', '');

INSERT INTO jobs_search_lists (id, sources, companies, avoid) VALUES (1, '[]', '[]', '[]');

INSERT INTO jobs_settings (id, website_url, guide_text, mail_domain, coco_works, rests_why) VALUES (1, '', '', '', 0, '');

INSERT INTO jobs_resumes (id, general, name, path, headline, sections, entries, skill_groups, created_at, updated_at) VALUES ('00000000-0000-4000-8000-000000000001', 1, 'General', '/', '', '["intro","experience","projects","volunteering","education","writing","skills","languages"]', '[]', '[]', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('closed', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('closed', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('found', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('found', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('interview', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('interview', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('offer', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('offer', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('preparing', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('preparing', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('ready', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('ready', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('rejected', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('rejected', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('shortlisted', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('shortlisted', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('skipped', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('skipped', 1, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('submitted', 0, 0);

INSERT INTO jobs_job_counts (status, begun, n) VALUES ('submitted', 1, 0);

CREATE TRIGGER jobs_work_placed AFTER INSERT ON jobs_work BEGIN
	UPDATE jobs_work SET (priority, fresh, begun) = (SELECT COALESCE(priority, 3), COALESCE(unixepoch(posted_on) * 1000, created_at), begun FROM jobs_jobs WHERE jobs_jobs.id = NEW.job_id)
		WHERE id = NEW.id AND NEW.job_id IS NOT NULL AND EXISTS (SELECT 1 FROM jobs_jobs WHERE jobs_jobs.id = NEW.job_id);
	UPDATE jobs_work SET (priority, fresh) = (SELECT COALESCE(MAX(COALESCE(priority, 3)), 3), COALESCE(MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)), 0) FROM jobs_jobs WHERE jobs_jobs.company_id = NEW.company_id AND jobs_jobs.status = 'shortlisted')
		WHERE id = NEW.id AND NEW.company_id IS NOT NULL;
END;

CREATE TRIGGER jobs_work_moved AFTER UPDATE OF priority, posted_on, begun, status, company_id ON jobs_jobs BEGIN
	UPDATE jobs_work SET priority = COALESCE(NEW.priority, 3), fresh = COALESCE(unixepoch(NEW.posted_on) * 1000, NEW.created_at), begun = NEW.begun
		WHERE job_id = NEW.id AND status IN ('waiting', 'claimed', 'failed');
	UPDATE jobs_work SET (priority, fresh) = (SELECT COALESCE(MAX(COALESCE(priority, 3)), 3), COALESCE(MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)), 0) FROM jobs_jobs WHERE jobs_jobs.company_id = NEW.company_id AND jobs_jobs.status = 'shortlisted')
		WHERE company_id = NEW.company_id AND status IN ('waiting', 'claimed', 'failed');
END;

CREATE TRIGGER jobs_counted AFTER INSERT ON jobs_jobs WHEN NEW.deleted_at IS NULL BEGIN
	UPDATE jobs_job_counts SET n = n + 1 WHERE status = NEW.status AND begun = NEW.begun;
END;

CREATE TRIGGER jobs_recounted AFTER UPDATE OF status, begun, deleted_at ON jobs_jobs BEGIN
	UPDATE jobs_job_counts SET n = n - 1 WHERE OLD.deleted_at IS NULL AND status = OLD.status AND begun = OLD.begun;
	UPDATE jobs_job_counts SET n = n + 1 WHERE NEW.deleted_at IS NULL AND status = NEW.status AND begun = NEW.begun;
END;

CREATE TRIGGER jobs_interviewed AFTER INSERT ON jobs_activity WHEN NEW.target_type = 'job' AND NEW.after ->> '$.status' IN ('interview', 'offer') BEGIN
	UPDATE jobs_jobs SET interviewed = 1 WHERE id = NEW.target_id;
END;

CREATE TRIGGER jobs_interview_undone AFTER UPDATE OF undone_at ON jobs_activity WHEN NEW.target_type = 'job' AND NEW.after ->> '$.status' IN ('interview', 'offer') BEGIN
	UPDATE jobs_jobs SET interviewed = EXISTS (SELECT 1 FROM jobs_activity a WHERE a.target_type = 'job' AND a.target_id = NEW.target_id AND a.undone_at IS NULL AND a.after ->> '$.status' IN ('interview', 'offer')) WHERE id = NEW.target_id;
END;

CREATE TRIGGER jobs_items_asked AFTER INSERT ON jobs_items WHEN NEW.state = 'open' AND NEW.type IN ('rewrite', 'answer', 'submit') BEGIN
	UPDATE jobs_jobs SET asks = asks + 1 WHERE id = NEW.job_id;
END;

CREATE TRIGGER jobs_items_answered AFTER UPDATE OF state ON jobs_items WHEN (NEW.state = 'open') <> (OLD.state = 'open') AND NEW.type IN ('rewrite', 'answer', 'submit') BEGIN
	UPDATE jobs_jobs SET asks = asks + CASE NEW.state WHEN 'open' THEN 1 ELSE -1 END WHERE id = NEW.job_id;
END;

CREATE TRIGGER jobs_items_gone AFTER DELETE ON jobs_items WHEN OLD.state = 'open' AND OLD.type IN ('rewrite', 'answer', 'submit') BEGIN
	UPDATE jobs_jobs SET asks = asks - 1 WHERE id = OLD.job_id;
END;

CREATE TRIGGER jobs_cvs_begun AFTER INSERT ON jobs_cvs BEGIN
	UPDATE jobs_jobs SET begun = 1 WHERE id = NEW.job_id;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_gone AFTER DELETE ON jobs_cvs BEGIN
	UPDATE jobs_jobs SET begun = 0 WHERE id = OLD.job_id;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_answer_added AFTER INSERT ON jobs_answers BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;

CREATE TRIGGER jobs_cvs_answer_changed AFTER UPDATE OF author, deleted_at ON jobs_answers BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;

CREATE TRIGGER jobs_cvs_question_added AFTER INSERT ON jobs_items WHEN NEW.type = 'answer' BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;

CREATE TRIGGER jobs_cvs_question_changed AFTER UPDATE OF state ON jobs_items WHEN NEW.type = 'answer' AND NEW.state <> OLD.state BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;

CREATE TRIGGER jobs_cvs_write_added AFTER INSERT ON jobs_work WHEN NEW.kind = 'write' BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;

CREATE TRIGGER jobs_cvs_write_ended AFTER UPDATE OF status ON jobs_work WHEN NEW.kind = 'write' AND NEW.status IN ('done', 'cancelled') BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;

CREATE TRIGGER jobs_cvs_job_moved AFTER UPDATE OF status ON jobs_jobs WHEN NEW.begun = 1 AND NEW.status IN ('preparing', 'ready') AND NEW.status <> OLD.status BEGIN
	UPDATE jobs_cvs SET touched = touched + 1 WHERE job_id = NEW.id;
END;

CREATE TRIGGER jobs_cvs_selected AFTER UPDATE OF headline, intro_id, sections, entries, skill_groups, photo, letter ON jobs_cvs BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1 WHERE job_id = NEW.job_id;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_bullet_changed AFTER UPDATE OF text, author, skills, deleted_at ON jobs_bullets BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1 WHERE instr(entries, NEW.id) > 0;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_entry_changed AFTER UPDATE OF data, on_cv, deleted_at ON jobs_entries BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1 WHERE instr(entries, NEW.id) > 0;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_basics_changed AFTER UPDATE ON jobs_basics BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_language_added AFTER INSERT ON jobs_languages BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_language_changed AFTER UPDATE ON jobs_languages BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_cvs_settings_changed AFTER UPDATE OF website_url, mail_domain ON jobs_settings BEGIN
	UPDATE jobs_cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_website_entry_added AFTER INSERT ON jobs_entries BEGIN
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_website_resume_added AFTER INSERT ON jobs_resumes BEGIN
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_website_resume_changed AFTER UPDATE ON jobs_resumes BEGIN
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_website_name_given AFTER INSERT ON jobs_names BEGIN
	UPDATE jobs_website_hook SET changed = changed + 1;
END;

CREATE TRIGGER jobs_website_job_changed AFTER UPDATE OF status, submitted_at, title, company_id, deleted_at ON jobs_jobs WHEN NEW.begun = 1 BEGIN
	UPDATE jobs_website_hook SET changed = changed + 1;
END;
