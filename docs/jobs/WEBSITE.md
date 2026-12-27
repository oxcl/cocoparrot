# Telling the owner's website

`src/website.ts`: the owner's website is sent what it shows whenever that changed, so it needs no key and no access to Coco
Jobs. The owner enters its address (Settings, "Keep your website up to date"); the server makes a secret for it. Every resume
with a `path` (`API.md`, "Resumes") is a page; the general one is `/`. So is every application that is ready or was ever sent:
`/jh-desk`, with its own selection and its own address (`API.md`, "Names").

`POST` to that address, always the whole of it:

```
{ "event": "profile", "version": 3, "profile": {
  "name", "location", "links": [{label, url}], "languages": [{language, level}],
  "pages": [{
    "path", "alias"?, "listed",                        // alias: a second path of the same page. listed: false for applications
    "email", "headline", "intro",                      // texts; "" when there is none
    "sections": ["intro", "experience", …],            // only those with something in them, in order
    "entries": [{ "id", "type", "data", "bullets": [{id, text, skills}], "pageOnly"? }],
    "application"?: { "company", "title", "submittedAt" },  // only with listed: false; submittedAt: ms, null until it is sent
    "skills": [{ "id", "group", "items": [{id, name, icon?}] }]
  }]
} }
```

- `listed: false`: only who has the address finds the page. The website links to it nowhere, keeps it out of its sitemap and
  tells search engines not to index it. Paths beginning with `/jh-` are never pages of the owner's own resumes, only their
  `alias`. One that the website doesn't know (yet) shows the main page, not an error: it may stand on a CV already.
- `pageOnly: true`: a project the application didn't pick. A CV is one page, a web page has room: an application's page shows every
  project, the picked ones first, then the rest in the order of the general resume. A PDF of the page leaves these out.
- `application` says whom the page is for. It is for the owner alone, signed in to the website's dashboard: the website never puts it
  into a page, a public file or a repository.
- `email` is the address that page shows, wherever the website shows one.
- Each page is complete: the website joins nothing. Every list is in the order to show. An entry belongs to the section of
  its type: `job` experience, `project` projects, `volunteer` volunteering, `education` education, `writing` writing.
- `data` is as in `API.md`, "Objects", with the title and coursework this page chose, and without `users` and `reference`.
  What isn't set is left out, except `end`: null = until now (of an education: not said).
- Texts come with the owner's marks, as typed: `**words**{hl}` highlighted, `{ul}` underlined, `{circle}` circled, `{b}` bold; without
  one the website chooses. They are in `intro`, bullets, and `summary` and `notes` of entries; a mark is never in another one and ends
  with its line.
- Only what is on a page is sent: entries with `onCv`, bullets by `owner`. Beside that only `application`. Never phone, visa,
  earliest start, material, notes, contacts, verdicts, pay, documents or what agents drafted.
- `X-Coco-Timestamp` (Unix seconds) and `X-Coco-Signature: sha256=<hex>`: HMAC-SHA256 with the secret over
  `<timestamp>.<raw body>`. The website refuses a wrong signature, and a timestamp more than 5 minutes off.
- Any `2xx` within 10 seconds is accepted; redirects aren't followed. The cron compares every 10 minutes what there is to show
  with what the website accepted last, and sends it when that differs, so a failed try repeats itself and several changes
  arrive as one. "Send now" sends in any case. Nothing is sent while the general resume is empty.
- The format is a contract with the website: change it only together with the website.
