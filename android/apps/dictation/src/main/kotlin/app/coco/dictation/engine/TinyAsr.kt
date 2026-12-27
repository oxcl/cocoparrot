package app.coco.dictation.engine

/** TinyASR (rust/src/lib.rs). The numbers stand for what it holds; each is given back once, to [free] or [finish]. */
internal object TinyAsr {
  init { System.loadLibrary("dictation") }

  @JvmStatic external fun load(asr: String, vad: String, threads: Int): Long
  @JvmStatic external fun free(models: Long)
  @JvmStatic external fun start(models: Long, languages: String): Long
  @JvmStatic external fun hear(speech: Long, pcm: ShortArray, count: Int): String
  @JvmStatic external fun finish(speech: Long): String
}
