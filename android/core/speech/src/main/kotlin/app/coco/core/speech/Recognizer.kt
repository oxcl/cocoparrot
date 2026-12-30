package app.coco.core.speech

import android.os.Build
import java.io.File

/** What was loaded of a pack, for one speech after another. */
class Recognizer(asr: File, finder: File) : AutoCloseable {
  private var models = TinyAsr.load(asr.path, finder.path, THREADS)

  /** [quick]: the words come sooner, and are a little more often wrong. */
  @Synchronized fun start(codes: List<String>, quick: Boolean = false): SpeechText {
    check(models != 0L)
    return SpeechText(TinyAsr.start(models, codes.joinToString(","), quick))
  }

  /** A speech that is still going on goes on. */
  @Synchronized override fun close() {
    if (models != 0L) TinyAsr.free(models)
    models = 0
  }

  companion object {
    private const val THREADS = 2

    /** Not on a phone with only 32 bits. */
    val runsHere get() = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
  }
}

/** The text of one speech while it is spoken. */
class SpeechText internal constructor(private var handle: Long) : AutoCloseable {
  /** 16 kHz, mono. Answers all so far. */
  @Synchronized fun hear(samples: ShortArray): String {
    check(handle != 0L) { "It is over" }
    return TinyAsr.hear(handle, samples, samples.size)
  }

  @Synchronized fun finish(): String {
    check(handle != 0L) { "It is over" }
    return handle.let { handle = 0; TinyAsr.finish(it) }
  }

  @Synchronized override fun close() {
    if (handle != 0L) finish()
  }
}
