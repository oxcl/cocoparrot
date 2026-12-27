package app.coco.core.voice;

/** What somebody says, from the first word to the last. The calls come one after the other. */
interface ISpeech {
  /** The next piece: 16 kHz, mono, 16-bit little-endian. Answers all that was said so far; its last words may still change. */
  String hear(in byte[] pcm);

  /** That was all of it. Answers the whole text; the speech is over. */
  String finish();

  /** Never mind. */
  void cancel();
}
