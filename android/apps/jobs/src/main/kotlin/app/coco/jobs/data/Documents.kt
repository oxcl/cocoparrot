package app.coco.jobs.data

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import app.coco.jobs.JobsApp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A file picked on the phone. */
class PickedFile(val name: String, val mime: String, val bytes: ByteArray)

/** Documents and CVs as files: read from the phone to be uploaded, fetched to be opened or sent with another app. */
object Documents {
  /** What the server takes. */
  const val MAX_BYTES = 20_000_000L
  private const val TOO_LARGE = "The file is larger than 20 MB"

  /** Reads what the system's file picker returned. Throws with the reason when it can't be used. */
  suspend fun read(context: Context, uri: Uri): PickedFile = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    var name = uri.lastPathSegment
    var size = 0L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
      if (c.moveToFirst()) {
        c.getString(0)?.let { name = it }
        size = c.getLong(1)
      }
    }
    check(size <= MAX_BYTES) { TOO_LARGE }
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: error("The file can't be read")
    check(bytes.size <= MAX_BYTES) { TOO_LARGE }
    check(bytes.isNotEmpty()) { "The file is empty" }
    PickedFile(name ?: "Document", resolver.getType(uri) ?: "application/octet-stream", bytes)
  }

  /** Opens [document] in an app that can show it; [fetch] loads it the first time. Throws with the reason when that fails. */
  suspend fun open(context: Context, document: Document, fetch: suspend (id: String) -> ByteArray) =
    view(context, file(context, document.id, document.name) { fetch(document.id) }, document.mime)

  /**
   * What another app may read of the file [name], which [fetch] loads the first time. [key] stands for its content: files
   * never change, so one copy of each is enough. Android empties the cache when it needs the room.
   */
  suspend fun file(context: Context, key: String, name: String, fetch: suspend () -> ByteArray): Uri = withContext(Dispatchers.IO) {
    val file = File(context.cacheDir, "${JobsApp.DOCUMENTS_DIR}/${fileName(key)}/${fileName(name)}")
    if (!file.exists()) {
      file.parentFile!!.mkdirs()
      val part = File(file.parentFile, "part.tmp")
      part.writeBytes(fetch())
      part.renameTo(file)
    }
    FileProvider.getUriForFile(context, "${context.packageName}.files", file)
  }

  /** Shows the file in an app that can. Throws when there is none. */
  fun view(context: Context, file: Uri, mime: String) = try {
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(file, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
  } catch (_: ActivityNotFoundException) {
    error("No app on this phone opens this kind of file")
  }

  /**
   * Puts the file into the phone's Downloads, where every upload button finds it. One that was put there under the same name
   * before is replaced, so that there is never an old one to pick by mistake.
   */
  suspend fun download(context: Context, file: Uri, name: String, mime: String) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    // Without a permission an app finds and deletes only what it saved itself.
    resolver.delete(downloads, "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf(fileName(name)))
    val made = resolver.insert(downloads, ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, fileName(name))
      put(MediaStore.Downloads.MIME_TYPE, mime)
      put(MediaStore.Downloads.IS_PENDING, 1)
    }) ?: error("The phone doesn't let it be saved")
    try {
      resolver.openInputStream(file)!!.use { from -> resolver.openOutputStream(made)!!.use { from.copyTo(it) } }
      resolver.update(made, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
      resolver.delete(made, null, null)
      throw e
    }
  }

  /** Lets the owner send the file with another app, or save it. */
  fun share(context: Context, file: Uri, mime: String) {
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser shows a preview and passes the permission on only with the file in the ClipData.
    send.clipData = ClipData.newRawUri(null, file)
    context.startActivity(Intent.createChooser(send, null))
  }

  /** The document's name as a file name: nothing that leads to another folder. */
  fun fileName(name: String): String = name.replace(Regex("[/\\\\\\p{Cntrl}]"), "_").trim().trimStart('.').takeLast(120).ifEmpty { "document" }
}
