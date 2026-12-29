package app.coco.assistant.quick

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.SessionOptions
import app.coco.assistant.voice.BANDS
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Writes down English. */
interface Reader : AutoCloseable {
  /** For a new sentence. */
  fun sound(): Mel
  fun read(sound: Mel): String
}

/** Kirinki-110M (Feanor Labs, after NVIDIA's Parakeet), from the files [prepare] made ready in [folder]. */
class Kirinki(folder: File) : Reader {
  private val environment = OrtEnvironment.getEnvironment()
  private val encoder: OrtSession
  private val decoder: OrtSession
  private val joint: OrtSession
  private val words: List<String>
  private val bands: FloatArray
  private val window: FloatArray

  init {
    val aside = Executors.newSingleThreadExecutor()
    try {
      // The large one by itself; what is small meanwhile.
      val large = aside.submit(Callable {
        environment.createSession(File(folder, READY).path, options(cores()).apply { setOptimizationLevel(SessionOptions.OptLevel.NO_OPT) })
      })
      decoder = environment.createSession(File(folder, "decoder.onnx").path, options(1))
      joint = environment.createSession(File(folder, "joint_decision.onnx").path, options(1))
      words = Json.decodeFromString(File(folder, "parakeet_vocab.json").readText())
      bands = floats(File(folder, "fb.bin"))
      window = floats(File(folder, "window.bin"))
      encoder = large.get()
    } finally {
      aside.shutdown()
    }
  }

  override fun sound() = Mel(bands, window)

  override fun read(sound: Mel): String {
    if (sound.frames < 10) return ""
    val features = OnnxTensor.createTensor(environment, FloatBuffer.wrap(sound.features()), longArrayOf(1, BANDS.toLong(), sound.frames.toLong()))
    val length = OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(sound.frames.toLong())), longArrayOf(1))
    val heard: FloatArray
    val steps: Int
    val across: Int
    features.use {
      length.use {
        encoder.run(mapOf("audio_signal" to features, "length" to length)).use { out ->
          val tensor = out[0] as OnnxTensor
          across = tensor.info.shape[2].toInt()
          heard = floats(tensor)
          steps = minOf((out[1] as OnnxTensor).longBuffer.get(0).toInt(), across)
        }
      }
    }
    val said = StringBuilder()
    // It begins with nothing said, and doesn't remember that.
    val nothing = FloatArray(HIDDEN)
    var state = State(next(BLANK, nothing, nothing).out, nothing, nothing)
    var at = 0
    var here = 0
    val step = FloatArray(ENCODED)
    while (at < steps) {
      for (i in 0 until ENCODED) step[i] = heard[i * across + at]
      val (piece, wait) = decide(step, state.out)
      if (piece == BLANK) {
        at += maxOf(1, wait)
        here = 0
        continue
      }
      said.append(words[piece])
      state = next(piece, state.h, state.c)
      if (wait > 0 || ++here >= MOST_AT_ONCE) {
        at += maxOf(1, wait)
        here = 0
      }
    }
    return said.toString().replace('▁', ' ').trim()
  }

  private class State(val out: FloatArray, val h: FloatArray, val c: FloatArray)

  private fun next(piece: Int, h: FloatArray, c: FloatArray): State = tensors(
    "targets" to whole(piece), "h_in" to tensor(h, 1, 1, HIDDEN), "c_in" to tensor(c, 1, 1, HIDDEN),
  ) { given -> decoder.run(given).use { State(floats(it[0] as OnnxTensor), floats(it[1] as OnnxTensor), floats(it[2] as OnnxTensor)) } }

  /** Which piece of a word comes, and how many steps later the next. */
  private fun decide(heard: FloatArray, before: FloatArray): Pair<Int, Int> = tensors("encoder_step" to tensor(heard, 1, ENCODED, 1), "decoder_step" to tensor(before, 1, HIDDEN, 1)) { given ->
    joint.run(given).use { (it[0] as OnnxTensor).intBuffer.get(0) to (it[2] as OnnxTensor).intBuffer.get(0) }
  }

  private fun whole(value: Int) = OnnxTensor.createTensor(environment, IntBuffer.wrap(intArrayOf(value)), longArrayOf(1, 1))
  private fun tensor(values: FloatArray, vararg shape: Int) = OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), LongArray(shape.size) { shape[it].toLong() })
  private fun floats(tensor: OnnxTensor) = tensor.floatBuffer.let { FloatArray(it.remaining()).also(it::get) }
  private fun floats(file: File) = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { FloatArray(it.remaining()).also(it::get) }

  private inline fun <T> tensors(vararg given: Pair<String, OnnxTensor>, use: (Map<String, OnnxTensor>) -> T): T {
    try {
      return use(given.toMap())
    } finally {
      given.forEach { it.second.close() }
    }
  }

  override fun close() {
    encoder.close()
    decoder.close()
    joint.close()
  }

  companion object {
    private const val HIDDEN = 640
    private const val ENCODED = 512
    private const val BLANK = 1024
    private const val MOST_AT_ONCE = 10
    private const val DOWNLOADED = "encoder.int8.onnx"
    private const val READY = "encoder.ready.onnx"
    private const val WEIGHTS = "encoder.ready.weights"

    /** Works out once, on this phone, what ONNX Runtime otherwise does at every start; its weights are then read as they lie in the file. */
    fun prepare(folder: File) {
      val part = File(folder, "encoder.part.onnx")
      options(2).use {
        it.setOptimizedModelFilePath(part.path)
        it.addConfigEntry("session.optimized_model_external_initializers_file_name", WEIGHTS)
        it.addConfigEntry("session.optimized_model_external_initializers_min_size_in_bytes", "1024")
        OrtEnvironment.getEnvironment().createSession(File(folder, DOWNLOADED).path, it).close()
      }
      check(part.renameTo(File(folder, READY))) { "The model couldn't be kept" }
      File(folder, DOWNLOADED).delete()
    }

    fun isReady(folder: File) = File(folder, READY).exists()

    private fun options(threads: Int) = SessionOptions().apply {
      setIntraOpNumThreads(threads)
      setInterOpNumThreads(1)
      // Every sound is of another length.
      setMemoryPatternOptimization(false)
    }

    /** The fast ones of the phone: with a slow one among them, all wait for it. */
    private fun cores(): Int {
      val speeds = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull {
        runCatching { File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
      }
      val slowest = speeds.minOrNull() ?: return 2
      return speeds.count { it > slowest }.coerceIn(2, 4)
    }
  }
}
