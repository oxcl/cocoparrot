# Coco Assistant

An assistant one talks to: `android/apps/assistant`. It has no server part and nobody signs in to it. It uses the user's own ChatGPT plan, which
**Coco Cloud** lends it, and what it keeps (voice, conversations) is on the phone.

## A conversation

1. `AssistActivity` opens as a card: the phone's assistant gesture, or **Talk** in the app. It listens at once and connects meanwhile
   (`CallModel`); what was said before is made up for, a little faster (`Ear`). When the card leaves the screen, the call ends.
2. **GPT Live** (`GptLive`, `VoiceLink`): the call Codex makes (`chatgpt.com/backend-api/codex/realtime/calls`, then a control socket at
   `api.openai.com/v1/live/<call>`), sound over WebRTC. None of this is a documented
   API: when it breaks, compare with the current Codex source.
3. **The helper** (`Helper`): what GPT Live hands over goes to GPT-6 Luna in fast mode on the same plan, with web search and the tools in `Phone`
   (apps, camera, flashlight, timer, alarm, volume, end). GPT Live says its sentences as they come.

## Where the login comes from

Coco Cloud, as all AI does (the owner's decision, 29 December 2026): AI → **Live conversation** says who does it, for now ChatGPT or nobody. `ChatGpt` asks
Coco Cloud on this phone (`CocoCloud.live`), which asks the person's server for access that is good for some days
([`../ai/API.md`](../ai/API.md), "Live conversation"). It is kept sealed, so a conversation begins without asking; asked again when ChatGPT refuses it,
when it is nearly over, when the settings are opened and after each conversation. Without it the card, the first start and the settings lead to that page in Coco Cloud.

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

Settings → **Speed test** (`quick/`): one press, one sentence in English, written down by Telegram's TinyASR on the phone and by GPT Live from
the same sound. The question is whether a model on the phone is quick enough to bridge the time until GPT Live is connected, to work offline, and
for commands that need no thinking ("turn on the flashlight" already works there). It isn't part of a conversation yet.

- The model comes from `core:speech`, which Coco Dictation has too, but runs in this app: no other app has to start first. Not on 32-bit phones.
- There is no pack of only English. On the owner's recordings `en-ru-uk` got the most words right of the four with it, and is told to
  listen for English only. Speed counts most: its quick way (`quick`, no search for the likeliest words) showed the words soonest, with no more
  of them wrong. More than two threads made it hardly quicker. Loading takes longest, so it is loaded when the page opens.
- It listens while one talks (`QuickEar`): words come every 0.32 s, and are corrected until the sentence is over.
- Kirinki-110M was tried before it (until 30 December 2026). The owner found it useless.
- GPT Live gets the sound as in a real conversation (`Talk`, `VoiceLink`), but is told to be silent, and isn't played.

## Not there yet

Seeing and using other apps, remembering things between conversations, and going on while another app is open. The app before
26 December 2026 had some of it (git history, `ccb1ae7b`).
