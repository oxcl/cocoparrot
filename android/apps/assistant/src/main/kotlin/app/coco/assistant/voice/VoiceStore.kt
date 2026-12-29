package app.coco.assistant.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** Whether the user's voice is known. [Loading]: what recognises it is being downloaded. */
sealed interface VoiceState {
  data object None : VoiceState
  data class Loading(val percent: Int) : VoiceState
  data object Failed : VoiceState
  data object Known : VoiceState
}

/**
 * The user's voice, some seconds of it, and what recognises it. Both stay on this phone, also out of its backups; the model is
 * downloaded once, when there is a voice to recognise.
 */
class VoiceStore(private val folder: File, private val scope: CoroutineScope, private val open: (url: String) -> InputStream) {
  constructor(context: Context, scope: CoroutineScope, open: (String) -> InputStream) : this(File(context.noBackupFilesDir, "voice"), scope, open)

  private val sample = File(folder, "voice.pcm")
  private val model = File(folder, "model.onnx")
  private val _state = MutableStateFlow(if (!sample.exists()) VoiceState.None else if (model.exists()) VoiceState.Known else VoiceState.Loading(0))
  val state: StateFlow<VoiceState> = _state
  private var loading: Job? = null
  private var print: Voiceprint? = null
  private var onnx: Onnx? = null

  fun save(sound: ShortArray) {
    folder.mkdirs()
    sample.writeBytes(ByteBuffer.allocate(sound.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(sound) }.array())
    synchronized(this) { print = null }
    load()
  }

  fun remove() {
    loading?.cancel()
    folder.deleteRecursively()
    synchronized(this) {
      print = null
      onnx = null
    }
    _state.value = VoiceState.None
  }

  /** Gets the model if it is needed and isn't there. */
  fun load() {
    if (loading?.isActive == true || !sample.exists()) return
    if (model.exists()) {
      _state.value = VoiceState.Known
      return
    }
    _state.value = VoiceState.Loading(0)
    loading = scope.launch(Dispatchers.IO) {
      try {
        download()
        _state.value = VoiceState.Known
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("Coco", "The voice model wasn't downloaded", e)
        _state.value = VoiceState.Failed
      }
    }
  }

  private suspend fun download() {
    val part = File(folder, "model.part")
    val hash = MessageDigest.getInstance("SHA-256")
    open(MODEL).use { from ->
      part.outputStream().use { to ->
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
          coroutineContext.ensureActive()
          val n = from.read(buffer)
          if (n < 0) break
          done += n
          if (done > MODEL_BYTES) throw IOException("The voice model is too large")
          hash.update(buffer, 0, n)
          to.write(buffer, 0, n)
          _state.value = VoiceState.Loading((done * 100 / MODEL_BYTES).toInt())
        }
      }
    }
    if (hash.digest().joinToString("") { "%02x".format(it) } != MODEL_SHA256) {
      part.delete()
      throw IOException("The voice model isn't the right one")
    }
    if (!part.renameTo(model)) throw IOException("The voice model couldn't be kept")
  }

  /** How alike the user's a voice is; null if theirs isn't known. The first time takes a moment longer. */
  fun recogniser(): ((ShortArray) -> Heard)? = if (_state.value != VoiceState.Known) null else { sound -> print().compare(sound) }

  /** So that the first words needn't wait for it. */
  fun print(): Voiceprint = synchronized(this) {
    print ?: Voiceprint(onnx ?: Onnx(model).also { onnx = it }, ByteBuffer.wrap(sample.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { ShortArray(it.remaining()).also(it::get) }).also { print = it }
  }

  private class Onnx(file: File) : VoiceModel {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = environment.createSession(file.path, OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) })

    override fun run(features: FloatArray, frames: Int): FloatArray =
      OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), longArrayOf(1, frames.toLong(), BANDS.toLong())).use { input ->
        session.run(mapOf(session.inputNames.first() to input)).use { out -> (out[0] as OnnxTensor).floatBuffer.let { FloatArray(it.remaining()).also(it::get) } }
      }
  }

  private companion object {
    /** WeSpeaker's CAM++, trained on VoxCeleb (Apache 2.0), as sherpa-onnx offers it. */
    const val MODEL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_CAM++.onnx"
    const val MODEL_BYTES = 29_281_675L
    const val MODEL_SHA256 = "00eddc01af58afef93d870df1138e41711619b4b7c1c505b48106ee003daa833"
  }
}
