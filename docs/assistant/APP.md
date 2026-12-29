# Coco Assistant

An assistant one talks to: `android/apps/assistant`. No server, no Coco account. It uses the user's own ChatGPT plan, and everything it
keeps (login, voice, conversations) is on the phone.

## A conversation

1. `AssistActivity` opens as a card: the phone's assistant gesture, or **Talk** in the app. It listens at once and connects meanwhile
   (`CallModel`); what was said before is made up for, a little faster (`Ear`). When the card leaves the screen, the call ends.
2. **GPT Live** (`GptLive`, `VoiceLink`): the call Codex makes (`chatgpt.com/backend-api/codex/realtime/calls`, then a control socket at
   `api.openai.com/v1/live/<call>`), sound over WebRTC. The login is Codex's own, with a code (`ChatGpt`). None of this is a documented
   API: when it breaks, compare with the current Codex source.
3. **The helper** (`Helper`): what GPT Live hands over goes to GPT-6 Luna in fast mode on the same plan, with web search and the tools in `Phone`
   (apps, camera, flashlight, timer, alarm, volume, end). GPT Live says its sentences as they come.

## Interrupting it, and who may

GPT Live alone hears itself, stops late and remembers what nobody heard. So `CallAudio` takes the sound away from WebRTC on both sides and `Talk`
decides, every 10 ms, what the model hears and what sounds:

- `Into` notices from the loudness that somebody speaks into it, and pauses (`Mouth`). If the sound is gone then, it had heard itself and goes on.
- `Guard` keeps silence between the model and the microphone while only it speaks, and other people out as soon as the voice is known not to be
  the user's (`Voiceprint`: WeSpeaker's CAM++ on ONNX Runtime, 29 MB, downloaded once a voice was recorded). Without a recorded voice anyone may interrupt.
- Once it is the user, the rest of the answer never sounds, and GPT Live is told how much was heard. The history strikes the rest through.
- The phone's own echo canceller does the rest: our player and the microphone both run as a phone call (`USAGE_VOICE_COMMUNICATION`), and WebRTC's
  own player is muted. Don't switch off `googEchoCancellation`: it takes the phone's along.

The numbers were found on the owner's recordings in the lab ([`LAB.md`](LAB.md)); `TalkTest` holds the behaviour.

## The speed test (an experiment)

Settings → **Speed test** (`quick/`): one press, one sentence in English, written down by Kirinki-110M on the phone and by GPT Live from the same
sound. The question is whether a model on the phone is quick enough to bridge the time until GPT Live is connected, to work offline, and
for commands that need no thinking ("turn on the flashlight" already works there). It isn't part of a conversation yet.

- `KirinkiStore` downloads the ONNX version (193 MB) when asked, and `Kirinki.prepare` has ONNX Runtime optimise it once on the phone: that halves
  the time to load it. The makers' own 76 MB version needs their Android library, which isn't on Maven.
- The model only knows whole sounds. `QuickEar` reads the sentence again every 60 ms while it grows, and begins anew after a pause.
- GPT Live gets the sound as in a real conversation (`Talk`, `VoiceLink`), but is told to be silent, and isn't played.

## Not there yet

Seeing and using other apps, remembering things between conversations, and going on while another app is open. The app before
26 December 2026 had some of it (git history, `ccb1ae7b`).
