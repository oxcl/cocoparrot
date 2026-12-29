package app.coco.assistant.voice

import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** A file of a model: exactly this one, or none. */
class ModelFile(val url: String, val bytes: Long, val sha256: String) {
  val name get() = url.substringAfterLast('/')
}

/** Downloads [file] to [to], which is there only once all of it is. [onBytes]: how much has come. */
suspend fun fetch(file: ModelFile, to: File, open: (url: String) -> InputStream, onBytes: (Long) -> Unit) {
  to.parentFile?.mkdirs()
  val part = File(to.path + ".part")
  val hash = MessageDigest.getInstance("SHA-256")
  open(file.url).use { from ->
    part.outputStream().use { out ->
      val buffer = ByteArray(64 * 1024)
      var done = 0L
      while (true) {
        coroutineContext.ensureActive()
        val n = from.read(buffer)
        if (n < 0) break
        done += n
        if (done > file.bytes) throw IOException("${file.name} is too large")
        hash.update(buffer, 0, n)
        out.write(buffer, 0, n)
        onBytes(done)
      }
    }
  }
  if (hash.digest().joinToString("") { "%02x".format(it) } != file.sha256) {
    part.delete()
    throw IOException("${file.name} isn't the right one")
  }
  if (!part.renameTo(to)) throw IOException("${file.name} couldn't be kept")
}
