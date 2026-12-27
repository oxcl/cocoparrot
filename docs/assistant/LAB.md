# Coco Lab

A page to find out how the next Coco Assistant should work, one part at a time: https://assistant.cocoparrot.com, for accounts with the app
`assistant` in Coco Auth. The old phone app is gone; its code is in the git history before 26 December 2026. Deciding, answering and speaking
were tried here too and are in the history (`3bf6be7e`).

## Now: hearing, knowing when it is spoken to, and answering

The owner wants it fast first of all, in English, Persian, Armenian, German and Russian, perhaps more. The whole sentence right after it
ends is enough; it needn't appear while speaking. The owner picks the models and judges them on the page.

- **Live** (`public/live.js`): ElevenLabs' Scribe v3 Live, which the owner chose to go on with after liking Scribe v3. The page streams the
  microphone straight to ElevenLabs with a single-use pass from `POST /api/live`, so the key stays on the server. Turn prediction ends a
  sentence, or a pause. Every word comes with its speaker.
- **"You"** (`public/voice.js`, `embed.js`): a small model in the browser (WeSpeaker's CAM++, 28 MB, through `GET /api/voice-model`, kept
  there) turns a voice into numbers and compares each sentence with a sample of the user's, which never leaves the browser. On people reading
  aloud: the same one 0.46 or more, two different ones 0.36 or less; it counts from 0.4. Too short a word goes by how that speaker sounded
  before. ElevenLabs' own library can do it too, but only for recordings (in Compare models), not in Live.
- **For the assistant or not** (`src/gate.ts`, `POST /api/gate`): nothing bigger may run for talk that isn't meant for it. Clef 2 gets each
  sentence with the conversation before it (who, how long ago, whether it was for the assistant) and says how sure it is. The owner may
  move on to Jev. The name is Jarvis: Scribe wrote "Juno" as "جناب" in Persian.
  With a voice sample only the user can command it: what others say is context and never asked about. In the page, "Wrong"
  corrects a decision, and the next ones build on that.
- **Answering** (`src/answer.ts`, `POST /api/answer`): what was for the assistant goes to DeepSeek Flash on the user's key, or to GPT-6 Luna in
  fast mode on their ChatGPT plan (`src/chatgpt.ts`, the Codex sign-in). It gets only what was said to the assistant and its own answers,
  never what others said. Written only, not spoken yet, and it can do nothing on a phone.
- **Compare models**: the page (`public/lab.js`) opens the microphone, cuts the sound into sentences at pauses (`public/sound.js`) and sends each one to
  `POST /api/hear` with the ticked models. Each writes it down, side by side, and the answer is a line of JSON as each gets there.
- The models (`src/hear.ts`): Whisper Large v3 Turbo and Nova 3 on Workers AI, and every speech model of OpenRouter, from its own list. Scribe v3
  also goes straight to ElevenLabs. Those need the user's own keys, given on the page, checked with the service, and kept in their Durable
  Object (`src/lab.ts`).
- "After you stopped" is the time the user feels: the pause, the way there and back, and the model.

## Known so far (26 December 2026)

Measured with a few sentences by computer voices, so only a first idea:

| Model | Time | Found |
|---|---|---|
| Whisper Large v3 Turbo on Workers AI | 1.2 to 2 s, sometimes 6 | English and Persian |
| Nova 3 on Workers AI | 0.45 s | English as good as Whisper; has no Persian there and writes nonsense for it |

The owner finds Nova 3 good so far (their own voice, no language named).

From the makers' lists: ElevenLabs Scribe has all five languages, and so has Nova 3 at Deepgram (on OpenRouter; Armenian only if told); Grok STT and Soniox have no Armenian. Soniox isn't on OpenRouter.

## Local

`npx wrangler dev` with a local Coco Auth (`docs/APKSIM.md`, steps 1 to 3); the models are the real ones and cost neurons.
Chromium takes a WAV as its microphone: `--use-fake-ui-for-media-stream --use-fake-device-for-media-stream --use-file-for-fake-audio-capture=<file>`.
