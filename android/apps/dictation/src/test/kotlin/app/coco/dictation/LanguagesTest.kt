package app.coco.dictation

import app.coco.core.common.KeyValueStore
import app.coco.dictation.engine.Languages
import app.coco.dictation.engine.PACKS
import app.coco.dictation.engine.Pack
import app.coco.dictation.engine.RemoteFile
import app.coco.dictation.engine.codeName
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanguagesTest {
  @get:Rule val temp = TemporaryFolder()

  private class Memory : KeyValueStore {
    val map = HashMap<String, Any?>()
    override fun getString(key: String) = map[key] as String?
    override fun getLong(key: String) = map[key] as Long?
    override fun getInt(key: String) = map[key] as Int?
    override fun getBoolean(key: String) = map[key] as Boolean?
    override fun putString(key: String, value: String?) { map[key] = value }
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun remove(vararg keys: String) = keys.forEach(map::remove)
    override fun clear() = map.clear()
  }

  private val web = HashMap<String, ByteArray>()
  private val asked = mutableListOf<String>()

  private fun file(name: String, text: String): RemoteFile {
    val bytes = ByteArrayOutputStream().also { GZIPOutputStream(it).use { z -> z.write(text.toByteArray()) } }.toByteArray()
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    return RemoteFile(name, bytes.size.toLong(), hash).also { web[it.url] = bytes }
  }

  private val finder = file("finder.gz", "finder")
  private val persian = Pack("en-fa", listOf("en", "fa"), file("en-fa.tzf.gz", "persian"))
  private val chinese = Pack("zh", listOf("zh-Hans", "zh-Hant"), file("zh.tzf.gz", "chinese"))
  private val store = Memory()

  private fun languages(vararg phone: String = arrayOf("en")) = Languages(
    File(temp.root, "languages"), store, CoroutineScope(Dispatchers.Unconfined),
    { url -> asked += url; (web[url] ?: throw IOException("HTTP 404")).inputStream() },
    listOf(persian, chinese), finder,
  ) { phone.map(Locale::forLanguageTag) }

  @Test fun theFirstLanguageListensAtOnce() {
    val l = languages()
    assertNull(l.ready())
    l.get(persian)
    assertEquals("en-fa", l.state.value.used)
    assertEquals(listOf("en", "fa"), l.state.value.codes)
    assertEquals("persian", l.ready()!!.asr.readText())
    assertEquals("finder", l.ready()!!.finder.readText())
    l.get(chinese)
    assertEquals("en-fa", l.state.value.used)
    assertEquals(1, asked.count { it == finder.url })
    l.use(chinese)
    assertEquals(listOf("zh-Hans"), languages("zh-CN").state.value.codes)
    assertEquals(listOf("zh-Hant"), languages("zh-TW").state.value.codes)
  }

  @Test fun onlyTheRightFileIsKept() {
    web[persian.file.url] = web.getValue(chinese.file.url)
    val l = languages()
    l.get(persian)
    assertTrue(l.state.value.installed.isEmpty())
    assertTrue(l.state.value.failed.getValue("en-fa").contains("right file"))
    web.remove(persian.file.url)
    l.get(persian)
    assertTrue(l.state.value.failed.getValue("en-fa").contains("connection"))
    assertTrue(l.state.value.loading.isEmpty())
    assertFalse(File(temp.root, "languages").list()!!.any { it.endsWith(".part") })
  }

  @Test fun deletedAnotherOneListens() {
    val l = languages()
    l.get(persian)
    l.get(chinese)
    l.listenFor(persian, listOf("fa"))
    l.listenFor(persian, emptyList())
    assertEquals(listOf("fa"), l.ready()!!.codes)
    l.delete(persian)
    assertEquals("zh", l.state.value.used)
    l.delete(chinese)
    assertNull(l.ready())
    l.get(persian)
    assertEquals(listOf("en", "fa"), l.state.value.codes)
  }

  @Test fun everyPackIsWhole() {
    assertEquals(38, PACKS.map { it.id }.toSet().size)
    PACKS.forEach { p ->
      assertTrue(p.file.url, p.file.url.startsWith("https://huggingface.co/TelegramMessenger/TinyASR/resolve/") && p.file.sha256.length == 64 && p.file.bytes > 20_000_000)
      assertEquals(p.languages.size, p.usual(emptyList()).size)
      p.codes.forEach { assertFalse(it, codeName(it).contains('_') || codeName(it).isBlank()) }
    }
    assertEquals("Kurdish (Sorani)", codeName("ku-Sorani"))
    assertEquals("Arabic (Egypt)", codeName("ar-EG"))
    assertEquals("Persian", codeName("fa"))
  }
}
