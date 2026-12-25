package app.coco.assistant.instant

import app.coco.assistant.data.Action
import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** The user's own ways of saying something, which the text model has found to always mean the same. */
class Learned(kv: KeyValueStore) {
  private var kept by kv.string("learned")
  private val _all = MutableStateFlow(kept?.let { CocoJson.decodeFromString(FORMAT, it) } ?: emptyMap())
  val all: StateFlow<Map<String, Action>> = _all

  /** A sentence that turns out to mean different things isn't one to keep. */
  @Synchronized fun add(sentence: String, action: Action) = when (_all.value[sentence]) {
    action -> Unit
    null -> keep((_all.value + (sentence to action)).entries.toList().takeLast(MOST).associate { it.toPair() })
    else -> forget(sentence)
  }

  @Synchronized fun forget(sentence: String) = keep(_all.value - sentence)

  private fun keep(all: Map<String, Action>) {
    _all.value = all
    kept = CocoJson.encodeToString(FORMAT, all)
  }

  private companion object {
    const val MOST = 200
    val FORMAT = MapSerializer(String.serializer(), Action.serializer())
  }
}
