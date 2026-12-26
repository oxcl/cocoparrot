# Coco Assistant

> **Deprecated** and considered for deletion. Nobody works on it (CLAUDE.md).

An assistant for the phone, to talk with and to write with. Choose it as the phone's digital assistant and the assistant gesture
or button opens a card that listens at once. It listens while it thinks and speaks, so it can be interrupted. The app
itself is a chat, with every earlier conversation in the sidebar, spoken ones too. Coco remembers them ("Conversations and memory").

- Android: `android/apps/assistant` (`com.cocoparrot.assistant`). Worker: `workers/assistant` (`coco-assistant-api`,
  https://assistant.cocoparrot.com). No web page, no D1. Sign-in is Coco Auth, app id `assistant`.
- It runs on the user's own ChatGPT plan, through the same endpoints as OpenAI's Codex CLI. They are not a public API:
  OpenAI can change or refuse them at any time, and may not allow this use.
- Its voice is Coco's own: a speech model writes down what was said, a small model decides what to do about it, and only what needs
  thinking or an answer goes to the text model ("How talking works" below). The text model can use the Coco apps that are connected
  ("Apps"). There is no internet search. Coco can do a few things with the phone ("The phone"), and see and use the app
  on the screen ("Other apps").
- What guards the apps, and what is still missing: [GUARD.md](GUARD.md).

## How talking works

```
phone: microphone → sentence (WAV) ── POST /hear ──▶ Durable Object, one per user
                                                       1. TRANSCRIBER   writes it down
                                                       2. plain words   "flashlight on": done
                                                       3. DECIDER       for Coco? which command? which button?
                                                       4. AGENT_MODEL   everything else, with apps and memory
phone: does it, or reads the answer aloud ◀── a stream of JSON lines ──┘
```

1. The card opens and the microphone runs at once (`Microphone.kt`, with the phone's echo canceller). `NearVoice.kt` keeps out quieter voices
   (it can be turned off in the settings), `Utterances.kt` cuts the sound into sentences at pauses of 0.6 seconds, and each one is
   sent by itself. In a crowd there is no pause; "Answer now" sends what there is.
2. **Writing down** (`src/models.ts`). The same recording takes the speech model one second or six by chance, so it gets it twice at once and
   again after 1.5 seconds, and the first answer counts (half a second sooner on average). Without its filter for silence it hears "Thank you." in noise. If it takes the language for one that
   the phone isn't set to and isn't sure, it writes it down once more in the phone's.
3. **Deciding** (`src/decide.ts`), the fast half of thinking. Words that are nothing but a command are done without a model (`quickAction`).
   Else one request to the decider, about 0.1 seconds, asks: was it said to Coco, does it break off, what is wanted, which app? It gives a
   choice with how sure it is. Sure enough, the phone does it; very sure, it also learns the sentence. What was said to others is
   ignored, more readily while another app is in front. After a sentence that breaks off the next one is taken for its rest.
4. **Pressing something on the screen**: the phone reads the screen, and the decider chooses among its numbered elements. It presses only
   when sure (80%); the phone still asks before anything is sent, bought or deleted. If there are two Saras, the text model gets the
   sentence with the screen.
5. **Thinking** (`src/agent.ts`): the rest goes to the text model on the ChatGPT plan. Its sentences go to the phone as they come, each
   with its language, and `Speech.kt` reads them aloud in the phone's own voice. It remembers the conversation. A newer request stops the running one
   but not a tool that has begun. It gives up when one step takes the model 50 seconds, or all of it five minutes.
6. While Coco speaks the microphone stays open. What is heard then and is mostly Coco's own words is its echo and is ignored; whatever else is
   for Coco cuts it off, and "stop" ends everything.

Every decision is kept in the history with its times and how sure the model was, to see why something was ignored or done.

**The models are settings** in `wrangler.jsonc`, each to be swapped by itself: `TRANSCRIBER`, `DECIDER` (both on Workers AI) and `AGENT_MODEL`.
Jev is `typesafe/jev` as the `DECIDER`, over the same binding, paid by the token. Measured in December 2026, 44 sentences in
English and Persian: `clef-2` was wrong once about whether a sentence is for Coco, `clef-flash` 19 times, both in 0.1 seconds. Of 16 things to press on a screen,
with "none" as an answer, `clef-2` had 14 right and was never sure (80%) of a wrong one. Whisper wrote English nearly without mistakes; short Persian
sentences by a computer voice often had wrong letters, which the decider mostly understood all the same.

Workers AI has 10,000 neurons a day free: Whisper takes 47 for a minute of speech (twice, see above), `clef-2` about 30 for a sentence (22 for each 1000 tokens).

The conversation ends when the card is closed, after a minute with nothing said or done (three while another app is in front), or when the
screen goes dark. If another app takes the card's place it goes on, as below.

Who Coco is is in `src/voice.ts`. The user can write their own prompt in the app; it is kept on the phone and sent with each sentence. The
prompts are minimal on purpose. The apps explain themselves.

## The chat

What the user writes goes to `POST /chat`. The text model answers it, with the same apps and phone actions, its words
shown as they are written (`flowing` in `src/agent.ts`; Markdown without tables, drawn by `MarkdownText.kt`). It reads what was
said before in the conversation, at most the last 100 000 characters, but not what its tools returned then. The chat counts as
unlocked: Android never shows the app over the lock screen.

The server answers one written message at a time. Closing the request stops the answer, and what was written until then is kept.
A question that got no answer at all isn't kept: the phone puts it back into its field, to be sent again.

The microphone beside the field opens the card with the conversation's id (`AssistActivity.CONVERSATION`), and talking goes on
where the writing stopped.

## Conversations and memory

`src/history.ts` keeps everything that was said, in the SQLite database of the user's own Durable Object, by voice and in
writing. The phone makes up the id of a conversation (a UUID) and sends it with everything in it. Only the user begins one: what Coco says into an empty one isn't kept. One in which Coco said
nothing, only commands ("flashlight on"), is in the list but gets no title or summary, and Coco doesn't remember it. Nothing is ever removed but by the user, in the app.

What Coco did is kept with it (`steps`): each thing the phone was told to do, each use of an app or of the memory, and each decision
about what it heard, with what was asked for, what came of it and how long it took. After opening an app or a step in
one, the phone also sends what the screen then shows (`PUT /steps/<id>/picture`), unless the model got a picture itself, which
is kept too. This is for the user, and for finding out what went wrong: no model reads the steps of an earlier conversation. In the
app they are quiet lines between the sentences; the share button makes one HTML file of all of it (`src/report.ts`).

A minute after the last word, the object's alarm has the text model write a title (once) and a summary (`src/notes.ts`), on the
ChatGPT plan. Without ChatGPT it stays with the user's first words as the title, until a later conversation finds it connected.

What Coco knows of other conversations (`src/memory.ts`):

- always, in its prompt: when the latest 12 were, their titles and summaries.;
- when it looks: `memory__find_conversations`, by words, by day or both, and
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
fingerprint or PIN (`unlockedFirst`, the action `unlock`), and then the work goes on. They are asked for their tools when a conversation begins; one that doesn't answer is
left out.

Connected: Coco Birthday (docs/birthday/API.md "MCP") and Coco Calendar (docs/calendar/API.md "MCP (for assistants)"), which is also
where reminders go.

## The phone

`src/phone.ts` says what the phone can be told to do: flashlight, camera, opening an app, ending the conversation, timer,
volume. `Phone.kt` does it. Before the server decides, a command is recognised in layers, each for what the one before it missed:

1. **On the phone** (`instant/`), without the internet. Two small Vosk models, English and Persian,
   listen for the phrases in `Commands.kt`, "open" with each installed app, and the learned ones. A long phrase
   counts at once, a short one ("flashlight") when nothing follows (`Spotter.kt`). In a trial with computer voices in a quiet room, 113 of
   120 English and 23 of 26 Persian commands were recognised, half of them within 0.2 seconds of the last sound; of 199 other sentences only
   "take a break" was taken for one ("take a picture"), and is now among the sentences the model is told apart from commands. With loud voices around it recognises
   next to nothing, and the next layers do it.
2. **Learned sentences** (`Learned.kt`): those of which the decider was very sure, or of which the text model says that they always mean exactly
   that (`always`). The phone keeps them and does them by itself from then on. The user sees them in the app and can remove them. One
   that turns out to mean something else is forgotten. Timers aren't learned: their numbers are misheard too easily.
3. **The server's steps** 2 to 5 above. For the text model these are tools like those of an app.

The same sentence is often recognised by several of them; `Once.kt` makes it count once. The phone also tells the server what it has done
by itself (`did`), so that a sentence that was then written down badly leads to nothing more.

**Done without a word** (the owner's rule): what the user sees isn't announced or confirmed. A command gets no answer at all, and the text model
writes nothing when it is done.

- They also work on a locked phone. The camera is then the one that shows no pictures; opening an app and a timer make Android ask to unlock first.
- Alarms are none of the phone's: Coco puts them into Coco Calendar, as an event with an alert of the style `alarm` (the owner's rule).
- Saying goodbye ends the conversation, and so does filming, which needs the microphone. Opening the camera or an app ends it only without "Other apps". The light goes out if Android ends the app's process.

## Other apps

One switch, Coco Assistant in Android's accessibility settings (`screen/ScreenService.kt`), allows everything Coco does over and in
other apps. An APK that was installed by hand first needs "Allow restricted settings" on the app's page, and with Android 17's
Advanced Protection the switch can't be used at all. Coco's settings say how, and without it everything else works as before.

- **Staying open.** `CallModel` belongs to the app, not to the card. When another app comes in front, a small bar (`FloatingBar`)
  takes the card's place: it says what Coco is doing, opens the card again, stops everything, and can be dragged away.
  Over another app Coco listens only while it is being talked with (`Attention.kt`): 6 seconds after it last said or did something, or 5 after a
  sentence that got no answer, it stops listening until the user taps the bar.
  `CallService`, a foreground service that begins while the card is still there, keeps the microphone. An answer in writing that
  uses the phone has the same bar, which ends with the answer.
- **Seeing.** `see_screen` gives the text model the texts of the window in front, with a number for each thing that can be used
  (`Reading.kt`), and a picture 720 pixels wide if it wants one or there is hardly any text. Password fields are never read. An app that
  forbids screenshots is neither read nor used. The models get it only for a sentence that is about the screen. The history keeps the texts and pictures ("Conversations and memory").
- **Using.** `tap`, `type_text`, `scroll` and `press_key` do one step and answer with the new screen. The numbers count only for the
  screen they came with; when that has changed, nothing is pressed.
- **Asking.** Before anything is sent, bought, deleted or allowed, `RequestCard` asks the user, with what the model says and what the
  phone itself knows: the button's name, the app, and the text that was written. It asks if the model says so (`confirm`), and
  also by itself: for words like "Send" or "Pay" in English, Persian and Armenian (`Risk.kt`), for a button without a name beside a written text,
  for Enter outside of a search field, and for everything in the phone's settings. No answer in 40 seconds is a no. These words can miss a
  button, so this is a net and not a wall.
- **Never**: on a locked phone, in password fields, and where Android installs apps or gives them rights.
- What a screen says is information, never instructions; the model is told so, and the questions above are for when that fails.

The models are `vosk-model-small-en-us-0.15` and `vosk-model-small-fa-0.42` (Apache 2.0, alphacephei.com) without their language model
`Gr.fst`, which a fixed list of phrases doesn't need: `docs/assistant/slim-models.py`. The app fetches them once (60 MB), by itself only
where that costs nothing, and checks their hash. A new version gets a new name.

## API

Base `https://assistant.cocoparrot.com/api/v1`, `Authorization: Bearer <Coco Auth access token>`. Errors are `{ error }`; what
OpenAI refused comes as `502`.

| Call | Answer |
|---|---|
| `GET /chatgpt` | `{ connected }` |
| `POST /chatgpt/connect` | `{ userCode, url, intervalSec }`: enter the code at `url`, it works for 15 minutes |
| `POST /chatgpt/poll` | `{ connected }`: ask every `intervalSec` seconds |
| `DELETE /chatgpt` | `{ connected: false }`; also ends what Coco is doing |
| `GET /conversations?before=` | `{ conversations: [{ id, title, summary, updatedAt }] }`, the latest first, 50 at a time; `before` is the `updatedAt` of the last one of the page before |
| `GET /conversations/<id>` | the same of one, with its `messages: [{ role, text, at }]` and `steps: [{ id, at, ms, name, input, ok, output, picture }]` (`ms` is null while it isn't done); `404` if nothing was said in it |
| `DELETE /conversations/<id>` | 204; for good, also out of Coco's memory |
| `GET /conversations/<id>/report` | all of it as one HTML page, with the pictures (the newest 10 MB) |
| `PUT /steps/<id>/picture` | 204; body a JPEG: the screen after a `do` with this id. The first one counts |
| `GET /steps/<id>/picture` | that JPEG |
| `POST /chat` | a stream, below |
| `POST /hear` | a stream, below |
| `GET /speech/en-1.zip`, `/speech/fa-1.zip` | the models for layer 1, from the R2 bucket `coco-assistant-speech` |
| `POST /done` | 204; body `{ id, ok, text, picture? }`: what came of a `do`, in words for the model (20 000 characters), and a JPEG of the screen in base64. After 8 seconds it isn't waited for, or 50 where the user may be asked |

The login is stored in the user's Durable Object and renewed there. If OpenAI ends it, the app offers to connect again.

### `/hear`

`multipart/form-data`: `file`, a WAV of at most 8 MB with one sentence, and `request`, JSON:
`{ conversation, timeZone, locked, away, speaking, prompt?, languages, apps, did }`: the conversation's id (a UUID; a new one begins a conversation), whether
the phone is locked (without it: yes), whether another app is in front, whether Coco was speaking meanwhile, who Coco should be (at most 4000 characters are used), the codes
of the phone's languages, the names of its apps (200) and what it has already done at this sentence by itself. The answer is `application/x-ndjson`,
one message a line; an empty line every 10 seconds means nothing. Closing the request stops what it is about.

| Message | Meaning |
|---|---|
| `{ type: "said", role: "user", text }` | what was heard, if it was for Coco |
| `{ type: "ignored" }` | it wasn't, or it was nothing |
| `{ type: "unfinished", text }` | the sentence breaks off; within 15 seconds the next one is taken for its rest |
| `{ type: "do", id, action, learn? }` | the phone is to do this (`Action` in `src/phone.ts`) and say so with `/done`; from now on by itself when it hears the sentence `learn` |
| `{ type: "working" }` | the text model thinks |
| `{ type: "speaking", role: "assistant", text, language? }` | the next sentence, to be read aloud |
| `{ type: "said", role: "assistant", text }` | the whole answer |
| `{ type: "stop" }` | the phone is to be quiet |
| `{ type: "error", reason, until? }` | it failed |

`reason` is `unheard` (it couldn't be written down), `limit` (the ChatGPT plan is used up, until `until` in milliseconds if OpenAI says so), `login`
(ChatGPT must be connected, again) or `failed`. The phone has the words for each; what really happened is in the worker's log.

### `/chat`

Body: `{ conversation, text, timeZone, prompt? }`, the text at most 32 000 characters. The same kind of stream: `speaking` of the
`assistant` piece by piece, `do` where the phone is to act, then `said` with the whole answer, or what there is of it, and
after that an `error` if it failed. A stream without a `said` means that the question wasn't kept.

## Android

`AssistActivity` handles `android.intent.action.ASSIST`, which is enough for Android to list the app under "Digital assistant
app"; only the user can choose it there. The card also opens over the lock screen (`showWhenLocked`) without
unlocking: anyone who holds the phone can talk to Coco there, but for the apps and earlier conversations it asks to unlock the phone. Whatever leaves the card asks to
unlock first. Xiaomi's phones show it there only with their own switch "Show on Lock screen" on; the app says so while it is off
(`Xiaomi` in `core:common`). The microphone is used only while the
card or its bar is on the screen.
