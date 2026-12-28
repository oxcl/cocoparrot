-- CVs are drawn without columns now, which the programs companies read them with took apart. Those that aren't sent yet are made anew.
UPDATE cvs SET pdf_as_of = NULL WHERE (SELECT submitted_at FROM jobs WHERE id = cvs.job_id) IS NULL;
