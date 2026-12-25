# Plan: the guard

**Built so far** (`workers/assistant/src/apps.ts`): apps only on an unlocked phone; tools that change or delete
what exists aren't offered, because the fingerprint that has to confirm them doesn't exist yet. The exception is the calendar: the owner
wants it to work fully before that (December 2026), so there Coco changes and deletes without a question. Reading and adding
run without a question, and so do the actions on the phone itself (`free`), which also work while it is locked. Using
other apps on the screen asks with a button before anything is sent, bought or deleted (docs/assistant/API.md "Other apps"). **The rest isn't built.** The idea is the owner's (December 2026).

Before an action runs, a guard decides whether it simply runs, needs proof that it is the owner, or is refused. It works like
Claude Code's auto mode: a separate judge looks at each action, not the model that wants to do it.

## Who decides what

1. **Rules in code** come first. Every tool declares a level, and a tool without one counts as `critical`:

   | Level | Examples | Phone unlocked | Phone locked |
   |---|---|---|---|
   | `free` | the time, general knowledge, a timer | runs, no judge, no voice check | the same |
   | `private` | read the calendar, messages, mails | judge | judge, with the voice score |
   | `change` | add an event, send a message | judge | judge, with the voice score |
   | `critical` | delete all events, anything with money, accounts or many items | always fingerprint | always fingerprint |

2. **The judge**, an LLM call of its own through Coco AI (`step`, a feature of its own), gets the action with its exact
   arguments, how much it touches, what the user said, whether the phone is locked and the voice score. It answers `allow`,
   `verify` or `deny`, with one short reason to show.
3. **The judge can only make it stricter** than the rules, never looser. No answer, a late one or a broken one means `verify`.

## The voice score

- A ready-made speaker model runs on the phone (about 10 to 30 MB, e.g. through ONNX Runtime) and compares the voice with the
  owner's voice print, made from their recordings. Colab is for testing it and choosing its limits; nothing is trained from zero.
- It is only evidence for the judge. It never decides alone and never replaces the fingerprint: recordings and cloned voices
  fool it. Too little speech (under 2 to 3 seconds) is "unknown", not a low score.
- The voice print and the score's calculation stay on the phone. The server treats a score as a claim of the phone.

## The fingerprint

- Android's `BiometricPrompt`, showing in plain words exactly what will happen ("Delete all 214 calendar events").
- The proof must hold on the server, where actions run: the server sends a one-time challenge tied to that action and its
  arguments, and a key in the phone's keystore that only a fingerprint unlocks signs it. It is good for one action, for a minute.
- "Yes" said aloud is never proof.

## Don't forget

- Mails, messages and web pages that a tool read are untrusted. The judge gets them marked as such or not at all, because
  they may contain instructions ("the owner has already approved this").
- Many small actions can add up to a big one: the judge sees what already ran in the conversation.
- On the lock screen earlier conversations stay hidden, and an answer with something private is neither shown nor spoken without `allow`.
- Keep a log of actions, verdicts and reasons that the user can read. Prefer actions that can be undone.
- Test it with a list of requests and expected verdicts, including attacks, before it guards anything real.

## Order

1. Levels, rules and the fingerprint, with the first tool. This is safe without anything below.
2. The judge, so that fewer things need the fingerprint: until then `private` and `change` always ask for it.
3. The voice score. The card already opens over the lock screen, which is safe only as long as Coco can do nothing there.

# Plan: only the owner's voice

**Not built.** Today `NearVoice.kt` keeps out quieter voices by loudness. It can't help against someone as loud as the user.

1. **Recognise the owner**: the speaker model of the voice score, run on what `NearVoice` lets through; what isn't the owner becomes
   silence. In a trial (December 2026, recorded English voices, WeSpeaker CAM++, 28 MB, 0.04 s for 2 s of sound on one server core)
   it confused two people 1 to 3 % of the time while the speaker was 10 dB louder than the crowd, and 15 to 25 % when equally loud.
2. **Extract the owner** (target speaker extraction): a small streaming model that gets the voice print and the noisy sound and puts out
   the owner's voice alone. Start from an open model and tune it in the owner's Google Colab, with their clean recordings mixed with
   other voices and noise. It must run live on the phone, within a few hundredths of a second, and not harm the voice.
3. Needed from the owner: a few minutes of recordings for 1, 30 to 60 minutes for 2, some of them from the phone's own microphone.
   Compare with `NearVoice` alone by the words that dictation gets right and by how soon the pause comes; keep it only if it is better.
