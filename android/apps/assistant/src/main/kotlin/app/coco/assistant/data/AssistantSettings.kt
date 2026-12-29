package app.coco.assistant.data

import app.coco.core.common.KeyValueStore

class AssistantSettings(kv: KeyValueStore) {
  /** What the assistant calls itself. */
  var name by kv.stringOr("name", "Jarvis")
}
