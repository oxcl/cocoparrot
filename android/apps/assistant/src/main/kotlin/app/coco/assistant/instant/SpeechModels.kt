package app.coco.assistant.instant

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** The models for commands: too big for the app itself, so they are fetched once and kept. [fetch] writes a file of the server to a stream. */
class SpeechModels(private val folder: File, private val scope: CoroutineScope, private val fetch: suspend (file: String, to: OutputStream) -> Unit) {
  sealed interface State {
    data object Missing : State
    data class Fetching(val part: Float) : State
    data object Failed : State
    data object Ready : State
  }

  private val _state = MutableStateFlow(if (Language.entries.all(::isThere)) State.Ready else State.Missing)
  val state: StateFlow<State> = _state
  private var fetching: Job? = null
  private val loading = Mutex()
  private val loaded = mutableMapOf<Language, Model>()

  private fun home(language: Language) = File(folder, language.file)
  private fun isThere(language: Language) = home(language).isDirectory

  /** Fetches what is missing. */
  fun get() {
    if (fetching?.isActive == true || _state.value == State.Ready) return
    fetching = scope.launch(Dispatchers.IO) {
      _state.value = State.Fetching(0f)
      _state.value = try {
        val missing = Language.entries.filterNot(::isThere)
        folder.listFiles()?.filter { file -> Language.entries.none { it.file == file.name } }?.forEach { it.deleteRecursively() }
        var before = 0L
        for (language in missing) {
          install(language) { _state.value = State.Fetching((before + it).toFloat() / missing.sumOf(Language::bytes)) }
          before += language.bytes
        }
        State.Ready
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("Coco", "The speech models didn't come", e)
        State.Failed
      }
    }
  }

  private suspend fun install(language: Language, onBytes: (Long) -> Unit) {
    folder.mkdirs()
    val zip = File(folder, "${language.file}.part")
    val hash = MessageDigest.getInstance("SHA-256")
    zip.outputStream().buffered().use { file ->
      var bytes = 0L
      fetch("${language.file}.zip", object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
          file.write(b, off, len)
          hash.update(b, off, len)
          bytes += len
          onBytes(bytes)
        }
      })
    }
    check(hash.digest().joinToString("") { "%02x".format(it) } == language.sha256) { "${language.file} isn't what it should be" }
    // Under its name only when complete.
    val unpacked = File(folder, "${language.file}.new").apply { deleteRecursively() }
    zip.inputStream().buffered().use { unzip(it, unpacked) }
    zip.delete()
    check(unpacked.renameTo(home(language)))
  }

  /** Null until it was fetched. It stays loaded, so that the next conversation has it at once. */
  suspend fun load(language: Language): Model? = withContext(Dispatchers.IO) {
    if (!isThere(language)) return@withContext null
    loaded[language] ?: loading.withLock { loaded.getOrPut(language) { Model(home(language).path) } }
  }
}

internal fun unzip(from: InputStream, to: File) = ZipInputStream(from).use { zip ->
  while (true) {
    val entry = zip.nextEntry ?: break
    val file = File(to, entry.name)
    require(file.canonicalPath.startsWith(to.canonicalPath)) { "A file outside of its folder" }
    if (entry.isDirectory) file.mkdirs() else {
      file.parentFile?.mkdirs()
      file.outputStream().use { zip.copyTo(it) }
    }
  }
}
