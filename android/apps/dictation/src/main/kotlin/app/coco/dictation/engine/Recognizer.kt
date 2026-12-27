package app.coco.dictation.engine

import java.io.File

/** What was loaded of a pack, for one speech after another. */
class Recognizer(asr: File, finder: File) : AutoCloseable {
  private var models = TinyAsr.load(asr.path, finder.path, THREADS)

  @Synchronized fun start(codes: List<String>): SpeechText {
    check(models != 0L)
    return SpeechText(TinyAsr.start(models, codes.joinToString(",")))
  }

  /** A speech that is still going on goes on. */
  @Synchronized override fun close() {
    if (models != 0L) TinyAsr.free(models)
    models = 0
  }

  private companion object { const val THREADS = 2 }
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
