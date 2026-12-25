package app.coco.assistant.data

import app.coco.core.common.KeyValueStore

/** How Coco should be, kept on this phone and sent with every call. */
class AssistantSettings(kv: KeyValueStore) {
  /** One of [VOICES], or null for the usual one. */
  var voice by kv.string("voice")

  /** Who Coco should be, in the user's words; empty for the usual Coco. */
  var prompt by kv.stringOr("prompt", "")

  /** Hear only who talks close to the phone (`NearVoice`). */
  var onlyNear by kv.boolean("onlyNear", true)

  /** Never call the voice model, so that the plan's voice time isn't used. */
  var alwaysSimple by kv.boolean("alwaysSimple")

  companion object {
    /** The voices OpenAI has for this model (`VOICES` in the server's src/voice.ts). */
    val VOICES = listOf(
      "arbor", "breeze", "cove", "ember", "juniper", "maple", "sol", "spruce", "vale", "aube", "bubbie", "haetsal", "hanul", "himari", "leher", "miko",
      "neer", "rindo", "rio", "rivage", "sonna", "tinta", "viola",
    )
    const val MAX_PROMPT = 4_000
  }
}
