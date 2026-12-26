# Coco Lab

A page to find out how the next Coco Assistant should work, one part at a time: https://assistant.cocoparrot.com, for accounts with the app
`assistant` in Coco Auth. The old phone app is gone; its code is in the git history before 26 December 2026. Deciding, answering and speaking
were tried here too and are in the history (`3bf6be7e`).

## Now: speech to text

The owner wants it fast first of all, in English, Persian, Armenian, German and Russian, perhaps more. The whole sentence right after it
ends is enough; it needn't appear while speaking. The owner picks the models and judges them on the page.

- The page (`public/lab.js`) opens the microphone, cuts the sound into sentences at pauses (`public/sound.js`) and sends each one to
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
