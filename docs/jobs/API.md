# Coco Jobs

Finds jobs, researches companies and prepares applications. Assistants the owner connects look for jobs and save them through this API.
Coco itself does everything else as soon as there is something to do ("Coco works"), through Coco AI, when the owner has that on; an
assistant can do it too, or instead. The owner writes, submits and sends everything. Coco also answers what the owner writes on a job
("Talking to Coco") and sorts and proofreads what they type.

- Android: `android/apps/jobs` (`com.cocoparrot.jobs`). Web: `https://jobs.cocoparrot.com`. Worker: `workers/jobs`
  (part of `workers/coco`, tables `jobs_*`, R2 `coco-jobs`). Sign-in is Coco Auth, app id `jobs`.
- Built so far: Profile, Jobs, Control, the Agent API, Today, Research, Write, CV PDFs, notifications. **Not built yet** (the last
  step of the spec, after the first real application): email, Mail work, calendar.
  The types that belong to it (`reply`, `confirmed`, the Emails filter) exist and stay empty.
- Everything is under `/api`. JSON in and out, camelCase. Times are epoch milliseconds, dates `YYYY-MM-DD`, months
  `YYYY-MM`, ids UUIDs. An activity's id is a number. A field a request may not have is refused (400), never ignored. Errors are `{ "error": "<plain words: what is wrong and how to fix it>" }`.

## Who may call

| Caller | Credential | May |
|---|---|---|
| Owner | a Coco Auth **session** opened for `jobs` (Bearer from the phone, cookies on the web) | everything |
| Agent | its own `ck_` key, made in Control | what its rights allow |
| Anyone else, and an API key of the owner's own user | | 403 |

An API key never acts as the owner. An agent is one Coco Auth agent user with one key; its rights are kept here
(`agents`), at least one. Its name is what history shows, so no two live agents share one and none is called `owner` or
`system`. Revoking revokes the key in Coco Auth.

**Rights:** `search` (find jobs and save them), `work` (all the work there is: judge, research, write, message; "Work"), `manage`
(change what the owner can, except what follows; includes `search`). One agent may have all of them.

**Every agent key, whatever its rights, reads** the search, the jobs and the whole profile (`GET /profile`), also entries
that are kept off CVs.

**No agent key, whatever its rights, can:**
- mark a job submitted (or undo, or change, the application of a submitted job), or send anything. A job that was
  submitted it can only set to `interview`, `offer`, `rejected` or `closed`;
- change whether an entry may be on a CV (`onCv`), or put one that may not on a CV;
- edit or delete material (only add), or change owner-written text: bullets with author `owner`, intros. What an agent
  writes always has author `ai`; only the owner's rewrite turns it into `owner`;
- see or set an entry's `reference` person (when it changes the entry's `data`, the one the owner wrote stays);
- delete an entry that holds what it couldn't delete one by one: material, documents or bullets the owner wrote;
- see the history of the profile, undo, see Today, phones or documents' files, manage agents, or read the settings.

## Objects

Text in which nothing can be seen (spaces, control and formatting characters only) is no text: left out where a field is
optional, refused where it is needed.

**Basics** `{ name, email, phone, location, links: [{label, url}], visa, earliestStart, intros: [{id, label, text}],
skillGroups: [{id, name, items: [{id, name, icon?}]}], languages: [{id, language, level}], photo }`. `photo` names the file of the photo for CVs, `""` while there is none (see "The photo").
`level`: `A1 A2 B1 B2 C1 C2 native`. Links must be http(s). `visa` and `earliestStart` are free text ("one month after
signing"). `PUT` replaces `links`, `intros` and `skillGroups` as a whole; what is new may
bring its own client-made `id`, what is kept must keep its id: resumes refer to it. `icon` is a name at simpleicons.org.

**Entry** `{ id, type, onCv, data, createdAt, updatedAt }`; with details also `material`, `bullets`, `documents`.
`onCv`: whether it may be on a CV; the owner decides, an agent says it only for an entry it adds. `data` by type
(everything optional except the first field):

Fields that aren't set are left out, except `end`, which is `null`.

| type | data |
|---|---|
| `job`, `volunteer` | `organization, about` (what it is)`, title, start, end` (months; `end` null = now)`, weeklyHours` (number)`, location, summary, reference, logo` |
| `project` | `title, status` (`idea`/`in_progress`/`shipped`)`, links: [{label, url, kind?}]` (`kind`: `source`/`live`/`other`)`, summary, note` (beside the title)`, tags: [names], users, logo` |
| `education` | `degree, field, school, location, start, end` (a month or only a year)`, certificate` (`none`/`expected`/`received`)`, notes, coursework: [names], logo` |
| `writing` | `title, link, date, logo` |

`logo` is an https address of a picture. `summary` and intros are texts only the owner writes; agents read them. In them and in
bullets the owner may mark words for the website: `**words**`, or `**words**{hl}`, `{ul}`, `{circle}`, `{b}`. The marks are kept
and sent to the website as typed; a CV shows the words without them.

`users` and `reference` are free text. An empty field is left out or null. `PUT` replaces `data` as a whole.

**Material** `{ id, entryId, text, addedBy, source: {repository?, commit?, link?}|null, createdAt, updatedAt }`.
`entryId: null` is general material about the owner; agents that read the profile see it. `addedBy` is `owner` or the
agent's name. An agent sending the same text for the same entry again gets its first answer again and nothing is added,
also when the owner has since edited, moved or deleted that material (the answer doesn't say so).

**Bullet** `{ id, entryId, text, author: ai|owner, draft, sources: [material id], skills: [..], angle, createdAt, updatedAt }`.
`sources` lists only material that still exists and the caller may see.

**Document** `{ id, entryId, name, mime, size, createdAt }`.

**Job (list)** `{ id, title, company, location, salary, status, statusReason, verdict, verdictLine, priority, postedOn, createdAt, needsDetails, url, submittedAt,
interviewed }`. `priority`: 1 (last) to 5 (first), or null, which counts as 3. `interviewed`: its application got as far as an interview, whatever came of it.
`needsDetails`: its company, title or posting isn't known yet (then `""`), because the owner added a bare link or text.
**Job (full)** adds `source, language, visa, deadline, posting, reasons, foundBy, run: {id, purpose}|null, notes, research:
{product, stack, news, funding, blog, github, contactsNote, researchedAt}|null, contacts: [{id, name, role, link, facts, matching, own}] (`own`: kept by the owner on this job, first; else
found by research for the company), cv, answers,
followUpAt, nextStep` (one sentence), `items` (its open Today items; owner only), `activity` (newest 30; owner only).
`cv`: `{ headline, intro, sections, entries: [{ id, heading, bullets: [Bullet], coursework? }], skillGroups: [{id, name, items}], photo: no|yes|missing, letter, mail: {to, subject}|null, pdf: {hash, size}|null, pdfLater: {soon, says}|null }`.
`photo`: whether it is made with the owner's photo; `missing` when it should be and there is none yet.
`letter`: the cover letter, for the owner with their name under it; "" for none, and for an agent also when material it rests on is gone.
`mail`: this application goes out as a mail, and `letter` is its text ("By mail").
`pdf` is null while there is no file that is up to date. `pdfLater` says why, for the owner; with `soon` it comes by itself, and the app looks again. Of a job that was sent, `entries` show the profile as it is now;
what was sent is the file.
Answer: `{ id, question, text, author: ai|owner|basics, draft }`. **Note** `{ id, text, addedBy, waiting, createdAt, updatedAt }`
(`waiting`: the owner wrote it and Coco hasn't read it yet, see "Talking to Coco"); an agent
sending the same note for the same job again gets its first answer again. `contactsNote` says why there are fewer than two
contacts, else `""`.

**Run** `{ id, agent, key, purpose, openedAt, closedAt, looked, found, skipped, problems }`: `agent` is its name, `looked` and
`found` are numbers, `skipped` a list as sent when closing, `problems` text; these four are null while it is open.

**Statuses:** `found skipped shortlisted preparing ready submitted interview offer rejected closed`.

## Owner endpoints (`manage` too where marked M)

A create answers `201` with the object itself, a change the changed object, a delete `{ ok: true }`, unless said otherwise.

| | |
|---|---|
| `GET /me` | `{ user: {id, username}, agents: n, assisted, ai, files }`, `n` = agents that aren't revoked; `assisted`: whether Coco or an agent works here; `ai`: whether the server has Coco AI; `files`: whether it keeps any |
| `GET /profile` | `{ basics, entries: [Entry without details + counts {material, bullets, documents}], general: [Material] }`. Every agent gets the same with `material` and `bullets` inline instead of `counts` |
| `PUT /profile/basics` M | any subset of the fields (not languages; intros are the owner's only) → Basics. `intros`, `skillGroups` and `links` replace the whole list; what has no `id` gets one |
| `POST /profile/languages`, `PUT`/`DELETE /profile/languages/:id` M | `{ id?, language, level }` |
| `POST /profile/entries` M | `{ id?, type, onCv, data }` |
| `GET`/`PUT`/`DELETE /profile/entries/:id` M | with details; PUT `{ onCv? (owner), data? }`, `data` whole (a field left out is cleared) |
| `POST /profile/material` M, `work` | `{ id?, entryId\|null, text, source? }`, text up to 50 000 characters. `source` is an agent's |
| `PUT`/`DELETE /profile/material/:id` | `{ text?, entryId? }`, `entryId: null` makes it general |
| `POST /profile/bullets` M | `{ id?, entryId, text, skills?, angle?, sources? }`; an agent's must cite `sources`: material of the same entry or general material |
| `PUT`/`DELETE /profile/bullets/:id` M | `{ text?, skills?, angle? }`; the owner editing the text of an `ai` bullet makes it theirs |
| `POST /profile/entries/:id/documents?name=&id=` | the file as the body, with its Content-Type; up to 20 MB. `&id=` as in other creates |
| `GET`/`PUT`/`DELETE /profile/photo` | the photo for CVs, owner only: a JPEG as the body, up to 2 MB and at least 300 pixels on each side → `{ photo }` |
| `GET`/`DELETE /profile/documents/:id` | the file (always as a download) |
| `GET /resumes` (any key), `POST /resumes`, `PUT`/`DELETE /resumes/:id` M | see "Resumes" |
| `GET /resumes/:id/cv.pdf` | the resume as a file, made now; 409 when there is nothing on it |
| `GET /jobs?filter=active\|running\|collected\|submitted\|skipped\|closed\|all&q=&cursor=` M, `judge` | `{ jobs, next, counts }`, 50 a page, newest found first; `active`: the highest priority first, then the newest. `active` (when left out): found to ready. Of those not at an end, `running` has the ones whose application is begun (`preparing` with a CV) or further, the nearest to an end first, and `collected` the others, the highest priority first; `submitted`: also interview, offer; `closed`: also rejected. `q` looks in title, company, location and address, however they are spelled. `counts` is `{running, collected, active, submitted, skipped, closed, all}` of what `q` finds |
| `POST /jobs` M, `jobs` | see "Saving a job" |
| `GET /jobs/:id` M, `judge` (others see jobs through their work) | |
| `PUT /jobs/:id/priority` M, `judge` | `{ priority }` → `{ id, priority }`; 409 for a job that isn't active |
| `PUT /jobs/:id` M | any subset of title, company, location, salary, language, visa, deadline, postedOn, url, posting → Job. 409 for another job's address, and for another company while it is being researched (`shortlisted`). The owner also `submittedAt` (not null, not in the future; 409 before it was sent) and `followUpAt` (null: never; 409 unless `submitted`, `interview` or `offer`) |
| `POST /jobs/status` M | `{ ids: [..100], status, reason? }` → `{ changed }`: all of them or, when one can't have it, none. Jobs that have it already don't count |
| `POST /jobs/:id/submitted` | `{ submittedAt?, followUpAt? }`: the owner sent it → `{ ok: true }`. Left out: now, and a week later; `followUpAt: null`: no reminder. The body may be `{}` but not missing |
| `POST /jobs/delete` | `{ ids: [..100] }` → `{ ok: true }`: all of them, or none. A deleted job is closed, what waited for it ends, its address is free again, and nothing reads it any more |
| `POST /jobs/:id/people` | `{ id, name, role?, link?, facts? }` → the person. `PUT /people/:id` takes any of the fields, `DELETE /people/:id` removes one |
| `GET /reminders` | `{ jobs: [{ id, title, company, url, deadline, followUpAt }] }`: the days to come that Coco Cloud on the phone rings for. `deadline` only of jobs not sent, and only while no agent is connected |
| `POST /jobs/move` | see "Jobs from the phone" → `{ ok: true }` |
| `GET /jobs/:id/cv.pdf` | the exact file: the one that was sent, else the one that would be sent now. 409 saying what is missing while there can't be one, 404 when none was sent from here |
| `POST /jobs/:id/notes` M, any right | `{ id?, text }` → Note. The owner's is a message to Coco, and mostly answered when this returns ("Talking to Coco"); while no agent is connected it is only a note. `PUT { text }`/`DELETE /notes/:id` (agents: only their own notes, `manage`) |
| `GET /chat` | `{ chat: [Exchange] }`, the last 100, oldest first; see "Ask Coco" |
| `POST /chat` | `{ id?, text }` → Exchange, once Coco has answered (up to 100 seconds). The same `id` again answers what became of it; 409 without AI |
| `GET /today`, `POST /today/:id/…` | see "Today" |
| `GET /activity?filter=all\|runs\|found\|skipped\|emails\|errors&job=&run=&before=` M | `{ activity: [{id, at, actor, action, kind, summary, jobId, runId, canUndo, undoneAt, before?, after?}], next }`; 50 a page, newest first, `next` is the `before` of the next page. `actor` is `owner`, `system` or the agent's name. `before`/`after` for the owner only; an agent sees only what is about jobs, companies, notes, work, runs and the search, and never `canUndo` |
| `POST /activity/:id/undo` | `{ activity }`, the new row |
| `GET /search` (any key) | `{ searches, sources, companies, avoid }`; the owner also gets `payHints: [{ country, pay, about }]`. A search is `{ id, title, kinds, workplace, countries, pay, languages, sponsor, note, enabled }`: `title` is the owner's name for it, empty when it has none; `kinds`, `countries` and `languages` are lists of texts, empty for any; `workplace` is `any`, `remote` or `on_site`; `pay` is null or `{ amount, currency, per }`, `per` being `year`, `month` or `hour`. A job fits when it fits one search whole |
| `PUT /search` M | any subset of the lists that hold for every search: `{ sources, companies, avoid }` |
| `POST /searches` M, `PUT`/`DELETE /searches/:id` M | a search; PUT takes any subset. `enabled: false` keeps it, and leaves it out of the guide and of what the judge gets |
| `GET`/`POST /agents`, `PUT`/`DELETE /agents/:id` | `{ name, rights }`; POST answers the key once: `{ agent, key, briefing, mcp }`, `mcp` being how to connect an MCP client with this key, `briefing` one text to give to the assistant: what Coco Jobs is, the address, the key, how to begin and the guide for its rights. GET answers `{ agents: [{ id, name, rights, createdAt, lastSeenAt, revokedAt }] }`, PUT the changed one, DELETE revokes |
| `GET`/`PUT /settings` | `{ websiteUrl, mailDomain, guideText, cocoWorks }`; PUT takes any subset. `cocoWorks`: see "Coco works"; 409 to turn it on without Coco AI. `mailDomain`: see "Names" |
| `GET /connect` | `{ address, ways: [{ title, steps, command? }] }`: how an assistant is connected to the MCP server |
| `GET`/`PUT /website-hook`, `POST /website-hook/send` | `{ url, secret, sentAt, problem }`; PUT takes `{ url }`, `""` ends it and forgets the secret. See [`WEBSITE.md`](WEBSITE.md) |
| `GET /guide` | what agents read; the owner may add `?agent=<id>` to see it as that agent; without it, as a key with every right |
| `GET /devices` | `{ devices: [{ id, name, lastSeenAt, transport }] }`, `transport`: `unified`, `socket`, or `none` (it gets no notifications) |
| `POST /devices` | `{ installationId, name, push: { transport, token? } }` → `{ deviceId, pushTransports }`: what this server can do. Also how the phone tells another choice |
| `DELETE /devices/:id` | removes the phone and ends its sign-in; also how the app signs itself out |
| `GET /push/socket` | the WebSocket of a phone that chose `socket` (docs/SHARED.md §5); only for its own session |
| `POST /test-push` | a test notice to every phone → `{ devices }`, how many it went to |

Creates take an optional client-made `id` from the owner's apps: sending it again answers the row that exists, so a
retry never adds twice (`200` instead of `201`; 409 when it was deleted since). From an agent an `id` is refused. Making an
agent takes no `id`: its key can only be shown once.

Two changes at the same time never overwrite each other silently: the later one gets 409 "changed since then" when it
touches the same field.

**What a change answers.** Creating or changing something answers it as it is now, bare, in the shape of "Objects"
(`Basics`, `Language`, `Entry` with details, `Material`, `Bullet`, `Document`, `Job` full, `Note`, `Search`, `Settings`,
`Agent`), except where another answer is written above. Deletes and everything else answer `{ "ok": true }`.
Lists are wrapped in their name (`{ agents: [..] }`, `{ devices: [..] }`). `GET` of one thing answers it bare.

**`X-Activity`.** For the owner, every answer to a change carries this header with the number of the `activity` row it wrote
(`X-Activity: 123`; several are separated by commas, newest last), when that row can be undone. The apps offer "Undo" with
it (`POST /activity/123/undo`). It is left out when nothing changed. Undoing answers with the header of its own row.

## Undo

Every change writes one `activity` row in the same batch as the change itself, with the changed fields `before` and
`after`: flat, by API name, an entry's `data` fields next to `onCv`, plus `deleted` when a row was added, deleted or
came back. A change that changes nothing writes none; phones and "last seen" aren't changes. Undoable (`canUndo`): edits, adds and deletes of basics, languages, resumes, entries, material, bullets, documents, notes,
form answers (until the job is sent), searches and their lists, settings and job fields, job status changes, people, and adding (by the owner) and deleting jobs. Deleting only marks a row deleted, so undo brings it back
(an entry comes back with what was in it).

Activity ids are numbers, newest highest; `next` is the `before` of the following page, or null. One row alone is the first
row of the page before its id plus one (`GET /activity?before=124` starts with 123).

Undo puts `before` back only when the fields still hold `after`; otherwise 409 "changed since then". It writes its own
activity row (action `….undo`; it can be undone in turn: `….redo`) and marks the first `undoneAt`. Undoing twice is 409, and so is
putting something back into an entry that is deleted. An add that was edited since is undone by deleting it. Undoing a status change goes through the same
rules as changing the status; what the worker does by itself (a job becoming ready, or going back to preparing) isn't
undone. Undoing a rewrite makes the bullet or answer a draft again and reopens its item, unless its job has been sent;
a `ready` job goes back to `preparing`, without new Write work. Deleting the material that an answer became asks its question again. `submitted` is not
undone but changed to another status.

## Resumes

The profile holds the facts; a resume is a selection from them, by id:

`{ id, general, name, path, headline, introId, sections, entries: [{ id, title?, bullets: [ids], coursework?: [names] }],
skillGroups: [{ id, name?, items: [ids] }], alias, email, updatedAt }` (`alias` and `email`: "Names", read only)

- `headline` is the title under the name. `title` and a group's `name` are other words than the profile's, for this resume.
  `coursework` left out: all of it. Another wording of a bullet or another intro is one more bullet or intro in the profile.
- `sections` is the order, of `intro, experience, projects, volunteering, education, writing, skills, languages`. What is chosen is
  shown also when its section isn't named; the languages only when it is.
- It takes only what may be on a CV: entries with `onCv`, bullets by `owner`. What is deleted or kept off CVs later is left
  out while it is, and dropped from the list when that list is saved the next time.
- One resume is `general`: always there, first in the list, not to be deleted, with the path `/`. The CV of a job starts from
  it. Any other may have a `path` (`/backend`): then it is a page of the owner's website (`WEBSITE.md`). A path is used once.
- PUT takes any subset of `name, path, headline, introId, sections, entries, skillGroups`; a list replaces the old one.

## Names

Every application, from when Write takes it, and every resume but the general one has a name of its own: `jh-` and a harmless
word (`src/cv/names.ts` has some 330; two words when all are taken). It never changes and is never given twice (table `names`).

- With `mailDomain` set, its address is `<name>@<mailDomain>`: on the CV, in form answers with `basics: "email"`, in the claim of
  Write (`email`) and on its web page. Coco Mail or whatever serves that domain has to accept every address beginning with
  `jh-`. Without `mailDomain`, and on the general resume, it is the email of Basics.
- Its page is `/<name>` on the owner's website ([`WEBSITE.md`](WEBSITE.md)). While the website is told, the CV of an application
  links to it, and a resume with a `path` to that path; otherwise they link to `websiteUrl`.
- `cv` of a job has `alias` (the name), `email`, `website`; a resume has `alias` (null for the general one) and `email`. The search
  of `GET /jobs` finds a job by its address.
- A CV that was sent stays the file it was, whatever changes later.

## Statuses and what they start

Any status can become any other, with an optional reason (a skip by an agent must have one). A job that `needsDetails` can't
be `shortlisted`, `preparing` or `ready` (409). Setting one:

| To | Does |
|---|---|
| any | cancels the job's waiting/claimed/failed work, open to-dos and follow-up timer that belong to a stage it is no longer in |
| `found` ("Bring back") | Judge work. A job that is judged and known well enough goes on to `shortlisted` instead: a verdict isn't asked for twice, nor approved |
| `shortlisted` (what the verdict `apply` does) | company researched in the last 30 days: straight on to `preparing`; else Research work for the company (failed Research work of it starts over) |
| `preparing` | Write work |
| `ready` | needs a CV with nothing open; the PDF is made and a Submit item created. Otherwise 409 saying what is missing |
| `submitted` | owner only. Freezes the CV file and answers, creates a Message item per contact and Message work to draft them, starts the follow-up timer: 7 days, or the day the owner chose |
| `interview` | a Prepare item; ends the follow-up timer, until the owner sets another day. By an agent: also an `interview` update |
| `rejected` | by an agent: a `rejected` update |
| `skipped`, `offer`, `closed` | nothing more |

Changes are guarded (`WHERE status = <what was read>`): two at once cannot both take effect.

`submittedAt` stays when the job goes on (interview … closed, also skipped) and is cleared when it goes back to `found`,
`shortlisted`, `preparing` or `ready`: then it wasn't sent. In history a change of status is `{ status, statusReason }`, plus
`submittedAt` when that changed; one to `submitted` has no `before`. A posting is in history by its SHA-256, not its text.

## Saving a job

Required from agents: `url, company, title, location, posting` (the full text)`, source`. Optional: `postedOn, salary,
language, visa, deadline, runId`. The owner needs to send only one of `url`, `posting`, `title` and `company`: the job is then `needsDetails`, and
Judge must return the missing `details`. Unknown facts are the word `unknown`, never a guess;
`salary`, `language` and `visa` are `unknown` when an agent leaves them out, `company`, `title` and `posting` can't be. Agents
without `manage` get `job` in the shape of the list.

`201 { job, duplicate: false }`, or `200 { job, duplicate: true }` when the same job is there already: the same URL
(host lowercased, `utm_*`, `gclid`, `fbclid` and a trailing slash ignored) or, without a URL, the same company, title and
posting (what the owner's bare text doesn't say yet makes no difference). The owner's app repeating its own `id` gets
`duplicate: false`. Only exact duplicates are dropped; everything else is the agents' to judge. Every new job gets Judge work.

### Jobs from the phone

Without a server the app keeps jobs on the phone alone, in the shapes and statuses of this document (`found submitted interview
offer rejected closed`, read as Saved, Applied, …). After signing in it sends them here one at a time with `POST /jobs/move`, and
lets go of each once it was answered; what is refused stays on the phone, and the Jobs tab says why. Nothing may be lost:

- the body is the job: `id, title, company, location, salary, language, visa, postedOn, deadline, url, posting, status,
  statusReason, createdAt, submittedAt, followUpAt, contacts: [{id, name, role, link, facts}], notes: [{id, text, createdAt}],
  history: [{at, summary}]`. No fact is needed. Sent again, it is there once;
- its notes keep their dates and count as heard: Coco doesn't answer them. Its contacts become the job's own people,
  which research never touches. Its history becomes `activity` rows that can't be undone;
- a saved one starts work as an added one does;
- a job with the same address that is here already stays as it is; what the phone had goes onto it as notes.

### The form

`form` is what the application form asks for: `[{ question, required, options, max }]`, every field in its order and words. The agent that finds a
job opens its form and sends it along; `"unknown"` says that it couldn't see it (stored as `''`, read as `null`), `[]` that there is none.
`PUT /jobs/:id/form { form }` (right `search`) adds it to a job that is there already. While jobs that can still be applied to
have none and nobody looked, the guide of searching agents begins their run with them, the best 25 at a time.

Write answers the form's questions (`src/jobs/form.ts`): a choice is one of its options and a text no longer than its `max`, or the result is
refused. A form that comes after the application was written, and asks for more than the usual details, has it written anew. The `submit`
item has the `answers` in the order of the form, `left` (what nobody answered, for the owner) and `formSeen`.

## Work

One agent does everything, and needn't know what there is to do: it asks `POST /work/next`, does what it gets, hands it in and asks
again until nothing is left. Which work that is, is decided here (`src/work/claims.ts`), not by the agent.

`POST /work/next` → `{ kind, how: { about, gives, result, example, rules }, rules` (the owner's `guideText`)`, …what all pieces share, work: [{ id, claim,
expiresAt, lastProblem?, …what this piece needs }], left, then }`. `then` says in words how to go on. With nothing to do: `{ kind: null, work: [], left: 0, then }`.
`POST /work/:id/complete { claim, runId?, …result }`. `POST /work/:id/release { claim, problem? }`.
Only agents call these.

- A batch has one kind: up to 5 jobs to judge, 3 companies to research, 1 application to write, or the messages of 1 job (`BATCH`).
- What the agent has and hasn't handed in comes first, with the same claims: asking twice is safe, and one that lost its
  thread gets it back.
- The order: messages for what was sent; applications that the owner answered or said something about; new applications; research for jobs of priority 4 or 5
  (`WRITES_FROM`); judging; new applications for other jobs; other research. In each the highest priority first, then the freshest job (by `postedOn`, else when it was found);
  what failed before comes last.
- For a job of priority 4 or 5 a new application is written however many are with the owner already. For the others only while fewer than 10
  (`AHEAD`) are there to go through: so there is always a next one, and none grows old unread.
- A claim lasts 2 hours. Another agent never gets what is claimed.
- An expired claim or a release is a failed attempt. After 3 the work is `failed` and a `failed` update is made, with
  "Try again" (`POST /today/:id/retry`), which starts over.
- A refused result (400) isn't an attempt: fix it and complete again. Completing twice answers the first result again.
- Completing answers `{ job: {id, verdict, status} }` (judge) or `{ company: {id, name}, jobs: [{id, status}] }` (research).
  Write answers `{ job: {id}, drafts: [{key, id}] }`, Message `{ job: {id}, messages: [{id}] }`. Releasing twice counts once. Giving work out writes no activity; a result and a failed attempt do.
- Expiry is noticed on every read of work and by the cron (every 10 minutes).

| Kind | Next gives | Complete takes |
|---|---|---|
| `judge` | `job` with posting, notes and `missing` (what of company, title, posting isn't known), `search`, `profile`, `companyJobs` (the company's other jobs, as in the list), `record` `{ sent, waiting, interviewed, offers, rejected }` | `{ verdict: apply\|skip, line` (one line)`, priority` (1–5, not for skip)`, reasons: [1+], details? }`. apply → `shortlisted`; skip → `skipped` with the line as reason. The owner approves nothing. `details` may add any fact that isn't known yet, never replace one, and must have what is `missing` unless the verdict is skip |
| `research` | `company` {id, name}, `jobs` (those waiting for it) with posting and notes, `profile` | `{ product, stack, news, funding, blog, github` (each text or `unknown`)`, contacts: [{name, role, link, facts, matching}], contactsNote? }`: 2–3 contacts, fewer only with a `contactsNote` saying why. Then every `shortlisted` job of the company moves to `preparing` |
| `write` | `job` with posting and notes, `research`, `contacts`, `profile` (cv entries, material, bullets, basics), `resumes` (the general one first: what `headline`, `sections` and `skillGroups` are when the CV leaves them out), `ownAnswers` (earlier owner-written ones: {question, text, sources}; none that rests on material the agent may not see), and of earlier rounds for this job `previousCv` (else null), `previousAnswers` ({question, text, author}), `asked` (what the owner was asked: {question, answer}; `answer` is null when it was dismissed or isn't for agents) | `{ cv: { headline?, introId?, sections?, entries: [{ id, bullets: [bullet id or draft key], coursework? }], skillGroups?, photo? }, letter: { text, sources, max }, mail: { to, subject }|null, drafts: [{ key, entryId, text, sources, skills?, angle? }], answers: [{ question, basics: "<field>" } or { question, text, sources }], questions: [{ question, why, entryId? }] }` |
| `message` | `job` with posting and notes, `people` to write to ({id, name, role, link, facts, matching}), `research`, `cv` (what was sent, with its letter), `profile`, `ownMessages` (the last 10 the owner wrote) | `{ messages: [{ id, text, sources, reach }] }`: one for each of `people` ("Messages") |

**Judge** is where the memory is: agents that add jobs know nothing of what was there before, Judge sees every job and what
came of it. Its rules ask it to look at the company's other jobs and at similar ones, to go by what led to interviews
(without reading a success rate out of a handful of applications), and to set the priority against the other active jobs.

Research belongs to the company and is used for 30 days; the next job that needs it later creates new Research work.

### Coco works

With `cocoWorks` on, the cron has Coco do the work every minute (`src/work/engine.ts`): it takes pieces one by one as an agent does, with the
same claims (its own last 11 minutes), order, rules and checks, and goes on for 4 minutes. The run of the next minute works beside it, up to
3 pieces at a time (`AT_ONCE`). So what the owner says or saves is worked on within a minute, and its answer is on Today some minutes later.

- One piece is one run of `runAgent` with the model of the feature `work` (`docs/ai/API.md`). It has `search_web` and `read_page`, Judge also
  `list_jobs` and `read_job`. `hand_in` completes the work; a refused result goes back to the model, up to 6 times.
- Before a job is judged or its first application written, its page is read. When the site says that it is gone, or its words say that the job
  is closed (quoted, and checked against the page), the job becomes `closed`. The owner can undo that.
- When the AI can't be asked (used up, off, away), the piece waits again without a lost attempt and Coco rests: until the service says, at most an
  hour. Anything else that goes wrong is an attempt.
- Every piece of work holds its own place in the queue, so asking for the next one reads that one ([`DATA.md`](DATA.md)).
- `GET /today` has `coco`: `{ doing: [text], left: n, rests: { until, why }|null }`, or null when Coco doesn't work here.
- Off for a new server; the switch is in Settings. An agent that asks for work gets some as before: nothing is done twice.

### Talking to Coco

What the owner writes on a job (a note of theirs) is said to Coco. `src/jobs/talk.ts` has the model read it, with the job, its CV,
what was said before, the applications that are written and not sent, the rules and the titles of the profile's entries; then, in one
batch with the answer (a note by "Coco") and only once per note, it does any of these:

- `redo`: applications are written anew (Write work is put back; one being written is begun again), by Coco within minutes, or by the agent that does the work, when it works next. Never one that was sent.
- `rules`: a sentence is added to `guideText`, which comes with every piece of work. The owner changes it in the settings.
- `facts`: material by Coco, at an entry or general.

All of it is history that can be undone. Nothing else is in its power: what the owner has to do themselves, it says where. The request
waits up to 15 seconds for the AI. What wasn't heard then, the cron tries every minute, for an hour; then Coco says that nothing was
done. A changed note isn't read again, and notes by agents are never instructions.

### Ask Coco

The talk about everything: "Ask Coco" at the top of Today and Jobs in the app, `/chat` on the web. Only the owner's session has it, and
only a server with AI. Exchange: `{ id, said, reply|null, doing, did: [Activity], jobs: [{id, title, company, status}], createdAt }`;
`reply` is null while Coco is at it, and `doing` says what it is at.

- `src/chat/chat.ts` runs `runAgent` with the model of the feature `assistant`: with what waits on Today, the counts, the application
  record, the rules, the profile's entries and what was said before. `src/chat/tools.ts` has what it can do: look through all the jobs and their
  postings, read one, set statuses and priorities, have applications written anew, change a job's facts, do what is on Today, keep
  rules and facts, change the searches, undo. At most 16 tools, as Coco AI takes no more in one step.
- It acts on the owner's word and with their powers (`onTheirWord()`), but every change is history by "Coco", can be undone and is listed
  under the answer (`did`). It never sends anything to anyone: "submitted" is only what the owner says that they did.
- `write_anew` leaves a note on the job that begins with "You asked:", which Write takes as the owner's words.
- What is cut off (the request ended, the worker restarted) the cron goes on with within a minute or two; after 15 minutes Coco says that it was
  interrupted. What it did until then stays listed.

## Writing rules (enforced)

1. Bullets the owner wrote first, then another version by the owner (the guide asks for it).
2. The owner's bullets are preferred, but a job may have as many drafts as it needs. Every draft must be on the CV, under its entry.
   A bullet by an agent may only be used when it was drafted for this very job.
3. Every draft cites existing material of the same entry or general material. No source: refused.
4. A draft becomes a Rewrite item. The PDF only ever holds bullets with author `owner`. The rewrite must differ from the draft by more than
   spaces. Typos in what the owner writes (a rewrite, a bullet) are put right as it is saved, and nothing else in it:
   Coco AI names them, and `src/profile/proofread.ts` takes only what is as small as a typo or sounds alike: the AI is told that the text was dictated, and gets the name of what it is about and the draft it replaces. Without the AI it is kept as typed.
5. A question the material doesn't answer becomes an Answer item. The answer becomes new material of the entry it is about, or general: Coco AI decides which (`src/profile/filing.ts`), never the owner. When the AI can't say within 10 seconds, it is the entry the question named, or general.
   Its text is the question, an empty line and the answer. When a job's Answer items are all closed and at least one was
   answered since the last Write work was claimed, new Write work is made with them. The same question (however it is
   spelled) is never asked twice for a job.
6. Only entries with `onCv`. When one is taken off CVs, unsent CVs drop it.
7. A CV is the stored selection. The worker renders it to PDF, and the file submitted is kept unchanged. A job marked
   submitted while something in its application is open has no file. Undoing the step back from `submitted` brings back
   the file that was sent then, or none when it was submitted again since.
8. A new round replaces the CV and the agents' answers. What the owner answered stays, and an answer to the same question
   is left out. Drafts that aren't on the new CV lose their Rewrite item.

Form answers copied from Basics (`name, email, phone, location, visa, earliestStart`, when filled in) are ready at once and
follow the Basics until the job is sent. Any other text is a draft: a Rewrite item, which the owner may
rewrite or accept as it is.

Every application has a cover letter (`letter` of a result of Write), whether or not the posting asks for one: a form often does when the
posting doesn't say so. It isn't a draft to be accepted and holds nothing up: the owner reads it on the Submit item, where it is copied from.
With `letter.max` (the form's limit, from the owner's rules or notes or the posting) the worker counts the characters, the name
included and a new line as two, and refuses a longer one. A result without a letter is refused. A new round replaces it.

**By mail.** Where one applies by mail (`form` is `[]`, or the posting says so), the result has `mail: { to, subject }`, and the letter is the whole text
of that mail, with what the posting asks for in it. `to` is `""` when the address isn't said anywhere. A job whose form is `[]` needs `mail`, or null in so many words.
The Submit item then has the address, the subject and the text, no details for a form, and the app hands all of it with the CV to the owner's mail
app, where they send it. Coco Jobs sends no mail itself and needs no access to theirs.

A job is `ready` by itself when its CV has no `ai` bullet left, no `ai` answer, no open Answer item and no open Write
work. Editing one of its bullets, intros, entries or basics before it is submitted makes the PDF anew. When
something opens again (or its PDF can't be made any more) a `ready` job goes back to `preparing` by itself. All this is
checked after every change, also when the phone that made it is gone meanwhile, and by the cron every minute.

### Messages

Once an application was sent, each contact of the company is somebody to write to: a `message` item, which has the message to them
(`messages`, same id). An agent drafts all those of a job as one piece of work, `message`: at most 300 characters (the worker counts;
a note with an invitation on LinkedIn holds no more), with existing material as `sources`, and `reach`, where the person can be written
to: a web address, a mail address, or `""`. The owner says it in their own words (`POST /today/:id/write { text }`, typos are put right as
in a rewrite), as often as they like: the item stays until they say that it went out (`done`). Nothing waits for the draft: they may write
or send one before. The work is there exactly while an open item has neither a draft nor words (`syncMessages`).

## Today

Today is the owner's inbox: **everything that waits for the owner is an item here**, and nowhere else is anything asked of
them. A new step that needs the owner gets an item type of its own, with everything needed to do it; a step the owner needn't
take isn't asked for at all. While neither Coco nor an agent works here, `rewrite`, `answer`, `quiet` and `failed` are left out; they stay open.

`GET /today` → `{ top: [Item], todo: [Item], updates: [Item], coco }`.
Item: `{ id, type, section, job: {id, title, company, url}|null, title, why, createdAt, data }`; `title` says what is needed in
one line, `why` the reason, `data` is everything required to do it:

| type | data | actions (`POST /today/:id/…`) |
|---|---|---|
| `rewrite` | `kind: bullet\|answer, draft, sources: [Material], entry?, question?` | `rewrite { text }`, `accept` (answers only), `drop` |
| `answer` | `question, reason` | `answer { text }` → `{ ok, entryId }`, `dismiss` (not needed) |
| `submit` | `url, details: [{name, text}] (name, this application's email, phone, location, links; none with `mail`), pdf, pdfLater, letter, mail, answers: [{question, text}], deadline` | (`POST /jobs/:id/submitted`) |
| `message` | `contact: {name, role, link, facts, matching}, draft, sources: [Material], reach, words` (the owner's; `""` until then)`, drafting` (an agent does it next) | `write { text }` (the item stays), `done`, `dismiss` |
| `followup` | `submittedAt, contacts` | `done`, `dismiss`, `later` (again in a week) |
| `deadline` | `url, deadline` | `dismiss` (closes the job: not applied), or `POST /jobs/:id/submitted` |
| `offer` | | `accept`, `decline`; both close the job |
| `prepare` | the job page is the brief | `done` |
| `rejected`, `confirmed`, `interview`, `quiet`, `failed` | `text` (what was said about it; `""` when `title` and `job` say it all) | `done` ("Got it"); `failed` also `retry` |

- `top`: `submit` (the owner's decision: what is ready to send leads), then `reply`, `prepare`, `offer` and `deadline`, shown before the rest.
- `deadline` and `offer` aren't kept anywhere: they are worked out from the job when Today is read (`src/today/due.ts`; id `deadline:<job>`),
  a deadline from 3 days before, and only while neither Coco nor an agent works here. Its `title` counts days by UTC; the app says it by the phone's day.
- `todo`: all of them, so that one the owner doesn't feel like doing holds back nothing. What they need is read once for the
  whole list: the number of queries doesn't grow with it (`readFor` in `src/today/read.ts`).
- Rank: `submit`, all of `answer`, all of `rewrite`, then `message` and `followup`. In each the highest priority first, within one the freshest posting
  (posted date, else when it was found). Message and follow-up items count from the day of submitting.
- `updates`: newest first, `rejected` last.
  An item that is reopened is back in its place.
- Doing an item twice in the same way answers the same; anything else about an item that is done or gone answers 409, an
  action that isn't for its type 400, an unknown id 404. `drop` deletes the draft. Only `rewrite`, `write` and `answer` take a body.

Notices (`kind=notice`; how they reach the phone: [`docs/SHARED.md`](../SHARED.md) §5): one per event, not per item: text to write for a job, a job ready to submit (of these at most one in 2 hours, unless it was written anew), a follow-up due, work
that failed, an agent gone quiet, a CV whose PDF can't be made (once per problem). `kind=sync` otherwise never.

**Quiet agents.** An agent that opened runs on 3 different days of the 14 before it was last seen, and hasn't been seen for
2 days, gets one `quiet` update.

## Runs

`POST /runs { key, purpose }` → `{ run }`: `key` is the agent's own name for the run (`2027-01-08 morning`); the same key is
the same run (201, then 200). They are for agents that search. Every other write takes `runId` (the agent's own open run) in its body, a delete as `?runId=`; from the owner it is
refused. `POST /runs/:id/close { looked, found, skipped: [{ title,
company, url?, reason }], problems }`; every skip needs a reason. It answers `{ run }`; the same
request again answers the same, another summary for a closed run is 409. `GET /runs/:id` M.

## Guide

`GET /guide` answers plain text (Markdown): what Coco Jobs is, this key's rights, the rules, for `work` how to go from one piece
of work to the next, for `search` the current Search as written and how runs work, the endpoints this key may use, errors,
and the owner's `guideText`. How each kind of work is done isn't in it: that comes with the work. An agent needs only the base URL, its key and "read the guide first".

## MCP server

`/mcp` (`src/mcp.ts`, `src/tools.ts`) is the same API for assistants that take an MCP server. Every endpoint an agent may call
is a tool, named by `tool` in its Route; a call runs that endpoint with the agent's key, so rights and checks are the same.
`read_guide` answers the guide with tool names in place of paths.
- An agent with `work` does all of it with `next_work`, `complete_work` and `release_work`, and looks things up with
  `list_jobs` and `read_job`. The server's instructions tell it to go on until nothing is left; it needn't read the guide.
- Stateless JSON over POST. It speaks 2026-07-28 and, with `initialize`, the versions before it.
- Only an agent's key in `Authorization` counts, never cookies. A 401 names the metadata that says where to sign in.
- Signing in (`src/oauth.ts`, `src/web/connect.tsx`) is OAuth 2.1 with PKCE (S256). Clients introduce themselves by the
  address of their metadata document, or register at `/oauth/register`, which stores nothing: the id carries what they said.
  The owner approves at `/oauth/authorize` and makes an agent for it, or picks one there is, which then gets a new key and
  loses the old one. The access token is that agent's key: it doesn't expire, and revoking the agent ends it.
- A code lasts two minutes and works once; the table `oauth_codes` holds its hash and the key encrypted with the code.

## CV PDF

**One page, always** (the owner's rule). What doesn't fit is first set slightly tighter, then left out, the last things of the
longest lists first (`LEAST_FIRST` in `src/cv/pdf.ts`); when even the least is too much there is no file. The website shows
everything that is chosen. An agent's CV that is longer is refused with a list of what has no room, so that the agent
chooses for the job.

A4, one column, real text (selectable, in reading order). Dates follow the title and skills the name of their group (`Languages: Go, SQL`),
never in a column of their own: the programs companies read CVs with take columns apart. Dates Gregorian, embedded font covering Latin with diacritics,
Greek, Cyrillic and Armenian; a character the font lacks makes `ready` fail with a message naming it, and
so do Basics without a name and a selection of which nothing may be on a CV any more. Header: name, headline, location,
email (its own, "Names"), phone, links, and its page on the website or the homepage. Languages have their level in words
too: "German (upper intermediate, B2)". Then the sections in the order of the selection ("Resumes"). An entry
shows its title, dates, place (organization, what it is, location, weekly hours; school; note), links, summary or notes, coursework and bullets, a project that is in
progress says so, an expected certificate too; never a project's `users`. The words
of the layout are English. Only entries with `onCv`, `owner` text, never `reference`, visa or
earliest start.

### The photo

On the CVs of applications whose writer asked for it (`cv.photo`), which it does when the owner's rules or notes say so, top right at
2.5 cm wide. The room for it is kept while there is none, and every CV that waits for it is made again when one is added. The file
(R2, `photos/<sha256>.jpg`) is the owner's only: agents see that there is one, the website is never sent it.

## Web app

Pages under `/` (`src/web`), rendered by the worker over the same code as this API: Today, Jobs, Profile and Control,
with everything the owner can do here. A form is a POST that changes something and redirects; a refused one answers its
own page with the error and what was typed. Only copying needs a script.
- Only the owner's session opens it. A member and an agent's key get 403, nobody goes to `/login`.
- The Content-Security-Policy allows nothing but the worker's own files, and links to other places are only `http(s)`.
- Referrer-Policy is `same-origin`, not `no-referrer`: with that browsers send forms with `Origin: null`, which is refused.
- `scripts/seed.mjs` fills a local server with made-up data (`docs/APKSIM.md` says how to start one).

## Bindings and secrets

The tracker needs only `AUTH` and `DB`, and works on Cloudflare's Free plan. The text of an ad is in the table `postings`, by its SHA-256; one
from before migration 0014 comes over from R2 by itself. Making a PDF takes more CPU time than the Free plan gives: Cloudflare then ends the
worker, and what it wrote down before it began (`UNFINISHED`, `src/cv/file.ts`) says so on the job. Only the cron tries that one again.

`AUTH` (Coco Auth), `DB`, `FILES` (R2, optional: documents, the photo, PDFs of CVs. Without it adding one is a 409 that says how to turn files on,
and a finished application stays in preparing with that as its next step; the owner can mark it submitted all the same),
`PUSH_HUB` (Durable Object `PushHub`). Variable `AUTH_CONSOLE_URL`: Coco Auth's public address, for the links to the account.
`GET /health` is open to anyone. Service binding `AI` (Coco AI, to do the work and answer the owner; optional). One cron, every minute (the Free plan has five per account): what Coco does next, what the owner said and wasn't heard at once, and every tenth minute expired claims, follow-ups due, quiet agents,
applications that became ready, sign-in codes that are too old, the owner's website.

What the database keeps so that nothing has to go through everything: [`DATA.md`](DATA.md).
