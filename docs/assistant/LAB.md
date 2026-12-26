# Coco Lab

A page to find out how the next Coco Assistant should hear, decide and answer: https://assistant.cocoparrot.com, for accounts with the app
`assistant` in Coco Auth. The old phone app is gone; its code is in the git history before 26 December 2026.

## How it works

The page (`public/lab.js`) opens the microphone, cuts the sound into sentences at pauses (`public/sound.js`) and sends each one to
`POST /api/hear`. The worker gives it to every **setup** that is ticked, side by side, and answers with a line of JSON as each gets there.

- A setup (`src/setups.ts`) is an ear, which writes the sentence down (`src/hear.ts`), and a decider, a model that only chooses
  (`src/decide.ts`): was it said to Coco, does it break off, what is wanted, which app, what on the screen? Clef Omni needs no ear.
  A setup can hand over to another one when it isn't sure. To try a new model, add a line there.
- Coco follows one of them. What that one leaves open goes to the text model on the ChatGPT plan (`src/think.ts`), whose answer is read aloud
  by Deepgram's Aura (English) or the browser. The phone is pretended: a tool only says what it would do.
- **Test sentences**: the user says what a sentence should have led to, and it is kept with its recording in their Durable Object
  (`src/lab.ts`), never in this repository. "Try them all" runs the ticked setups over all of them and counts.
- "After you stopped" is the time the user feels: the pause, the way there and back, and the models.

## Measured so far (26 December 2026)

A few sentences by computer voices, so only a first idea:

| Model | Time | Found |
|---|---|---|
| Whisper Large v3 Turbo | 1.2 to 2 s, sometimes 6 | English and Persian |
| Nova 3 | 0.45 s | English as good as Whisper; has no Persian and writes nonsense for it |
| Clef 2 | 0.1 s | one mistake in 44 on "for Coco or not"; Clef Flash made 19 |
| Clef Omni, from the sound | 0.25 s | names English commands rightly, but says "not for Coco" to nearly everything, and doesn't know Persian well |

Jev (`typesafe/jev`) runs over the same binding and needs prepaid credits on Cloudflare's AI Gateway.

## Local

`npx wrangler dev` with a local Coco Auth (`docs/APKSIM.md`, steps 1 to 3); the models are the real ones and cost neurons.
Chromium takes a WAV as its microphone: `--use-fake-ui-for-media-stream --use-fake-device-for-media-stream --use-file-for-fake-audio-capture=<file>`.
