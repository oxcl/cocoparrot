# Coco Jobs: a job tracker first, an assistant if you want one

The owner's decision, 26 December 2026: Coco Jobs becomes a tracker for anyone's job hunt that needs **no AI, no account and no
server**. The assistant (the MCP server) becomes something one adds. This is the plan; `API.md` is what is built.

## What it is without anything set up

Everything here works on the phone alone, offline, like Pills and Birthday (rules: [`../OPEN.md`](../OPEN.md) §1).

- **Jobs**: add one by sharing its page or by typing company and title; nothing else is required. Address, place, pay, deadline, the
  posting's text and notes are optional. Without an assistant nothing "gets filled in later", so no screen says so.
- **How far it is**: Saved, Applied, Interview, Offer, Rejected, Closed. Changed with one touch, from the list too. "Applied" asks for the
  date (today) and offers a follow-up. These are the names of statuses that exist (`found` … `ready` read as Saved); no second set.
- **On a job**: notes, contacts, interviews with date and place, the files that were sent (CV, letter), and its history by date.
- **Today**: what is due and nothing else: a deadline, an interview, a follow-up, an offer to answer. A new user sees what to do first:
  add a job.
- **Reminders** for these ring through Coco Calendar (`core:handover`), as those of Pills and Birthday do.
- **Overview**: how many were sent, answered, led to an interview. Numbers a person can check by counting.
- **In and out**: a CSV file, so that people can come from a spreadsheet and leave with one.
- **Profile**: the person's experience, kept on the phone. Making CVs from it needs the server until that works without one.

## With a server

Sync with the web page and other phones, asked like in every app. The tracker's part has to work on Cloudflare's free plan and
**without R2**, which wants a card: files and made CVs are what needs R2 (and Workers Paid), and only they say so.

## With an assistant

- One entry in Settings, **Assistants**: what one can do (find jobs, judge them, research, write), that it runs in the person's own Claude,
  ChatGPT or another MCP client, and that it needs the server. From there: the server if there is none, then the key and how to connect.
- What is only about assistants appears once one is connected, and goes when the last is removed: the Control tab, verdicts, the search
  criteria, research, drafts to rewrite, the statuses between Saved and Applied, and their items in Today.
- Coco's own answers and proofreading (Coco AI) are a separate choice (`Onboarding.ai`), off without it.
- The owner's Coco, with its assistants, works as it does now, and none of its data is lost.

## For anyone

- Nothing assumes a country, a field of work or the owner. What a new server starts with is empty: check the migrations and the examples in
  the forms for the owner's countries and minimum pay.
- Plain words on every screen: no "agent", "judge" or "run" where no assistant is connected.

## Order

Each step is released by itself and leaves the owner's app working.

1. The tracker on the phone: local data, statuses, Today, reminders, first start without a server. **Done**, see below.
2. Assistants as something one adds; what belongs to them is hidden until then, in the app and on the web.
3. Sync of local data, and the server without R2 (core:cloud: an optional bucket; ask the Coco Master Chief session).
4. Interviews, files, overview, CSV, and the profile on the phone.

## How it is built (step 1)

- `JobsSource` is what the screens of jobs and Today need. `JobsApi` is the server, `Tracker` the phone: one row per job in
  `tracker.db`, the job as the API writes it, and a history whose newest row can be undone. The same screens show both; where one
  differs it asks `phoneAlone()`.
- `tracker.db` may be the only copy: a new version brings its upgrade, and it alone is in the phone's backup (what was seen of a
  server isn't).
- Reminders ring at 9:00: the day before a deadline and on the day, and when a follow-up is due.
- Until step 3 the jobs are either on the phone or on the server. Signing in moves them there (`API.md`, "Jobs from the phone");
  signing out leaves them there. The set-up says so before it starts.
