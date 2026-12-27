package app.coco.core.voice;

import app.coco.core.voice.ISpeech;

/** Coco Dictation's service, for the other Coco apps. */
interface IDictation {
  /** Somebody begins to speak. Null when no language is installed. Loads it, which takes a moment. */
  ISpeech listen();
}
