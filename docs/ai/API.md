# Coco AI

LLM features for the suite: translation of messages and mails, agentic search, voice to text, and the web for a model. Worker `coco-ai` (`workers/ai`), SDK
`@coco/ai-sdk` (`packages/ai-sdk`). The worker has no public URL: products call it over a service binding, the apps call
the product.

## The product routes

| | Texts | Whole documents |
|---|---|---|
| Messenger | `POST /api/v1/translate` | `POST /api/v1/translate/document` |
| Mail | `POST /api/translate` | `POST /api/translate/document` |

Same handlers (`translateRoutes()`), behind the product's own Coco Auth (Bearer session or API key, or web cookies).
Mail refuses scoped API keys; its owner is fine, and so are members who may read mail (`needs` in
`workers/mail/src/keys.ts`).

### Texts: `POST <mount>`

Request (JSON):

```json
{ "target": "en", "texts": ["Բարեւ", "سلام"], "source": "hy" }
```

- `target`: BCP-47 language tag, primary subtag lowercase (`en`, `hy`, `fa`, `pt-BR`). Required.
- `texts`: 1 to 50 strings, each up to 8000 characters, up to 40 000 in total. Required.
- `source`: optional known source language. The detected language is still reported.
- `fresh`: optional boolean. `true` retranslates: the cached answer is ignored and replaced by the new one.

Response `200`:

```json
{ "target": "en", "items": [ { "text": "Hello", "from": "hy" }, { "text": "Hello", "from": "fa" } ] }
```

`items` is in the order of `texts`. `from` is the detected source language, lowercase primary code. A text already in
the target language comes back unchanged with `from` equal to the target's primary code; a blank text comes back as is.
A request is never partially answered: if a text cannot be translated, it fails as a whole.

### Documents: `POST <mount>/document`

A mail with its formatting: only the words change, everything else stays byte for byte.

```json
{ "target": "en", "subject": "Բարեւ", "html": "<p>Սեղմեք <a href=\"https://a.example\">այստեղ</a></p>" }
```

- `target`, `fresh`: as above. `fresh` asks for the whole document again.
- `subject`: optional, up to 8000 characters.
- `html` or `text`: the body, not both. One of the three fields is required. The whole request may be up to 8 MB, because
  mails carry their inline pictures as `data:` URIs (they are not sent to the model).

Response `200`:

```json
{ "target": "en", "from": "hy", "subject": "Hello", "html": "<p>Click <a href=\"https://a.example\">here</a></p>", "truncated": false }
```

- `subject`, `html`, `text` come back when they were sent. `from` is the language most of the translated letters were in;
  equal to the target's primary code when there was nothing to translate or all of it was in the target language already.
- `truncated: true`: the document is longer than 60 000 characters or 1500 pieces of text (or so big that it is not read
  to its end: 100 000 tags and texts of HTML, 500 000 characters of plain text). It is translated from the
  start up to there and the rest is unchanged. Say so on the screen.
- The words are escaped, and no tag or attribute ever comes from the model. Show the result exactly as carefully as the
  original all the same (sandboxed, no scripts).
- A long mail takes a while: an answer of the model may take 25 s, up to 150 s for the longest, and a very long mail
  needs several, three at a time. Give the request a read timeout of at least 3 minutes. If the user leaves, the work
  usually still finishes and is in the cache the next time.

### Errors (both)

| Status | Body | When |
|---|---|---|
| 400 | `{ "error": "..." }` | bad `target` / `source` / `texts`, `html` and `text` together, nothing to translate |
| 401 | | not signed in (product auth) |
| 413 | `{ "error": "..." }` | more than 50 texts, a text or subject over 8000 characters, over 40 000 in total; a document request over 8 MB |
| 501 | `{ "error": "ai_off", "message": "..." }` | this server has no `AI` binding (self-hosted without Coco AI), or AI is turned off |
| 502 | `{ "error": "ai_unavailable" }` | the provider failed or refused, e.g. because its usage limit is reached or no key is set |

There is no daily limit: OpenCode's dashboard has one.
Answers that did come before a failure are cached: a retry pays only for the rest.

## How a document is translated

1. `tokenizer.ts`, `html-reader.ts`: a small HTML reader that ends tags, comments, raw text and elements where a browser
   with scripting off does. `text-reader.ts` does the same job for plain text. Both give the same pieces.
2. `segments.ts`: the pieces are cut into **segments**, the text of one block (`p`, `td`, `li`, a paragraph between blank
   lines or double line breaks). Formatting inside a segment becomes numbered markers, so a sentence is translated as a
   whole: `Click <1>here</1> now<2/>`. Pairs are links, bold and the like; single ones are line breaks, images, `<code>`,
   URLs, e-mail addresses and any text that looks like a marker itself. Wrappers around a whole block and empty ones
   (`<u></u>`, `<o:p></o:p>`) are no markers, except an empty or hidden `<a>`: it stays in its place, because a browser would end
   the link it was moved into. A block over 3000 characters is cut at sentence ends.
3. Not translated: `script`, `style`, `title`, `textarea`, `code`, `kbd`, `samp`, `var`, `select`, `svg`, `math`, comments
   (Outlook's conditional ones too), `translate="no"`, `class="notranslate"`, text without letters, and hidden text:
   `hidden`, `display:none`, `visibility:hidden`, `opacity:0`, `font-size` 0 or 1px, `max-height:0` or `height:0` with
   `overflow:hidden`, inline or by a simple class / id rule of the mail's own `<style>` (`css.ts`). Rules inside `@media`
   do not hide; a block that one of them shows (phones only) is translated.
4. Plain text: quote marks (`> `), line ends and the `-- ` line stay outside; lines a mail program wrapped are joined, breaks
   that were meant are markers. So a quoted paragraph is the same text as in the mail it quotes, in HTML and in plain text,
   and comes from the cache. The "On … wrote:" line is a segment of its own.
5. The answer is checked (`markers.ts`): every marker exactly once, properly nested, inside the same parent, not empty where
   it had words. Segments that fail are asked once more in one call, as the texts between the markers; the result put
   together is cached. What still fails stays in its language, uncached.
6. Where the translation runs in the other direction than the source, the segment's inside is wrapped in
   `<span dir="ltr|rtl">`.

## Calls

`translator.ts` serves both routes. Everything is looked up first (one query), equal texts are asked once, and only the
misses go to the model, packed into as few calls as the size of an *answer* allows: about 8000 expected output tokens
per call (estimated from the length and the target language, `max_tokens` is twice that, at most 16 000), at most 3
calls side by side, each with a timeout that grows with the expected answer. An ordinary mail is one call; 60 000
characters into English are 4 or 5.

## On the web

`packages/ai-sdk/web/translate.js` and `translate.css` are the browser's twin of `android/core/ai`: a plain ES module
without dependencies or a build. A product serves both files from its own origin; Mail's `public/translate/` holds
symbolic links to them, which wrangler follows. A page uses:

- `TranslateClient(post)`: the product's document route (`POST …/translate/document`), with the answers of the page kept
  in memory per document object. While an answer is on its way, asking again waits for it instead of paying twice.
  Inline `data:` pictures are taken out before sending and put back after.
- `TranslationPrefs`: the settings and the always / never rules, in `localStorage` (so per browser, not per login).
- `DocumentTranslation`: one open document. `open(doc)` detects its language on the page (free), or asks the server when
  the page can't tell, and follows the rules;
  `subscribe` redraws, showing `answer` or, while that is null, the original.
- `translateBar`, `translatingPill`, `translationSettings`: the DOM. Colours come from the page's CSS variables
  (`--box`, `--on-box`, `--card`, `--text`, `--muted`, `--line`, `--primary`), with fallbacks.

Translated text is untrusted: `textContent` only, and translated HTML only in the same sandboxed, script-free iframe
as the original.

`fixtures/languages.json` holds the language detection cases that the web's and Kotlin's detector are both tested
against. Change a rule in both, and add a case.

## Cache

Table `translations` in `coco-ai`'s own D1: key = sha256 of the normalized text (Unicode NFC, trimmed, whitespace runs
collapsed to one space, or to a line break where they had one), a newline and the target language; texts with markers add
a line `markers`. It stores the translation (with its markers, never HTML), the detected source language, the model
(`parts` for one put together from the texts between its markers), the time and a hit counter. It is shared by all users
and products (keyed by content only), so a mail finds what a message or a notification already paid for. Entries are kept
forever (they are small); `fresh: true` replaces them.

## Agentic search

`POST <base>/search/agent` (messenger `/api/v1/search/agent`, mail `/api/search/agent`): the same handler
(`agenticSearchRoute(searchAdapter)`), behind the product's auth. It only searches what the caller may read. Mail has the
same login rule as for translate (the owner and members who may read mail, never API keys).

```json
{ "q": "the flight I booked in March from:ann", "tz": "Europe/Berlin",
  "people": [{ "name": "Ann Lee", "addresses": ["+15550100"] }], "container": null }
```

- `q`: required, at most 1000 characters. Its filters (docs/SHARED.md §2) hold for every search of the run; the model
  can only narrow them. Its words are what the person is looking for.
- `tz`: IANA time zone (default UTC): the model's "today" and the days of `after:` / `before:`.
- `people`: at most 3000 `{ name, addresses }` (up to 20 addresses each), e.g. the phone's contacts. Used for this
  request only: never stored or logged; only those the model looks up or that wrote a found message are named to it.
- `container`: one line / account.

`200` is `application/x-ndjson`, one JSON object per line. Blank lines are keep-alives (every second, which is also how a gone client is noticed).

```
{"type":"progress","step":1,"text":"Searching “flight”, “ticket” from March 2026"}
{"type":"found","items":[{"item":CocoItem,"preview":"…","highlights":[[5,11]],"written":false}]}
{"type":"result","items":[{"item":CocoItem,"preview":"…","highlights":[[5,11]],"written":false}],"note":null,"searches":3}
```

`found` lines come while the search goes on: what the model has just picked. Show them at once; an item that comes again
replaces the earlier one. Exactly one `result` or `error` line comes last. The `items` of `result` are all that is found, in the order they were picked (a
`found` one may be missing: the model took it back), and may be empty (nothing matches). A run that ends early after
something was found is a `result` whose `note` says there may be more, never an `error`. Every `item`
is one a search of this run found. `preview` is plain text of at most 300 characters; `highlights` are `[start, end)`
ranges in UTF-16 units of `preview`; `written: true` means the model wrote the preview, `false` that it is a verbatim
part of the message (checked by the server). `progress` texts are written by the server from checked arguments.

| `error` | When |
|---|---|
| `ai_unavailable` | the provider failed or refused, e.g. because no key is set |
| `ai_used_up` | what the person's plan or key allows is used up for now |
| `ai_failed` | the model didn't get to a result within its limits |
| `ai_timeout` | the run took more than 90 s |

`{"type":"error","error":"ai_unavailable","message":"plain words"}`. Before the stream starts the answers are ordinary: `400`
(bad body), `401`, `403`, `404` (a line that isn't yours), `501 ai_off`. A client that disconnects stops the run: no
further model call is made.

### What the model can do

| Tool | Arguments |
|---|---|
| `search` | `keywords` (alternatives), `person`, `direction` (`sent`/`received`), `after`, `before`, `unread`, `in` |
| `find_person` | `name`: matched against `people` and (mail) recent senders |
| `read` | `refs`: the text of a mail (up to 40 000 characters, about 10 000 tokens), or the messages around an SMS |
| `show_results` | `results: [{ ref, preview?, highlights? }]` (up to 20 a call): shown to the person at once |
| `done` | `results?` (the last ones), `remove?` (refs shown by mistake), `note?`: ends the run |

No tool has a limit of its own. A run has at most 16 turns, 90 s and 200 000 tokens (prompt and completion of every turn
together; each turn sends the whole history again). There is no daily limit: OpenCode's dashboard has one. All calls of
a turn run at the same time, and the model is told to make many at once and to show what matches as soon as it sees it.

Each alternative keyword with each address of a person (the name as written first, then everyone's of that name, each
address once) is one adapter query, at most 100 per search, merged newest first; in mail the first 6 also ask the
providers, in parallel with the index (about 8 s per source; a slow or failing one is left out). When the index has found
something, the providers are waited for 1.5 s; what they find later comes with a later answer. The model is told which
addresses and words were skipped or only partly searched. A run in which no search worked ends in an error, never "nothing".
`read` shows the found message first and as much of its conversation as fits; only the message's own words can become a
preview marked `written: false`. Hits are shown to
the model with short refs (`m1`, `m2`, …) that are stable during the run, 30 new ones per search (those listed before only by ref), with date, direction, who,
line or account and the text around the match. An item can't be made up: unknown refs are explained and finally dropped.

### Agent loop

`runAgent` (`packages/ai-sdk/src/agent.ts`) is generic: tools with a JSON schema, `parse` and `run`, one finish
tool, a turn limit, a wall clock, a token limit, an `AbortSignal`. It assumes a weak model:

- tool calls are accepted natively or written as JSON in the text (code fences, prose, `name({...})`);
- broken JSON is repaired where possible (also forgotten closing brackets, never a value cut in half: `"m1` may have
  been `"m12"`), else the model is told what is wrong;
- unknown tools, wrong types and extra fields are coerced or explained; a repeated call isn't run again;
- the calls of a turn run in parallel and every one is answered; the finish tool is refused in the same turn as calls whose
  answers matter (all but `aside` tools); near the end of turns, time or tokens only the finish tool is offered
  and forced (a provider that refuses a forced call is asked again without); a bad finish is retried twice; plain text is nudged twice;
- tool answers are cut so that a few more turns fit into the tokens that are left, counted as the provider reports them; the run always ends with a result or one of the errors above.

The history it keeps has its own call ids, known names and valid JSON, whatever the model wrote. Message
contents are untrusted: the system prompt says so, and the tools only read.

### One model turn: `AiService.step`

```ts
step({ userId, feature: "search" | "assistant" | "work", messages, tools, toolChoice?, maxTokens }) → { text, toolCalls: [{ id, name, arguments }], tokens? } | AiError
```

`assistant` is a quick answer while its owner waits (Coco Jobs), `work` is judging and writing: with ChatGPT the best model (Sol) with reasoning, elsewhere the one model there is. `workers/ai/src/step.ts`: one LLM call with OpenAI tool calling (`x-opencode-session: coco-ai-<feature>-…`), at most
800 000 characters of messages and tool schemas, 16 tools and 4000 completion tokens within 25 s (`work`: 16 000 within 180 s). `tokens` is what the
provider counted. Nothing of the
conversation is stored or logged.

When the person's plan or key is used up, the error is `ai_used_up` (`429`), with `retryAt` (ms since 1970) when the service says until
when. `runAgent` passes both on.

### The web: `AiService.search` and `read`

- `search({ userId, query, max? })` → `{ results: [{ title, url, text, publishedAt? }] }`, at most 10 (8 when `max` is left out);
  `ai_off` when nobody searches, which `searches()` says beforehand.
- `read({ userId, url })` → `{ url, title, text, truncated }`: the words of a page, up to 60 000 characters, and where it was after its
  redirects. Works also where nobody searches. `page_gone` (`410`): the site answered 404 or 410. `page_unreadable` (`422`): it couldn't
  be read (blocked, behind a sign-in, made by scripts, not on the public internet) and may well be there. A posting that is closed but
  still answers 200 is an ordinary page whose text says so.
- `webTools({ ai, userId })` of `@coco/ai-sdk` makes both into tools for `runAgent`: `search_web`, `read_page`.

`page.ts` fetches a page itself first, every redirect checked: only names of the public internet, no addresses in numbers, no ports.
It also reads the job posting a page describes to search engines (JSON-LD), which pages made by scripts often have. With little or no text
that way, the one who searches is asked (`web.ts`). What pages say was written by strangers: a product's system prompt has to say so.

### Voice to text: `AiService.transcribe`

`{ userId, audio, type, language? }` → `{ text }`, empty when nothing was said. `audio` is a whole recording (`Uint8Array`, at most
20 MB) as phones and browsers make it: `audio/webm`, `ogg`, `mp4`, `mpeg`, `wav` or `flac`. Who writes it down is chosen apart from
who answers in text ("Whom it asks"); `ai_off` when nobody does. `hears()` says beforehand whether anybody does.

The products mount `voiceRoutes()` of `@coco/ai-sdk` behind their own sign-in: messenger `/api/v1/transcribe`, mail and jobs
`/api/transcribe`, dialer, calendar and birthday `/api/v1/transcribe`.

- `GET` → `{ on }`: whether speech is written down here.
- `POST`, the recording itself as the body, its type as `Content-Type`, optionally `?language=fa` → `{ text }`; else
  `{ error, message }` with `400 invalid_request`, `413`, `501` (this server has no Coco AI) or what Coco AI answered.

In the apps `core:voice` is the microphone of every shared field (DESIGN.md §6). It asks `GET` first; when the server can't be
reached or doesn't do it, Coco Dictation on the phone writes, and also what the server failed at.

### Decisions: `AiService.decide`

`{ userId, about, questions: { <name>: { ask, yes?, no? } } }` → `{ answers: { <name>: 0…1 | null } }`: how likely the answer is yes, by a
decision model, which writes nothing else. `null`: it wouldn't say. `about` and the questions are at most 20,000 characters together, ten
questions. Who decides is chosen apart ("Whom it asks"); `ai_off` when nobody does. `decides()` says beforehand whether anybody does.

Each product sets its own threshold and treats an error and `null` as "not known". What a stranger wrote goes into `about`, never into a
question, and the question says that it is only data. Messenger's spam filter is the first use (`workers/messenger/src/spam.ts`).

## Provider

`src/llm.ts` is a generic client (`chat(env, { system, user, maxTokens, timeoutMs, session, parse })` for text,
`complete` for tool calls) for one provider at a time (below, "Whom it asks"). The owner's is OpenCode Go (paid),
`https://opencode.ai/inference/go/openai/v1/chat/completions`, model `deepseek-v4.1-flash`. There is no fallback:
OpenCode's free models only work in its own client.

Requests are OpenAI chat completions with `temperature: 0` and `reasoning_effort: "none"` (no reasoning tokens, cheaper),
the key as `Authorization: Bearer`, `User-Agent: coco-ai/1.0` and `x-opencode-session: coco-ai-<feature>-<12 hex of
sha256(userId)>` (the Go endpoint refuses requests without a session id). When the call fails (network error or timeout,
non-2xx, an error body, empty content, or an answer `parse` rejects) the caller gets `ai_unavailable`;
provider bodies and the key are never returned or logged (only the provider name and the failure kind).

OpenCode Go is meant for coding-agent traffic. This use is the owner's own low volume (translations are
cached hard, a search has a token limit) and the client identifies itself honestly.

### Whom it asks

The person chooses in Coco Cloud, for text, for voice, for web search, for decisions and for live conversation apart (`PUT /cloud/api/v1/ai/<part>`, docs/OPEN.md). For text, `providerOf` in
`workers/ai/src/llm.ts` goes by `AI_URL`:

| `AI_URL` | Who answers |
|---|---|
| `off` | nobody. Every call answers `501 ai_off` |
| `cloudflare` | Workers AI (binding `AI`) with `@cf/google/gemma-4-26b-a4b-it`, on the account the worker runs on. Cloudflare's Free plan includes 10,000 neurons a day, some hundred short translations; after that calls fail with `ai_used_up` until 00:00 UTC |
| `chatgpt` | the person's ChatGPT plan, below |
| `https://…` | any service that speaks OpenAI's chat completions, with `AI_MODEL` and, if it wants one, the secret `AI_KEY`. Coco Cloud asks it one word before it sets them |
| not set | OpenCode Go when there is the secret `OPENCODE_API_KEY`, else Workers AI |

For voice, `voiceOf` in `transcribe.ts` goes by `VOICE_URL`, which has the same values: `cloudflare` is
`@cf/openai/whisper-large-v3-turbo` (about $0.0005 a minute beyond the free share), an address is a service with OpenAI's
`/audio/transcriptions` (`VOICE_MODEL`, `VOICE_KEY`). Not set, voice goes with text: ChatGPT with ChatGPT, nobody with a language
model of the person's own, which doesn't hear, else Workers AI.

For web search, `searchOf` in `web.ts` goes by `SEARCH_URL`: `exa` or `tinyfish` with the secret `SEARCH_KEY`, `chatgpt`, or `off`. Not set, it is
ChatGPT where that answers in text, else nobody. ChatGPT searches with the tool `web_search` of the Responses API, as Codex does; an
answer without a search, or a page that the model didn't open, is refused.

For decisions, `decidesOf` in `decide.ts` goes by `DECIDE_URL`: `cloudflare` is `@cf/cloudflare/clef-2` on Workers AI ($0.24 per million
tokens beyond the free share, some 300 tokens a text), `off`, or an address with `DECIDE_MODEL` and the secret `DECIDE_KEY`. OpenRouter
(`https://openrouter.ai/api/v1`, Jev is `typesafe/jev-1.16`) and an address that ends in `/systemone` (TypeSafe itself) are asked in the
format "System One", as Workers AI is; any other address as OpenAI's `/decisions`. Not set, it is Cloudflare unless `AI_URL` is `off`.
A ChatGPT plan has no decision model: OpenAI answers `/decisions` only for an API key.

`llm`, also when nothing is set and there is no Workers AI: the language model that answers in text does it (`llm-decide.ts`), a ChatGPT plan
too. It is made to call a tool with a percentage per question. If it can't or answers something unusable it is asked twice more in
words, 15 s in all, and the JSON is found in whatever it wrote: Markdown, sentences, thoughts, trailing commas. An answer that isn't
complete doesn't count.

**Live conversation** (`live.ts`): one model that hears, thinks and speaks at once, for now only GPT Live on a ChatGPT plan. `LIVE_URL` is `chatgpt` or `off`;
not set, it is on once there is a ChatGPT login. The sound goes straight between the phone and OpenAI, so the server only lends what opens a
call: `POST /cloud/api/v1/ai/live/access` `{ "refused"?: "<the access OpenAI just didn't take>" }` → `{ access, account, until }` (`until` in ms, or null), `409` with the
reason when there is none. Only the owner's own session of Coco Cloud gets it, never what renews it; Coco Cloud passes it to apps with our signature (`CloudProvider`). Another live model
would need a field here that says which it is.

**ChatGPT** (`chatgpt.ts`): `chatgpt.com/backend-api`, the way OpenAI's Codex uses a plan: `/codex/responses` (always streamed, model
`gpt-6-luna`, for `work` `gpt-6.2-sol` where the plan has it, no token limit and no temperature, both are refused) and `/transcribe`. Neither is a public API: OpenAI may change
them, and then this choice stops working until we follow. Coco Cloud signs in with a code (`ChatGptSignIn`) and gives the login to the
worker as the secret `CHATGPT_LOGIN`. What renews a login works once, so the Durable Object `ChatGptLogin` alone does it, and keeps
the renewed one sealed with a key made from that secret. A login that ended is said in the `message` of `ai_unavailable`; a plan
that is used up is `ai_used_up`.

Secret: `OPENCODE_API_KEY` (`npx wrangler secret put OPENCODE_API_KEY` in `workers/ai`).

## Prompt safety

Texts are untrusted. The system prompt says so; the texts only appear inside a JSON array in the user message, and the
model must answer with a JSON array of `{i, from, text}`. Code fences and prose around the array are tolerated; a
doubled or unknown index or an answer without a usable entry counts as a provider failure. Entries that are missing (the
answer was cut off) or empty are asked once more. In a document the answer can only supply words: it is escaped, control
characters and direction overrides are removed, and tags come only from the original.

## On Android (`core:ai`)

- `TranslateClient` calls the product's route: `translate(texts)` for messages, `document(doc)` for a mail with its
  formatting. It waits up to 3 minutes for an answer, because a long mail takes several LLM calls.
  Pictures inside the HTML (`data:` URIs, up to megabytes in a mail with photos) stay on the phone: a short
  `data:image/x-coco,<n>` stands in for each one and is swapped back in the answer.
- `Translation` is the logic behind the bar: offer, translate, show the original, retry, and the always/never rules.
  `ConversationTranslation` (Messenger) and `DocumentTranslation` (Mail, with `retranslate()`) add what is translated.
  Of a conversation only the messages on the screen (`TranslateWhatShows`) and two beyond each edge are translated, in
  small requests side by side; the others when they are scrolled to.
  Pressing Translate in a conversation sets the "always" rule for its contact, and Show original removes it; for a mail
  both hold for that mail only.
  One's own messages go out in the language of a translated conversation: `send()` translates, `SendDialog` shows the
  result and asks (Send, Send as typed, remember for this chat). A reply from a notification can't ask, so it follows
  the remembered choice (`replyText`). `SentTranslations` keeps on the phone what was typed, and the chat shows both.
  `TranslationMemory` keeps translations on the phone (Messenger: in a file, until signing out), so a chat that was
  translated opens translated, without the server. `translatedSnippet` shows a list's previews the same way.
  `TranslateBar` and `TranslatingPill` draw either one.
- The language is detected on the phone, without quoted replies (`LanguageDetector`, free). It leaves a text **undecided**
  when it can't tell: a language it doesn't know, a few words, Armenian or Russian in Latin letters. Then
  `TranslateClient.language` asks the server, by translating the newest three such texts (at most 1000 characters each):
  the answer's `from` stands for all of them, and those translations are there already when Translate is pressed. It is asked
  only where it matters (no rule for the contact; the bar is on, or some language is always translated), quietly: when it
  fails, there is no bar. Texts with fewer than 4 letters are never asked about.
  Notifications and previews in a list have no bar, so they ask only when some language is always translated.
- `PushTranslation` translates a notification when an "always" rule matches. The app posts the original first, then
  **waits** for the translation (at most 8 s) before its push handler returns: afterwards Android may stop the process.
  The original stays in the item, so what is stored or opened is never the translation, and a one-time code is kept.

## Adding another LLM feature

1. Add the method to `AiServiceMethods` and its types in `packages/ai-sdk/src/types.ts`, return `AiError` values for
   expected failures.
2. Implement it in `workers/ai/src/<feature>.ts` with `chat(...)` (own system prompt, own `parse`), add the entrypoint
   method in `src/index.ts`, and tables in a new migration if it caches.
3. Put its limits next to the others (`src/limits.ts`, `AI_LIMITS`).
4. Expose it to products as a route in `@coco/ai-sdk` (like `translateRoutes()`), mounted behind the product's auth.
5. Add a case to the fake in `packages/ai-sdk/src/testing/fake-ai-service.js` and tests with mocked `fetch`
   (`workers/ai/test`). Never call a real provider in tests.

## Local development

`workers/ai/scripts/fake-llm.mjs` is a fake model: it speaks chat completions and answers with made-up sentences of the
target language that keep markers, numbers and punctuation. In an agentic search it searches the request's words and
shows what it found, or plays the turns queued with `POST /script` (the same model as the product tests'). No key, no cost.

```sh
cd workers/ai
cp .dev.vars.example .dev.vars               # DEV_LLM_URL="http://127.0.0.1:8799/v1/chat/completions"
npx wrangler d1 migrations apply coco-ai --local
npm run dev:llm -- --delay 1500 &            # --broken: loses markers like a careless model
npx wrangler dev --ip 127.0.0.1 --port 8789 --inspector-port 9332 &
```

Run Mail or Messenger next to it ([`docs/APKSIM.md`](../APKSIM.md)); they find it through wrangler's dev registry.
With `DEV_LLM_URL` set the real provider is never called and the key is not sent. The URL only counts when it is
`http://` on `127.0.0.1`, `localhost` or `[::1]`; anything else is ignored, so it can do nothing in production.

## Tests

`packages/ai-sdk/test` covers `web/translate.js` (detection, rules, the states of the bar) without a page.

`node workers/ai/scripts/diff-chromium.mjs [--seed N] [--cases 4000]` is the check that the reader sees a mail as a browser
does: mails, mutations of them and tag soup are "translated" and Chromium must find nothing changed but words. Run it,
with several seeds, after a change to the tokenizer or the reader. It needs a globally installed Playwright.

Product tests bind `AI` to the fake from `@coco/ai-sdk/testing/vitest` (`fakeAiWorker()`): it answers `[<target>]
<text>` with `from: "xx"`; a text containing `UNAVAILABLE` gives 502, and one starting with
`ENGLISH:` comes back unchanged with `from` = target. `translateDocument` puts `[<target>] ` before the first text of
the subject and of the body, with the same trigger words. Its `step` is the scripted model of `src/testing/scripted-model.js`
(`POST /script` through the `AI` binding's `fetch`); `GET /steps` lists the requests. The loop itself is tested in `packages/ai-sdk/test`.
