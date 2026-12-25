-- The verdict decides: "maybe" is gone and nobody approves jobs any more. What waited for that goes on to research.
-- (The CHECK of jobs.verdict still knows the word; the Worker refuses it.)
UPDATE jobs SET verdict = 'apply' WHERE verdict = 'maybe';
INSERT INTO activity (at, actor, action, kind, target_type, target_id, job_id, summary)
	SELECT unixepoch() * 1000, 'system', 'job.status', 'other', 'job', jobs.id, jobs.id, 'Shortlisted ' || jobs.title || ', ' || companies.name || ': jobs need no approval any more'
	FROM jobs JOIN companies ON companies.id = jobs.company_id WHERE jobs.status = 'found' AND jobs.verdict = 'apply' AND jobs.title <> '' AND jobs.posting_hash IS NOT NULL;
UPDATE jobs SET status = 'shortlisted', updated_at = unixepoch() * 1000
	WHERE status = 'found' AND verdict = 'apply' AND company_id IS NOT NULL AND title <> '' AND posting_hash IS NOT NULL;
INSERT INTO work (id, kind, company_id, status, created_at)
	SELECT lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)), 2) || '-a' || substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6))), 'research', company_id, 'waiting', unixepoch() * 1000
	FROM jobs WHERE status = 'shortlisted' GROUP BY company_id ON CONFLICT DO NOTHING;
