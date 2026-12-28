# Coco Jobs: what the database keeps

Read this before changing the schema of `workers/jobs`, or a query that runs often.

**The rule: what is asked often is stored where it is asked, and changed when what it depends on changes.** Whether an application is finished, what Coco does
next, how many jobs a list has: none of it is worked out from everything when somebody asks. A question reads what it answers, however much there is. That
also is what Cloudflare's Free plan needs: 5 million rows read and 100,000 written a day, for the whole account.

**Triggers do the changing** (migration 0025), not the code that makes a change: there are many ways to change a bullet or a job (the app, an assistant,
Coco, an undo), and none of them can forget it. They only keep facts about rows up to date. What follows from a change (work, items, history) stays in
the code.

## What is kept

| Where | What | Changes with |
|---|---|---|
| `jobs.begun` | there is an application for it | `cvs` |
| `jobs.asks` | how many rewrites, questions and submissions of it wait on Today | `items` |
| `jobs.interviewed` | its history has a step to an interview or an offer that wasn't undone | `activity` |
| `job_counts` | how many jobs there are per status, with and without an application | `jobs` |
| `work.priority`, `fresh`, `begun` | the place of a piece of work: of its job, or for research the best of the jobs that wait for it. `stage` follows from them | `jobs` |
| `cvs.printed` | counts the changes to what is printed on the CV. The file is up to date when `pdf_as_of` says the same | the selection, bullets and entries on it, basics, languages, the website's address and the mail domain |
| `cvs.touched` | counts the changes that can make the application finished or not. Where `settled` is behind, `src/jobs/settle.ts` looks at it, and at no other | all of the above, answers, questions, Write work, its job coming back to `preparing` or `ready` |
| `website_hook.changed` | counts the changes to what the website shows. It is told when `sent_as_of` is behind | all that is public |

The two counters are compared, never reset, so a change that happens while somebody looks is seen the next time.

## Indexes

- Each list of the Jobs tab has an index of its own, `jobs_<filter>`, with only its jobs, in its order. The words of `FILTERS` (`src/jobs/view.ts`) and of the
  index must be the same, and the query names the index: a list that no longer fits its index is an error, not a slow query.
- What the cron looks for has an index that holds nothing else, so finding nothing reads nothing: `work_next`, `work_claimed`, `cvs_unsettled`,
  `notes_unheard`, `chat_waiting`, `jobs_follow_up`.
- There is no index by status alone: SQLite preferred it to looking a job up by its id.
- Open work is found by `OPEN` (`src/work/lifecycle.ts`), word for word.

What still reads everything: searching jobs by words, and making a CV or the website's pages, which are made of the whole profile.

## Changing it

- `test/apply-migrations.ts` runs `keptWrong()` (`test/kept.ts`) after every test file: it works out all of the above from scratch and compares. A new kept
  fact gets its line there.
- `test/reads.spec.ts` counts the rows that a quiet minute, a list, Today and one change read, with a thousand jobs.
- A migration that makes files be drawn anew adds to both counters: `UPDATE cvs SET printed = printed + 1, touched = touched + 1`. A table that is made
  anew loses its triggers: make them again.
- `npx wrangler d1 insights coco-jobs --timePeriod 1d --sort-by reads --json` shows what reads the most.
