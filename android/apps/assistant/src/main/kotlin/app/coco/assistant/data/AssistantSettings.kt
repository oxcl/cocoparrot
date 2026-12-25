package app.coco.assistant.data

import app.coco.core.common.KeyValueStore

/** How Coco should be, kept on this phone and sent with everything the user says. */
class AssistantSettings(kv: KeyValueStore) {
  /** Who Coco should be, in the user's words; empty for the usual Coco. */
  var prompt by kv.stringOr("prompt", "")

  /** Hear only who talks close to the phone (`NearVoice`). */
  var onlyNear by kv.boolean("onlyNear", true)

  companion object {
    const val MAX_PROMPT = 4_000
  }
}
