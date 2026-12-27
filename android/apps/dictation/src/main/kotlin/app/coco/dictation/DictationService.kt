package app.coco.dictation

import android.app.Service
import android.content.Intent
import android.os.Binder
import app.coco.core.common.CocoApps
import app.coco.core.voice.IDictation
import app.coco.core.voice.ISpeech
import app.coco.dictation.engine.Languages
import app.coco.dictation.engine.Recognizer
import app.coco.dictation.engine.SpeechText
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes down what other Coco apps hear, and what is tried in this one. Its languages stay loaded while anybody is connected. */
class DictationService : Service() {
  private var loaded: Pair<Languages.Ready, Recognizer>? = null
  private val open = HashSet<SpeechText>()

  private val binder = object : IDictation.Stub() {
    override fun listen(): ISpeech? {
      checkCaller()
      return synchronized(this@DictationService) { recognizer()?.let { (ready, it) -> Speech(it.start(ready.codes).also(open::add)) } }
    }
  }

  override fun onBind(intent: Intent) = binder

  /** The one for the language in use. */
  private fun recognizer(): Pair<Languages.Ready, Recognizer>? {
    val ready = DictationApp.of(this).languages.ready() ?: return null
    val now = loaded
    if (now?.first?.asr == ready.asr) return ready to now.second
    now?.second?.close()
    loaded = null
    return (ready to Recognizer(ready.asr, ready.finder)).also { loaded = it }
  }

  /** Only apps with Coco's own signature: this app included. */
  private fun checkCaller() {
    val callers = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
    if (callers.none { CocoApps.isOurs(this, it) }) throw SecurityException("Only for Coco's apps")
  }

  /** Everybody is gone, those who crashed in the middle of a sentence too. */
  @Synchronized override fun onDestroy() {
    open.forEach(SpeechText::close)
    open.clear()
    loaded?.second?.close()
    loaded = null
    super.onDestroy()
  }

  /** Whoever has it got it from [IDictation.listen]. */
  private inner class Speech(private val text: SpeechText) : ISpeech.Stub() {
    override fun hear(pcm: ByteArray): String = text.hear(ShortArray(pcm.size / 2).also { ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) })

    override fun finish(): String = text.finish().also { over() }

    override fun cancel() {
      text.close()
      over()
    }

    private fun over() { synchronized(this@DictationService) { open.remove(text) } }
  }
}
