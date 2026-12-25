package app.coco.core.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.coco.core.network.CocoJson
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * The translations this phone has, the last [max] used: what is in here is shown at once, without asking the server.
 * With a [file] they survive the app being closed. It is read in the background as soon as this is made, and
 * each answer is one line added at its end; a composable that calls [known] is drawn again when there is more.
 */
class TranslationMemory(private val file: File? = null, private val max: Int = 500) {
  @Serializable
  private data class Entry(val target: String, val text: String, val answer: Translated)

  private val entries = object : LinkedHashMap<Pair<String, String>, Translated>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Translated>) = size > max
  }
  private var version by mutableIntStateOf(0)
  private var cleared = false
  private val loading = file?.let { CoroutineScope(Dispatchers.IO).launch { load(it) } }

  /** [text] in [target] if it is here, else null. Quick, for the main thread. */
  fun known(text: String, target: String): Translated? {
    version // read, so that a composable is drawn again when it changes
    return synchronized(entries) { entries[target to text] }
  }

  /** Waits until what was kept is read. */
  internal suspend fun ready() {
    loading?.join()
  }

  internal suspend fun put(target: String, answers: Map<String, Translated>) = withContext(Dispatchers.IO) {
    ready()
    synchronized(entries) {
      answers.forEach { (text, answer) -> entries[target to text] = answer }
      version++
      // A line of its own even after one that was cut off when the process died.
      runCatching { file?.appendText(answers.entries.joinToString("") { "\n" + line(target, it.key, it.value) }) }
    }
  }

  /** For signing out. */
  fun clear() = synchronized(entries) {
    cleared = true
    entries.clear()
    version++
    file?.delete()
  }

  private fun load(file: File) {
    val lines = runCatching { file.readLines() }.getOrNull().orEmpty().filter { it.isNotBlank() }
    val kept = lines.takeLast(max).mapNotNull { runCatching { CocoJson.decodeFromString<Entry>(it) }.getOrNull() }
    synchronized(entries) {
      if (cleared) return
      kept.forEach { entries[it.target to it.text] = it.answer }
      version++
      if (lines.size > max * 2) runCatching {
        val fresh = File(file.path + ".new")
        fresh.writeText(entries.entries.joinToString("\n") { (key, answer) -> line(key.first, key.second, answer) })
        fresh.renameTo(file)
      }
    }
  }

  private fun line(target: String, text: String, answer: Translated) = CocoJson.encodeToString(Entry(target, text, answer))
}
