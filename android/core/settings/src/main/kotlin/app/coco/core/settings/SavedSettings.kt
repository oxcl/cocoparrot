package app.coco.core.settings

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** A setting as the server keeps it: [value] null for one that is as usual again, [at] when it was changed. */
@Serializable
data class SavedSetting(val name: String, val value: String? = null, val at: Long)

@Serializable
data class SettingsBody(val settings: List<SavedSetting>)

/** The settings of this app as names and texts; what is as usual isn't among them. */
interface SettingsHere {
  fun read(): Map<String, String>

  /** [value] null: as usual. One this version can't use changes nothing. */
  fun write(name: String, value: String?)
}

/**
 * Keeps the person's settings the same on all their phones, through their server. What was changed is found by comparing with what was known
 * ([changed]), so nothing that changes a setting has to know of this. The latest change of a setting counts, wherever it was made.
 */
class SavedSettings(private val kv: KeyValueStore, private val here: SettingsHere, private val now: () -> Long = System::currentTimeMillis) {
  /** [shown]: what [here] said after [value] was written to it, which differs for one that this version can't use. */
  @Serializable
  private data class Known(val value: String? = null, val at: Long, val shown: String? = null, val sent: Boolean = false)

  private var known: Map<String, Known>? = kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString<Map<String, Known>>(it) }.getOrNull() }

  /** Takes in what was changed on this phone. Answers what the server hasn't heard. */
  @Synchronized
  fun changed(): List<SavedSetting> {
    val before = known
    val all = before.orEmpty().toMutableMap()
    val shown = here.read()
    for (name in all.keys + shown.keys) {
      val old = all[name]
      val value = shown[name]
      if (value == old?.shown) continue
      // Of what was set before anyone kept count nobody knows when: it gives way to anything newer.
      all[name] = Known(value, if (before == null) LONG_AGO else maxOf(now(), (old?.at ?: 0) + 1), value)
    }
    if (all != before) keep(all)
    return all.filterValues { !it.sent }.map { (name, k) -> SavedSetting(name, k.value, k.at) }
  }

  /** Those of the server's settings that are newer than this phone's. */
  @Synchronized
  fun newer(server: List<SavedSetting>): List<SavedSetting> = server.filter { it.at > (known?.get(it.name)?.at ?: -1) }

  /** Applies what the [server] has now that it heard [sent]. What was changed here meanwhile stays, and is still to be sent. */
  @Synchronized
  fun merge(sent: List<SavedSetting>, server: List<SavedSetting>) {
    changed()
    val all = known.orEmpty().toMutableMap()
    val told = sent.associateBy { it.name }
    val taken = server.filter { s ->
      val mine = all[s.name]
      mine == null || s.at > mine.at || told[s.name]?.let { it.at == mine.at && it.value == mine.value } == true
    }
    for (s in taken) if (all[s.name]?.shown != s.value) here.write(s.name, s.value)
    val shown = here.read()
    for (s in taken) all[s.name] = Known(s.value, s.at, shown[s.name], sent = true)
    keep(all)
  }

  /** For a server that has none of them, as far as this phone knows. */
  @Synchronized
  fun tellAgain() {
    changed()
    keep(known.orEmpty().mapValues { it.value.copy(sent = false) })
  }

  /** What is set here is nobody's now: any account's own counts more. */
  @Synchronized
  fun forgetWhen() {
    known = null
    changed()
  }

  /** Tells the server what was changed here and takes over what was changed elsewhere. [save] answers all that the server has then. */
  suspend fun sync(save: suspend (List<SavedSetting>) -> List<SavedSetting>) {
    val mine = changed()
    merge(mine, mine.sendWith(save))
  }

  private fun keep(all: Map<String, Known>) {
    known = all
    kv.putString(KEY, CocoJson.encodeToString(all))
  }

  private companion object {
    const val KEY = "settings"
    const val LONG_AGO = 1L
  }
}

/** Sends them, in parts when they are many: the server takes no bigger request. Answers all that it has then. */
suspend fun List<SavedSetting>.sendWith(save: suspend (List<SavedSetting>) -> List<SavedSetting>): List<SavedSetting> {
  var all = emptyList<SavedSetting>()
  for (some in chunked(500).ifEmpty { listOf(emptyList()) }) all = save(some)
  return all
}

/** The server takes no longer names and values. */
fun Map<String, String>.thatFit() = filter { (name, value) -> name.length <= 1000 && value.length <= 1000 }
