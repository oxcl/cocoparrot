-- What used to be worked out from everything whenever it was asked is kept from now on, beside what it is about, and
-- triggers keep it current: no way of changing something can forget it. docs/jobs/DATA.md says what is kept, and why.

DROP INDEX activity_interviews;
DROP INDEX jobs_status;
DROP INDEX items_open;
DROP INDEX work_status;
DROP INDEX work_job_open;
DROP INDEX work_company_open;
ALTER TABLE settings DROP COLUMN idle_as_of;
ALTER TABLE website_hook DROP COLUMN current_as_of;

-- ---------- A job ----------

-- There is an application for it (a row in `cvs`).
ALTER TABLE jobs ADD COLUMN begun INTEGER NOT NULL DEFAULT 0;
-- How many things of its application wait for the owner on Today.
ALTER TABLE jobs ADD COLUMN asks INTEGER NOT NULL DEFAULT 0;
-- Its history has a step to an interview or an offer that wasn't undone.
ALTER TABLE jobs ADD COLUMN interviewed INTEGER NOT NULL DEFAULT 0;
UPDATE jobs SET
	begun = EXISTS (SELECT 1 FROM cvs WHERE cvs.job_id = jobs.id),
	asks = (SELECT COUNT(*) FROM items WHERE items.job_id = jobs.id AND items.state = 'open' AND items.type IN ('rewrite', 'answer', 'submit')),
	interviewed = EXISTS (SELECT 1 FROM activity a WHERE a.target_type = 'job' AND a.target_id = jobs.id AND a.undone_at IS NULL AND a.after ->> '$.status' IN ('interview', 'offer'));

-- How many jobs there are of each kind.
CREATE TABLE job_counts (
	status TEXT NOT NULL,
	begun INTEGER NOT NULL,
	n INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (status, begun)
) WITHOUT ROWID;
INSERT INTO job_counts (status, begun, n)
	SELECT s.value, b.value, (SELECT COUNT(*) FROM jobs WHERE jobs.deleted_at IS NULL AND jobs.status = s.value AND jobs.begun = b.value)
	FROM json_each('["found","skipped","shortlisted","preparing","ready","submitted","interview","offer","rejected","closed"]') s, json_each('[0,1]') b;

-- Each list in its order (jobs/view.ts FILTERS). A query finds its index only by the very same words.
CREATE INDEX jobs_running ON jobs (CASE status WHEN 'offer' THEN 5 WHEN 'interview' THEN 4 WHEN 'ready' THEN 3 WHEN 'preparing' THEN 2 ELSE 1 END DESC, created_at DESC, id DESC)
	WHERE deleted_at IS NULL AND (status IN ('ready', 'submitted', 'interview', 'offer') OR status = 'preparing' AND begun = 1);
CREATE INDEX jobs_collected ON jobs (COALESCE(priority, 3) DESC, created_at DESC, id DESC) WHERE deleted_at IS NULL AND (status IN ('found', 'shortlisted') OR status = 'preparing' AND begun = 0);
CREATE INDEX jobs_active ON jobs (COALESCE(priority, 3) DESC, created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('found', 'shortlisted', 'preparing', 'ready');
CREATE INDEX jobs_submitted ON jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('submitted', 'interview', 'offer');
CREATE INDEX jobs_skipped ON jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('skipped');
CREATE INDEX jobs_closed ON jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL AND status IN ('rejected', 'closed');
CREATE INDEX jobs_all ON jobs (created_at DESC, id DESC) WHERE deleted_at IS NULL;
CREATE INDEX jobs_asking ON jobs (id) WHERE asks > 0;
CREATE INDEX jobs_sent ON jobs (submitted_at) WHERE submitted_at IS NOT NULL;
CREATE INDEX jobs_offered ON jobs (id) WHERE status = 'offer';
CREATE INDEX jobs_deadline ON jobs (deadline) WHERE deadline IS NOT NULL;
CREATE INDEX jobs_follow_up ON jobs (follow_up_at) WHERE follow_up_at IS NOT NULL;
CREATE INDEX jobs_formless ON jobs (COALESCE(priority, 3) DESC, created_at DESC) WHERE deleted_at IS NULL AND form IS NULL AND url IS NOT NULL AND status IN ('found', 'shortlisted', 'preparing', 'ready');

-- ---------- Work ----------

-- Its place in the queue: of its job, or for research the best of the jobs waiting for it.
ALTER TABLE work ADD COLUMN priority INTEGER NOT NULL DEFAULT 3;
-- When that was posted, or else found.
ALTER TABLE work ADD COLUMN fresh INTEGER NOT NULL DEFAULT 0;
ALTER TABLE work ADD COLUMN begun INTEGER NOT NULL DEFAULT 0;
-- What comes first (work/claims.ts). 5 is only given out while the owner has few to go through.
ALTER TABLE work ADD COLUMN stage INTEGER GENERATED ALWAYS AS (
	CASE kind WHEN 'message' THEN 0 WHEN 'write' THEN CASE WHEN begun THEN 1 WHEN priority >= 4 THEN 2 ELSE 5 END WHEN 'judge' THEN 4 ELSE CASE WHEN priority >= 4 THEN 3 ELSE 6 END END
) VIRTUAL;
UPDATE work SET (priority, fresh, begun) = (SELECT COALESCE(priority, 3), COALESCE(unixepoch(posted_on) * 1000, created_at), begun FROM jobs WHERE jobs.id = work.job_id) WHERE job_id IS NOT NULL;
UPDATE work SET (priority, fresh) = (SELECT COALESCE(MAX(COALESCE(priority, 3)), 3), COALESCE(MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)), 0) FROM jobs WHERE jobs.company_id = work.company_id AND jobs.status = 'shortlisted') WHERE company_id IS NOT NULL;
CREATE UNIQUE INDEX work_job_open ON work (job_id, kind) WHERE job_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');
CREATE UNIQUE INDEX work_company_open ON work (company_id, kind) WHERE company_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed');
CREATE INDEX work_job ON work (job_id, kind, status);
CREATE INDEX work_next ON work (stage, attempts, priority DESC, fresh DESC, created_at, id) WHERE status = 'waiting';
CREATE INDEX work_claimed ON work (expires_at) WHERE status = 'claimed';

CREATE TRIGGER work_placed AFTER INSERT ON work BEGIN
	UPDATE work SET (priority, fresh, begun) = (SELECT COALESCE(priority, 3), COALESCE(unixepoch(posted_on) * 1000, created_at), begun FROM jobs WHERE jobs.id = NEW.job_id)
		WHERE id = NEW.id AND NEW.job_id IS NOT NULL AND EXISTS (SELECT 1 FROM jobs WHERE jobs.id = NEW.job_id);
	UPDATE work SET (priority, fresh) = (SELECT COALESCE(MAX(COALESCE(priority, 3)), 3), COALESCE(MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)), 0) FROM jobs WHERE jobs.company_id = NEW.company_id AND jobs.status = 'shortlisted')
		WHERE id = NEW.id AND NEW.company_id IS NOT NULL;
END;
CREATE TRIGGER work_moved AFTER UPDATE OF priority, posted_on, begun, status, company_id ON jobs BEGIN
	UPDATE work SET priority = COALESCE(NEW.priority, 3), fresh = COALESCE(unixepoch(NEW.posted_on) * 1000, NEW.created_at), begun = NEW.begun
		WHERE job_id = NEW.id AND status IN ('waiting', 'claimed', 'failed');
	UPDATE work SET (priority, fresh) = (SELECT COALESCE(MAX(COALESCE(priority, 3)), 3), COALESCE(MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)), 0) FROM jobs WHERE jobs.company_id = NEW.company_id AND jobs.status = 'shortlisted')
		WHERE company_id = NEW.company_id AND status IN ('waiting', 'claimed', 'failed');
END;

-- ---------- Today ----------

CREATE INDEX items_open ON items (type, job_id) WHERE state = 'open';
CREATE INDEX items_ref ON items (ref_id);

-- ---------- An application ----------

-- Counts up with every change to what is printed on the CV. `pdf_as_of` is from now on the count the file was made of.
ALTER TABLE cvs ADD COLUMN printed INTEGER NOT NULL DEFAULT 0;
-- Counts up with every change that may make the application finished or unfinished; `settled` is the count at which
-- jobs/settle.ts last looked. Where they differ it has to look.
ALTER TABLE cvs ADD COLUMN touched INTEGER NOT NULL DEFAULT 1;
ALTER TABLE cvs ADD COLUMN settled INTEGER NOT NULL DEFAULT 0;
UPDATE cvs SET pdf_as_of = CASE WHEN pdf_as_of >= (SELECT COALESCE(MAX(id), 0) FROM activity WHERE target_type IN ('basics', 'language', 'entry', 'bullet', 'settings')) THEN 0 END;
CREATE INDEX cvs_unsettled ON cvs (job_id) WHERE settled < touched;

-- The website: counts up with every change to what it shows; `sent_as_of` is the count when it last had everything.
ALTER TABLE website_hook ADD COLUMN changed INTEGER NOT NULL DEFAULT 1;
ALTER TABLE website_hook ADD COLUMN sent_as_of INTEGER NOT NULL DEFAULT 0;

-- ---------- What keeps them ----------

CREATE TRIGGER jobs_counted AFTER INSERT ON jobs WHEN NEW.deleted_at IS NULL BEGIN
	UPDATE job_counts SET n = n + 1 WHERE status = NEW.status AND begun = NEW.begun;
END;
CREATE TRIGGER jobs_recounted AFTER UPDATE OF status, begun, deleted_at ON jobs BEGIN
	UPDATE job_counts SET n = n - 1 WHERE OLD.deleted_at IS NULL AND status = OLD.status AND begun = OLD.begun;
	UPDATE job_counts SET n = n + 1 WHERE NEW.deleted_at IS NULL AND status = NEW.status AND begun = NEW.begun;
END;
CREATE TRIGGER jobs_interviewed AFTER INSERT ON activity WHEN NEW.target_type = 'job' AND NEW.after ->> '$.status' IN ('interview', 'offer') BEGIN
	UPDATE jobs SET interviewed = 1 WHERE id = NEW.target_id;
END;
CREATE TRIGGER jobs_interview_undone AFTER UPDATE OF undone_at ON activity WHEN NEW.target_type = 'job' AND NEW.after ->> '$.status' IN ('interview', 'offer') BEGIN
	UPDATE jobs SET interviewed = EXISTS (SELECT 1 FROM activity a WHERE a.target_type = 'job' AND a.target_id = NEW.target_id AND a.undone_at IS NULL AND a.after ->> '$.status' IN ('interview', 'offer')) WHERE id = NEW.target_id;
END;
CREATE TRIGGER items_asked AFTER INSERT ON items WHEN NEW.state = 'open' AND NEW.type IN ('rewrite', 'answer', 'submit') BEGIN
	UPDATE jobs SET asks = asks + 1 WHERE id = NEW.job_id;
END;
CREATE TRIGGER items_answered AFTER UPDATE OF state ON items WHEN (NEW.state = 'open') <> (OLD.state = 'open') AND NEW.type IN ('rewrite', 'answer', 'submit') BEGIN
	UPDATE jobs SET asks = asks + CASE NEW.state WHEN 'open' THEN 1 ELSE -1 END WHERE id = NEW.job_id;
END;

CREATE TRIGGER items_gone AFTER DELETE ON items WHEN OLD.state = 'open' AND OLD.type IN ('rewrite', 'answer', 'submit') BEGIN
	UPDATE jobs SET asks = asks - 1 WHERE id = OLD.job_id;
END;

-- What an application that isn't sent waits for: answers, questions, Write, and its place among the jobs.
CREATE TRIGGER cvs_begun AFTER INSERT ON cvs BEGIN
	UPDATE jobs SET begun = 1 WHERE id = NEW.job_id;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_gone AFTER DELETE ON cvs BEGIN
	UPDATE jobs SET begun = 0 WHERE id = OLD.job_id;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_answer_added AFTER INSERT ON answers BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;
CREATE TRIGGER cvs_answer_changed AFTER UPDATE OF author, deleted_at ON answers BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;
CREATE TRIGGER cvs_question_added AFTER INSERT ON items WHEN NEW.type = 'answer' BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;
CREATE TRIGGER cvs_question_changed AFTER UPDATE OF state ON items WHEN NEW.type = 'answer' AND NEW.state <> OLD.state BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;
CREATE TRIGGER cvs_write_added AFTER INSERT ON work WHEN NEW.kind = 'write' BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;
CREATE TRIGGER cvs_write_ended AFTER UPDATE OF status ON work WHEN NEW.kind = 'write' AND NEW.status IN ('done', 'cancelled') BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.job_id;
END;
CREATE TRIGGER cvs_job_moved AFTER UPDATE OF status ON jobs WHEN NEW.begun = 1 AND NEW.status IN ('preparing', 'ready') AND NEW.status <> OLD.status BEGIN
	UPDATE cvs SET touched = touched + 1 WHERE job_id = NEW.id;
END;

-- What is printed on a CV: its own selection, and of the profile what it shows.
CREATE TRIGGER cvs_selected AFTER UPDATE OF headline, intro_id, sections, entries, skill_groups, photo, letter ON cvs BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1 WHERE job_id = NEW.job_id;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_bullet_changed AFTER UPDATE OF text, author, skills, deleted_at ON bullets BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1 WHERE instr(entries, NEW.id) > 0;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_entry_changed AFTER UPDATE OF data, on_cv, deleted_at ON entries BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1 WHERE instr(entries, NEW.id) > 0;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_basics_changed AFTER UPDATE ON basics BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_language_added AFTER INSERT ON languages BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_language_changed AFTER UPDATE ON languages BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER cvs_settings_changed AFTER UPDATE OF website_url, mail_domain ON settings BEGIN
	UPDATE cvs SET printed = printed + 1, touched = touched + 1;
	UPDATE website_hook SET changed = changed + 1;
END;

-- What only the website shows.
CREATE TRIGGER website_entry_added AFTER INSERT ON entries BEGIN
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER website_resume_added AFTER INSERT ON resumes BEGIN
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER website_resume_changed AFTER UPDATE ON resumes BEGIN
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER website_name_given AFTER INSERT ON names BEGIN
	UPDATE website_hook SET changed = changed + 1;
END;
CREATE TRIGGER website_job_changed AFTER UPDATE OF status, submitted_at, title, company_id, deleted_at ON jobs WHEN NEW.begun = 1 BEGIN
	UPDATE website_hook SET changed = changed + 1;
END;
