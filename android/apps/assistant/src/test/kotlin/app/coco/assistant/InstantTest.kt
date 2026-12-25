package app.coco.assistant

import app.coco.assistant.data.Action
import app.coco.assistant.data.Action.Camera.Mode
import app.coco.assistant.instant.Commands
import app.coco.assistant.instant.Language
import app.coco.assistant.instant.Learned
import app.coco.assistant.instant.Once
import app.coco.assistant.instant.Source
import app.coco.assistant.instant.SpeechModels
import app.coco.assistant.instant.Spotter
import app.coco.assistant.instant.plain
import app.coco.assistant.instant.unzip
import app.coco.assistant.instant.wordsIn
import app.coco.core.common.MemoryKeyValueStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstantTest {
  @get:Rule val folder = TemporaryFolder()
  private val on = Action.Flashlight(true)

  @Test fun `a long phrase counts at once, a short one when nothing follows`() {
    val spotter = Spotter(setOf("flashlight", "flashlight off", "turn on the flashlight"))
    fun hear(sentence: String, times: Int, loud: Float = 1f) = (1..times).firstNotNullOfOrNull { n -> spotter.hear(sentence, loud)?.let { it to n } }
    assertEquals("turn on the flashlight" to 3, hear("turn on the flashlight", 20))
    assertNull(hear("flashlight", 40)) // still loud: "off" may follow
    assertEquals("flashlight off" to 7, hear("flashlight off", 40, loud = 0f))
    hear("flashlight", 1)
    assertEquals("flashlight" to 6, hear("flashlight", 40, loud = 0f))
    assertNull(hear("don't turn on the flashlight", 40, loud = 0f))
  }

  @Test fun `knows its phrases, the apps and what it has learned`() {
    val learned = mapOf("some light" to on, "یکم نور بده" to on)
    val english = Commands.of(Language.English, listOf("WhatsApp", "Maps", "دیوار", "2048"), learned)
    val persian = Commands.of(Language.Persian, listOf("Maps"), learned)
    assertEquals(on, english["turn the flashlight on"])
    assertEquals(Action.ToggleFlashlight, english["flashlight"])
    assertEquals(Action.Close, english["okay that's it for now"])
    assertEquals(Action.OpenApp("WhatsApp", true), english["open what's app"])
    assertEquals(Action.OpenApp("Maps", true), english["open maps"])
    assertEquals(listOf("open", "launch"), english.keys.filter { it.endsWith(" maps") }.map { it.substringBefore(' ') })
    assertTrue("some light" in english && "some light" !in persian)
    assertEquals(on, persian["یکم نور بده"])
    assertEquals(Action.Flashlight(false), persian["چراغ‌قوه رو خاموش کن"])
    assertEquals(Action.Camera(Mode.Photo), persian["دوربین رو باز کن"])
    assertEquals(Action.Close, persian["باشه خداحافظ"])
  }

  @Test fun `learns a sentence until it means something else`() {
    val kv = MemoryKeyValueStore()
    Learned(kv).run {
      add("open insta", Action.OpenApp("Instagram", false))
      add("light", on)
      add("light", on)
    }
    val again = Learned(kv)
    assertEquals(mapOf("open insta" to Action.OpenApp("Instagram", false), "light" to on), again.all.value)
    again.add("light", Action.Flashlight(false))
    assertEquals(setOf("open insta"), Learned(kv).all.value.keys)
  }

  @Test fun `does a sentence once, whoever hears it, and the next sentence again`() {
    var time = 0L
    var done = 0
    val once = Once { time }
    fun hear(action: Action, source: Source) = once.run(action, source) { done++ }
    val first = hear(Action.ToggleFlashlight, Source.Phone)
    val second = hear(Action.ToggleFlashlight, Source.Phone)
    assertEquals(2, done)
    assertEquals(first, hear(Action.ToggleFlashlight, Source.Server)) // it is late with both
    assertEquals(second, hear(Action.ToggleFlashlight, Source.Server))
    assertEquals(2, done)
    hear(on, Source.Server)
    hear(Action.OpenApp("Maps", true), Source.Phone)
    hear(Action.OpenApp("maps", false), Source.Server)
    assertEquals(4, done)
    time = 20_000
    hear(on, Source.Phone)
    assertEquals(5, done)
  }

  @Test fun `reads what the recogniser and the server write`() {
    assertEquals("turn on", wordsIn("{\n  \"partial\" : \"turn on\"\n}"))
    assertEquals("", wordsIn("{\n  \"text\" : \"\"\n}"))
    assertEquals("open insta", plain("Hey Coco, can you open Insta, please?"))
    assertEquals("that s it for now", plain("That's it for now."))
    assertEquals("فلش گوشی", plain("فلش گوشي"))
  }

  @Test fun `keeps no model that isn't the right one`() = runBlocking {
    val home = folder.newFolder()
    val models = SpeechModels(home, this) { _, to -> to.write("something else".encodeToByteArray()) }
    assertEquals(SpeechModels.State.Missing, models.state.value)
    models.get()
    withTimeout(5_000) { models.state.first { it == SpeechModels.State.Failed } }
    assertNull(models.load(Language.English))
  }

  @Test fun `unpacks only into its folder`() {
    fun zip(name: String) = ByteArrayOutputStream().also { ZipOutputStream(it).run { putNextEntry(ZipEntry(name)); write(1); close() } }.toByteArray().inputStream()
    val home = folder.newFolder()
    unzip(zip("am/final.mdl"), home)
    assertTrue(home.resolve("am/final.mdl").isFile)
    assertThrows(IllegalArgumentException::class.java) { unzip(zip("../evil"), home) }
  }
}
