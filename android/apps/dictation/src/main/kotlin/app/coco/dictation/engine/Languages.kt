package app.coco.dictation.engine

import android.system.ErrnoException
import android.system.OsConstants
import app.coco.core.common.KeyValueStore
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** [installed] by pack id, with their size here; [used] listens, for [codes]. [loading]: how far a download is, 0 to 1. */
data class LanguagesState(
  val installed: Map<String, Long> = emptyMap(),
  val used: String? = null,
  val codes: List<String> = emptyList(),
  val loading: Map<String, Float> = emptyMap(),
  val failed: Map<String, String> = emptyMap(),
)

/** The packs on this phone, in [folder], and which of them listens. [open] is a download. */
class Languages(
  private val folder: File,
  private val store: KeyValueStore,
  private val scope: CoroutineScope,
  private val open: (url: String) -> InputStream,
  private val packs: List<Pack> = PACKS,
  private val finder: RemoteFile = VOICE_FINDER,
  private val locales: () -> List<Locale>,
) {
  private val jobs = HashMap<String, Job>()
  private val _state = MutableStateFlow(read())
  val state = _state.asStateFlow()

  /** What to load, null when nothing can listen yet. */
  data class Ready(val asr: File, val finder: File, val codes: List<String>)

  fun ready(): Ready? {
    val now = read()
    return Ready(fileOf(pack(now.used ?: return null)), fileOf(finder), now.codes)
  }

  @Synchronized fun get(pack: Pack) {
    if (jobs[pack.id]?.isActive == true) return
    _state.update { it.copy(loading = it.loading + (pack.id to 0f), failed = it.failed - pack.id) }
    jobs[pack.id] = scope.launch {
      val problem = try {
        val job = coroutineContext
        if (!fileOf(finder).exists()) fetch(finder) { if (!job.isActive) throw CancellationException() }
        fetch(pack.file) { done ->
          if (!job.isActive) throw CancellationException()
          _state.update { it.copy(loading = it.loading + (pack.id to done)) }
        }
        // The first one listens at once.
        if (read().used == null) store.putString(USED, pack.id)
        null
      } catch (e: CancellationException) {
        throw e
      } catch (e: IOException) {
        said(e)
      } finally {
        _state.update { it.copy(loading = it.loading - pack.id) }
      }
      reread()
      if (problem != null) _state.update { it.copy(failed = it.failed + (pack.id to problem)) }
    }
  }

  @Synchronized fun stop(pack: Pack) { jobs.remove(pack.id)?.cancel() }

  fun use(pack: Pack) {
    store.putString(USED, pack.id)
    reread()
  }

  /** One at least stays. */
  fun listenFor(pack: Pack, codes: List<String>) {
    if (codes.isEmpty()) return
    store.putString(CODES + pack.id, codes.joinToString(","))
    reread()
  }

  fun delete(pack: Pack) {
    fileOf(pack).delete()
    store.remove(CODES + pack.id)
    reread()
  }

  private fun reread() = read().let { new -> _state.update { new.copy(loading = it.loading, failed = it.failed) } }

  private fun read(): LanguagesState {
    val here = if (fileOf(finder).exists()) packs.filter { fileOf(it).exists() } else emptyList()
    val used = here.firstOrNull { it.id == store.getString(USED) } ?: here.firstOrNull()
    val chosen = used?.let { store.getString(CODES + it.id) }?.split(',')?.filter { it in used.codes }.orEmpty()
    return LanguagesState(here.associate { it.id to fileOf(it).length() }, used?.id, chosen.ifEmpty { used?.usual(locales()).orEmpty() })
  }

  private fun pack(id: String) = packs.first { it.id == id }
  private fun fileOf(pack: Pack) = fileOf(pack.file)
  private fun fileOf(file: RemoteFile) = File(folder, file.name.removeSuffix(".gz"))

  /** Kept only when it is exactly the file it should be. [onPart] hears how much of it is here. */
  private fun fetch(file: RemoteFile, onPart: (Float) -> Unit) {
    folder.mkdirs()
    val part = File(folder, "${file.name}.part")
    try {
      val hash = MessageDigest.getInstance("SHA-256")
      var read = 0L
      open(file.url).use { source ->
        val counted = object : FilterInputStream(source) {
          private val one = ByteArray(1)
          override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
          override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
            if (it > 0) {
              hash.update(b, off, it)
              read += it
              if (read > file.bytes) throw IOException(WRONG)
              onPart(read.toFloat() / file.bytes)
            }
          }
        }
        part.outputStream().use { out ->
          GZIPInputStream(counted, 1 shl 16).copyTo(out, 1 shl 16)
          // What follows the compressed part counts too.
          val rest = ByteArray(1 shl 12)
          while (counted.read(rest, 0, rest.size) >= 0) Unit
        }
      }
      if (hash.digest().joinToString("") { "%02x".format(it) } != file.sha256) throw IOException(WRONG)
      if (!part.renameTo(fileOf(file))) throw IOException("It couldn't be saved")
    } finally {
      part.delete()
    }
  }

  private fun said(e: IOException) = when {
    e.message == WRONG -> WRONG
    (e.cause as? ErrnoException)?.errno == OsConstants.ENOSPC -> "There is not enough room on this phone"
    else -> "The download stopped. Is there a connection?"
  }

  private companion object {
    const val USED = "used"
    const val CODES = "codes."
    const val WRONG = "What came isn't the right file. Try again later."
  }
}
