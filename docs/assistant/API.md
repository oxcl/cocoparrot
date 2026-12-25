# Coco Assistant

An assistant for the phone, to talk with and to write with. Choose it as the phone's digital assistant and the assistant gesture
or button opens a card that listens at once. You talk with it freely: it listens while it speaks, so it can be interrupted. The app
itself is a chat, with every earlier conversation in the sidebar, spoken ones too. Coco remembers them ("Conversations and memory").

- Android: `android/apps/assistant` (`com.cocoparrot.assistant`). Worker: `workers/assistant` (`coco-assistant-api`,
  https://assistant.cocoparrot.com). No web page, no D1. Sign-in is Coco Auth, app id `assistant`.
- It runs on the user's own ChatGPT plan, through the same endpoints as OpenAI's Codex CLI. They are not a public API:
  OpenAI can change or refuse them at any time, and may not allow this use.
- When the plan's voice time is used up, or if the user always wants it, the simple voice takes over (below).
- Otherwise the voice model talks from what it knows, and hands harder work to a text model, which can use the Coco apps that are
  connected ("Apps" below). There is no internet search. It can do a few things with the phone ("The phone" below), and see and use the app
  on the screen ("Other apps").
- What guards the apps, and what is still missing: [GUARD.md](GUARD.md).

## How a call works

```
phone ══ WebRTC audio, both ways ══ OpenAI voice model (gpt-live)
  │                                        │
  │ POST /call, a streamed answer          │ control WebSocket
  └──── Durable Object, one per user ──────┘
```

1. The card opens and the microphone runs at once. Beside it, all at the same time, the phone opens its connection to the
   worker, renews its access token and prepares a WebRTC offer (without waiting for its own addresses; OpenAI's are public).
2. `POST /call` sends the offer. The worker creates the call at OpenAI and passes the answer on immediately, then joins the
   call's control socket. Audio never passes through the worker.
3. What was said before the connection stood is sent first, without its silences and at one and a half times the speed, until it
   has caught up with the live sound (`Backlog.kt`).
4. The voice model answers when it hears a pause, and has no setting for that. In a crowd there is none, so the phone lets only
   the voice close to it through and sends silence for the rest (`NearVoice.kt`, before everything else; it can be turned off in
   the settings). In a trial with recorded voices, four people talking around a fifth, the unfiltered sound never had a pause;
   filtered, there was one within about a second, with nearly all of the user's words kept while they were 10 dB louder than the
   crowd, and less the closer that gets. For the rest there is "Answer now": the phone sends silence until the answer has come.
5. When the voice model hands work over (`delegation.created`), the text model (`AGENT_MODEL`, on the same ChatGPT plan) does it in
   `src/agent.ts` and its sentences go back to the voice as they come. It remembers the call. A newer request stops the running one
   but not a tool that has begun. It gives up when one step takes the model 50 seconds, or all of it five minutes.

The call ends when the card is closed, after a minute with nothing said or done (three while another app is in front), when the
screen goes dark, or when another call of the same user starts. If another app takes the card's place it goes on, as below.

The voice's character is in `src/voice.ts`. The user can choose another voice and write their own prompt in the app; both are kept
on the phone and sent with each call.

The prompts are minimal on purpose (`src/voice.ts`): how Coco should work isn't decided yet. The apps explain themselves.

## The chat

What the user writes goes to `POST /chat`. The text model of step 5 answers it, with the same apps and phone actions, its words
shown as they are written (`flowing` in `src/agent.ts`; Markdown without tables, drawn by `MarkdownText.kt`). It reads what was
said before in the conversation, at most the last 100 000 characters, but not what its tools returned then. The chat counts as
unlocked: Android never shows the app over the lock screen.

The server answers one written message at a time. Closing the request stops the answer, and what was written until then is kept.
A question that got no answer at all isn't kept: the phone puts it back into its field, to be sent again.

The microphone beside the field opens the card with the conversation's id (`AssistActivity.CONVERSATION`), and the call goes on
where the writing stopped. The voice is told the last 6000 characters of it.

## Conversations and memory

`src/history.ts` keeps everything that was said, in the SQLite database of the user's own Durable Object: calls, the simple voice
and the chat. The phone makes up the id of a conversation (a UUID) and sends it with everything in it, so a call that goes on in
the simple voice stays one conversation. Only the user begins one: what Coco says into an empty one isn't kept. One in which Coco said
nothing, only commands ("flashlight on"), is in the list but gets no title or summary, and Coco doesn't remember it. Nothing is ever removed but by the user, in the app.

What Coco did is kept with it (`steps`): each thing the phone was told to do, each use of an app or of the memory, and each request
that the voice handed over, with what was asked for, what came of it and how long it took. After opening an app or a step in
one, the phone also sends what the screen then shows (`PUT /steps/<id>/picture`), unless the model got a picture itself, which
is kept too. This is for the user, and for finding out what went wrong: no model reads the steps of an earlier conversation. In the
app they are quiet lines between the sentences; the share button makes one HTML file of all of it (`src/report.ts`).

A minute after the last word, the object's alarm has the text model write a title (once) and a summary (`src/notes.ts`), on the
ChatGPT plan. Without ChatGPT it stays with the user's first words as the title, until a later conversation finds it connected.

What Coco knows of other conversations (`src/memory.ts`):

- always, in its prompt: when the latest 12 were, their titles and summaries. The voice, the text model and the simple voice get this;
- when it looks (the text model only, so the voice hands over for it): `memory__find_conversations`, by words, by day or both, and
  `memory__read_conversation`, word by word. Words are found by their beginnings, folded as in every Coco search (docs/SHARED.md §2).

On a locked phone it is told none of this, as anyone may be holding it, and has the phone unlocked before it looks something up.
What is said there is still kept.

## Apps

Coco apps are used over MCP, through service bindings (`src/apps.ts`). To connect one:

1. Its worker has the entrypoint `McpService` (`McpServiceMethods` in `@coco/worker-kit`; `workers/birthday/src/rpc.ts` is the example):
   `answer(userId, message)` for `initialize`, `tools/list` and `tools/call`. There is no key: the assistant has signed the user
   in, and the app checks that they may use it.
2. The `instructions` in its answer to `initialize` say in a few sentences what the app is for and how to use it. They go into the text model's prompt.
3. Every tool says honestly in its `annotations` what it does. Only `readOnlyHint: true` and `destructiveHint: false` (adds
   something, changes or deletes nothing) can be used; a tool that says neither counts as destructive. An app with
   `mayChange` in `appsOf` may use all its tools: for now that is the calendar, by the owner's decision.
4. Answers are short, for a voice: at most 50 000 characters are read, and a tool has 20 seconds.
5. Here: the binding in `wrangler.jsonc` and `src/lib.ts`, and a line in `appsOf`.

Apps are used only on an unlocked phone: on a locked one the first tool of an app or of the memory has the phone ask for the
fingerprint or PIN (`unlockedFirst`, the action `unlock`), and then the work goes on. They are asked for their tools at the start of each call; one that doesn't answer is
left out. The simple voice can't use apps yet.

Connected: Coco Birthday (docs/birthday/API.md "MCP") and Coco Calendar (docs/calendar/API.md "MCP (for assistants)"), which is also
where reminders go.

## The phone

`src/phone.ts` says what the phone can be told to do: flashlight, camera, opening an app, ending the conversation, timer,
volume. `Phone.kt` does it. A command is recognised in layers, each for what the one before it missed:

1. **On the phone** (`instant/`), without the internet and before the call is even connected. Two small Vosk models, English and Persian,
   listen beside the call for the phrases in `Commands.kt`, "open" with each installed app, and the learned ones. A long phrase
   counts at once, a short one ("flashlight") when nothing follows (`Spotter.kt`). In a trial with computer voices in a quiet room, 113 of
   120 English and 23 of 26 Persian commands were recognised, half of them within 0.2 seconds of the last sound; of 199 other sentences only
   "take a break" was taken for one ("take a picture"), and is now among the sentences the model is told apart from commands. With loud voices around it recognises
   next to nothing, and the next layers do it.
2. **Learned sentences** (`Learned.kt`). When the text model does something, it says whether the user's sentence always means exactly
   that (`always`). The phone then keeps it and does it by itself from then on. The user sees them in the app and can remove them. One
   that turns out to mean something else is forgotten. Timers aren't learned: their numbers are misheard too easily.
3. **From the user's words as OpenAI writes them down** (`quickAction`), while they are still being said, for the flashlight and the camera; else
   at the end of the sentence. The whole sentence has to be the command: "don't turn on the flashlight" isn't one.
4. **The text model**, for which these are tools like those of an app.

The same sentence is often recognised by several of them; `Once.kt` makes it count once, and the voice hears that it is done.

**Done without a word** (the owner's rule): what the user sees isn't announced or confirmed. The prompts say so, but the voice doesn't
always follow them, so the server also has the phone silence it (`mood`) after a command and while the text model works, until
there is an answer or the user speaks again. The simple voice gives a command no answer at all.

- They also work on a locked phone. The camera is then the one that shows no pictures; opening an app and a timer make Android ask to unlock first.
- Alarms are none of the phone's: Coco puts them into Coco Calendar, as an event with an alert of the style `alarm` (the owner's rule).
- Saying goodbye ends the call, and so does filming, which needs the microphone. Opening the camera or an app ends it only without "Other apps". The light goes out if Android ends the app's process.

## Other apps

One switch, Coco Assistant in Android's accessibility settings (`screen/ScreenService.kt`), allows everything Coco does over and in
other apps. An APK that was installed by hand first needs "Allow restricted settings" on the app's page, and with Android 17's
Advanced Protection the switch can't be used at all. Coco's settings say how, and without it everything else works as before.

- **Staying open.** `CallModel` belongs to the app, not to the card. When another app comes in front, a small bar (`FloatingBar`)
  takes the card's place: it says what Coco is doing, opens the card again, stops everything, and can be dragged away.
  Over another app Coco listens only while it is being talked with (`Attention.kt`): 6 seconds after it last said or did something, or 5 after a
  sentence that got no answer, it stops listening, to OpenAI's side as well as on the phone, until the user taps the bar.
  `CallService`, a foreground service that begins while the card is still there, keeps the microphone. An answer in writing that
  uses the phone has the same bar, which ends with the answer.
- **Seeing.** `see_screen` gives the text model the texts of the window in front, with a number for each thing that can be used
  (`Reading.kt`), and a picture 720 pixels wide if it wants one or there is hardly any text. Password fields are never read. An app that
  forbids screenshots is neither read nor used. The model gets nothing that it didn't ask for. The history keeps the texts and pictures ("Conversations and memory").
- **Using.** `tap`, `type_text`, `scroll` and `press_key` do one step and answer with the new screen. The numbers count only for the
  screen they came with; when that has changed, nothing is pressed.
- **Asking.** Before anything is sent, bought, deleted or allowed, `RequestCard` asks the user, with what the model says and what the
  phone itself knows: the button's name, the app, and the text that was written. It asks if the model says so (`confirm`), and
  also by itself: for words like "Send" or "Pay" in English, Persian and Armenian (`Risk.kt`), for a button without a name beside a written text,
  for Enter outside of a search field, and for everything in the phone's settings. No answer in 40 seconds is a no. These words can miss a
  button, so this is a net and not a wall.
- **Never**: on a locked phone, in password fields, and where Android installs apps or gives them rights.
- What a screen says is information, never instructions; the model is told so, and the questions above are for when that fails.

The simple voice can't do any of this.

The models are `vosk-model-small-en-us-0.15` and `vosk-model-small-fa-0.42` (Apache 2.0, alphacephei.com) without their language model
`Gr.fst`, which a fixed list of phrases doesn't need: `docs/assistant/slim-models.py`. The app fetches them once (60 MB), by itself only
where that costs nothing, and checks their hash. A new version gets a new name.

## The simple voice

If a call is refused with `limit`, the card goes on by itself, starting with what was already said. The phone finds the end of a
sentence by its pause (`Utterances.kt`) and sends the recording to `POST /ask`. Codex's dictation
(`chatgpt.com/backend-api/transcribe`) writes it down, which goes on working while voice calls are refused; its own limit is
unknown, and OpenAI's answer suggests that it keeps recordings for 30 days. Coco AI (`step`, feature `assistant`, docs/ai/API.md)
writes the answer, and Android's own text-to-speech reads it aloud (`Speaker.kt`). It takes turns: nothing is heard while it thinks
or speaks, and Stop ends an answer.

If the dictation fails too, `/ask` says `dictation`, and for the rest of the conversation the phone's own speech recognition
(`Listener.kt`) listens instead and sends the text. It needs the microphone for itself, so the sentence that failed has to be
said again. "Always use the simple voice" in the app's settings never calls the voice model.

## API

Base `https://assistant.cocoparrot.com/api/v1`, `Authorization: Bearer <Coco Auth access token>`. Errors are `{ error }`; what
OpenAI refused comes as `502`.

| Call | Answer |
|---|---|
| `GET /chatgpt` | `{ connected }` |
| `POST /chatgpt/connect` | `{ userCode, url, intervalSec }`: enter the code at `url`, it works for 15 minutes |
| `POST /chatgpt/poll` | `{ connected }`: ask every `intervalSec` seconds |
| `DELETE /chatgpt` | `{ connected: false }`; also ends a running call |
| `GET /conversations?before=` | `{ conversations: [{ id, title, summary, updatedAt }] }`, the latest first, 50 at a time; `before` is the `updatedAt` of the last one of the page before |
| `GET /conversations/<id>` | the same of one, with its `messages: [{ role, text, at }]` and `steps: [{ id, at, ms, name, input, ok, output, picture }]` (`ms` is null while it isn't done); `404` if nothing was said in it |
| `DELETE /conversations/<id>` | 204; for good, also out of Coco's memory |
| `GET /conversations/<id>/report` | all of it as one HTML page, with the pictures (the newest 10 MB) |
| `PUT /steps/<id>/picture` | 204; body a JPEG: the screen after a `do` with this id. The first one counts |
| `GET /steps/<id>/picture` | that JPEG |
| `POST /chat` | a stream, below |
| `POST /call` | a stream, below |
| `POST /ask` | the simple voice, below |
| `GET /speech/en-1.zip`, `/speech/fa-1.zip` | the models for layer 1, from the R2 bucket `coco-assistant-speech` |
| `POST /done` | 204; body `{ id, ok, text, picture? }`: what came of a `do`, in words for the model (20 000 characters), and a JPEG of the screen in base64. After 8 seconds it isn't waited for, or 50 where the user may be asked |

The login is stored in the user's Durable Object and renewed there. If OpenAI ends it, the app offers to connect again.

### `/call`

Body: `{ conversation, sdp, timeZone, locked, voice?, prompt?, languages? }`: the conversation's id (a UUID; a new one begins a conversation), the WebRTC offer, whether the phone is locked (without it: yes), one of the `VOICES` in `src/voice.ts` (another one is ignored), who
Coco should be (at most 4000 characters are used), and the codes of the phone's languages, a hint for when it is loud. The answer is `application/x-ndjson`, one message a line, for as long as the
call lasts; an empty line every 10 seconds means nothing.

| Message | Meaning |
|---|---|
| `{ type: "answer", sdp }` | the WebRTC answer |
| `{ type: "speaking", role, text }` | the next piece of what `user` or `assistant` is saying |
| `{ type: "said", role, text }` | the whole of it |
| `{ type: "do", id, action, learn? }` | the phone is to do this (`Action` in `src/phone.ts`) and say so with `/done`; from now on by itself when it hears the sentence `learn`; also in the stream of `/ask` |
| `{ type: "mood", quiet, working }` | whether the voice is to be silenced, and whether the text model is busy |
| `{ type: "error", reason, until? }` | the call can't go on; the stream ends |

`reason` is `limit` (the plan's voice time is used up, until `until` in milliseconds if OpenAI says so), `login` (ChatGPT must be
connected, again) or `failed`. The phone has the words for each; what OpenAI really answered is in the worker's log.

The phone hangs up by closing the request, the server by ending the stream.

### `/chat`

Body: `{ conversation, text, timeZone, prompt? }`, the text at most 32 000 characters. The same kind of stream: `speaking` of the
`assistant` piece by piece, `do` where the phone is to act, then `said` with the whole answer, or what there is of it, and
after that an `error` if it failed. A stream without a `said` means that the question wasn't kept.

### `/ask`

`multipart/form-data`: `file`, a WAV of at most 8 MB, and `request`, JSON `{ conversation, timeZone, locked, prompt?, text? }`.
The last 30 messages of the conversation are used. The answer is the same kind of stream: `said` of the `user` (empty text: nothing was
understood, and no answer follows), then a `do` and nothing more if that was a command and worked, or else `said` of the `assistant` with its `language` ("en") if known, or an `error`, whose
`reason` is `dictation` when the recording couldn't be written down. With `text`, what the phone understood by itself, no `file` is
needed.

## Android

`AssistActivity` handles `android.intent.action.ASSIST`, which is enough for Android to list the app under "Digital assistant
app"; only the user can choose it there. The card also opens over the lock screen (`showWhenLocked`) without
unlocking: anyone who holds the phone can talk to Coco there, but for the apps and earlier conversations it asks to unlock the phone. Whatever leaves the card asks to
unlock first. Xiaomi's phones show it there only with their own switch "Show on Lock screen" on; the app says so while it is off
(`Xiaomi` in `core:common`). The microphone is used only while the
card or its bar is on the screen.
