# Coco Lab

The page where it was found out how Coco Assistant should work, one part at a time: https://assistant.cocoparrot.com, for accounts with the app
`assistant` in Coco Auth. **The owner decided on GPT Live, and that is now the phone app ([`APP.md`](APP.md)), which needs nothing from here.** Deciding, answering and speaking
were tried here too and are in the history (`3bf6be7e`).

## Now: hearing, knowing when it is spoken to, and answering

The owner wants it fast first of all, in English, Persian, Armenian, German and Russian, perhaps more. The whole sentence right after it
ends is enough; it needn't appear while speaking. The owner picks the models and judges them on the page, but doesn't tune: how sure is sure enough, pauses and the like are constants
in `live.js` and `lab.js` that Claude sets from what the owner sends back.

- **Live** (`public/live.js`): ElevenLabs' Scribe v3 Live, which the owner chose to go on with after liking Scribe v3. The page streams the
  microphone straight to ElevenLabs with a single-use pass from `POST /api/pass/live`, so the key stays on the server. Turn prediction ends a
  sentence, or a pause. Every word comes with its speaker.
- **"You"** (`public/voice.js`, `embed.js`): a small model in the browser (WeSpeaker's CAM++, 28 MB, through `GET /api/voice-model`, kept
  there) turns a voice into numbers and compares each sentence with a sample of the user's, which never leaves the browser. On people reading
  aloud: the same one 0.46 or more, two different ones 0.39 or less; it counts from 0.35, and from little sound a bit less is "maybe". Too short a word goes by how that speaker sounded
  before. ElevenLabs' own library can do it too, but only for recordings, not in Live.
- **For the assistant or not** (`src/gate.ts`, `POST /api/gate`): nothing bigger may run for talk that isn't meant for it. Clef 2 gets each
  sentence with the conversation before it (who, how long ago, whether it was for the assistant) and says how sure it is. The owner may
  move on to Jev. The name is Jarvis: Scribe wrote "Juno" as "جناب" in Persian.
  With a voice sample only the user can command it: what others say is context and never asked about. In the page, "Wrong"
  corrects a decision, and the next ones build on that.
- **Without waiting for Scribe** (`Live.#consider`): Scribe takes about 0.8 s to end a sentence, and its speaker labels come up to a second
  later. So the voice is checked while the user still speaks (`#follow`), and after 0.1 s of silence the draft goes to the gate, which also
  says whether they have finished. It is answered at once only if the gate is 70% sure of that; whoever hums or looks for words is left alone for 10 s,
  then it answers what is clear or asks whether they are still there.
  Scribe also gets 0.5 s of silence at once at a pause, as it counts silence in sound and not in time.
  If more words come, the answer is taken back and the longer sentence is judged. Speaker labels only correct it afterwards.
- **How sure the gate has to be** (`needed` in `public/lab.js`): 70%; 40% for the user's own voice within 30 s of an answer; and what they say in their own
  voice into an answer is for the assistant whatever the gate thinks.
- **One message** (`unanswered`, `joinUp` in `public/lab.js`): all that the user says until there is an answer is one message, however often Scribe ends
  it, and has one timer, which counts from their last word or hum.
- **Answering** (`src/answer.ts`, `POST /api/answer`): what was for the assistant goes to DeepSeek Flash, on Cloudflare (10,000 neurons
  a day are free, some 400 short answers) or on the user's DeepSeek key, or to GPT-6 Luna in
  fast mode on their ChatGPT plan (`src/chatgpt.ts`, the Codex sign-in). It gets only what was said to the assistant and its own answers,
  never what others said. It can do nothing on a phone.
- **Speaking** (`public/speak.js`): ElevenLabs' Eleven v4 Turbo ($0.04 a minute, all five languages, on the same key, which needs Text to Speech).
  The page streams whole sentences there as they are written (from half of one it makes a whole one), makes the sound 1.2 times faster itself
  (`faster.js`), over a connection that is open before there is anything to say
  (`POST /api/pass/speak` gives a single-use pass), and plays the sound as it comes. Whoever speaks into an answer pauses it
  (`Live.#onlyIt`); the user's voice, clean again then, stops it, and after a noise or somebody else it goes on. That goes by loudness: the first recording
  showed that the phone takes its voice out of the sound (it leaves 2 where the user has 1500, more only in the first 2 s) and the likeness of the user's voice
  with it. Where the phone leaves something of its voice, comparing it with
  what was played tells it from the user's (`public/echo.js`). That fails now and then, so the pause settles it:
  its own voice is gone from the microphone 0.2 s later, a person's isn't. Until then Scribe gets silence. An interrupted answer is remembered as far as it was heard. ElevenLabs' free voices end on
  31 December 2026; those it names in their place can't be used through the API on its free plan.
- **GPT Live instead of all this** (`src/gptlive.ts`, `public/call.js`, `POST /api/gpt-live`): one of the choices at the top, and the one the owner prefers since
  27 December 2026. One model of OpenAI hears, decides, thinks and speaks, on the user's ChatGPT plan the way Codex calls it. The sound goes straight between
  the page and OpenAI over WebRTC; the call and its control socket, which tells what is said, live in the user's Durable Object. What it hands over GPT-6 Luna
  answers. It is recorded and timed like the rest. Its script isn't called `gpt.js`: ad blockers stop that name.
- **Interrupting GPT Live** (`public/guard.js`, `into.js`): by itself it didn't notice the owner speaking into it, and it has no settings for that nor for whose voice
  counts. So the page stands in between. While only it speaks it gets silence. Somebody speaking into it is noticed as in `live.js` (the same `into.js`): it is
  paused in the page (`player.js`), so that the user's voice is clear again, and GPT Live gets that (`sender.js`). If it is the user, the rest of the answer is never heard,
  it is struck through, and GPT Live is told how much was heard (`POST /api/gpt-live/heard`, `session.context.append`). Somebody else is let in for
  1.2 s, until their voice is known; after that nothing passes for 15 s unless it is the user, and an answer to them isn't heard. A voice
  that spoke into it is distorted, and the owner's was taken for another one: then only that breath is kept out.
- **Its voice must be played at the phone's own rate** (`call.js`): through an `AudioContext` of 24 kHz it was in the microphone at a loudness of 345 instead of 2
  (recordings 466766e3 and f589e329, Firefox on Android), and drowned the owner out. After an interruption it is heard again only after 0.6 s of silence, because
  GPT Live often goes on with the old answer, as another turn.
- **Testing in Firefox**, which the owner uses: a downloaded Firefox needs a sound device (`pulseaudio` with `module-null-sink`), or no `AudioContext` starts.
- **Recordings** (`public/record.js`, `src/recordings.ts`): at the owner's wish every test is recorded while the microphone is on (a switch in the
  settings): the microphone's sound, what the assistant plays and when, and each decision. For a week, in the D1 database `coco-assistant`.
  `node scripts/recording.mjs list` and `node scripts/recording.mjs <folder> [id]` fetch them as WAV files and `notes.jsonl`, never into this repo.
- **The page** (`src/web.tsx`, `public/lab.js`): a conversation with the microphone under it; what one sets once is behind the button at the
  top. Under each answer a chart shows where the time went, from the user's last word on: noticing the end (ElevenLabs, with the pause),
  the voice check, the gate, the model's first word, the voice's first sound. Those are times in the browser, with the way there and back.
- The user's own keys are given on the page, checked with the service (`src/services.ts`) and kept in their Durable Object (`src/lab.ts`).

Other speech models (Whisper, Nova 3, OpenRouter's) could be compared here until the owner chose Scribe v3 Live; that is in the history
(before 27 December 2026).

## Local

`npx wrangler dev` with a local Coco Auth (`docs/APKSIM.md`, steps 1 to 3); the models are the real ones and cost neurons.
Chromium takes a WAV as its microphone: `--use-fake-ui-for-media-stream --use-fake-device-for-media-stream --use-file-for-fake-audio-capture=<file>`.
