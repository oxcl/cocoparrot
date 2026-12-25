package app.coco.dialer.data

import android.util.AtomicFile
import app.coco.core.network.CocoJson
import java.io.File
import java.io.FileNotFoundException
import kotlinx.serialization.SerializationException

/** The [SyncState] in a private file of the app. One that can't be read starts the sync over, which finds the same people again. */
class SyncFile(file: File) : SyncStore {
  private val file = AtomicFile(file)

  override fun load(): SyncState = try {
    CocoJson.decodeFromString(SyncState.serializer(), file.readFully().decodeToString())
  } catch (_: FileNotFoundException) {
    SyncState()
  } catch (_: SerializationException) {
    SyncState()
  }

  override fun save(state: SyncState) {
    val out = file.startWrite()
    try {
      out.write(CocoJson.encodeToString(SyncState.serializer(), state).encodeToByteArray())
      file.finishWrite(out)
    } catch (e: Exception) {
      file.failWrite(out)
      throw e
    }
  }
}
