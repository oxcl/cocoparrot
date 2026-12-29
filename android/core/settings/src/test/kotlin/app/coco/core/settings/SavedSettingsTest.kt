package app.coco.core.settings

import app.coco.core.common.MemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedSettingsTest {
  /** The server's rule: the latest change counts (packages/worker-kit/src/settings.ts). */
  private class Server {
    val all = sortedMapOf<String, SavedSetting>()
    fun save(changed: List<SavedSetting>): List<SavedSetting> {
      for (s in changed) if (s.at > (all[s.name]?.at ?: -1)) all[s.name] = s
      return all.values.toList()
    }
  }

  private var time = 1000L

  private inner class Phone(val known: Set<String>? = null) : SettingsHere {
    val set = mutableMapOf<String, String>()
    val kv = MemoryKeyValueStore()
    var saved = SavedSettings(kv, this, { time })
    override fun read() = set.toMap()
    override fun write(name: String, value: String?) {
      if (known != null && name !in known) return
      if (value == null) set.remove(name) else set[name] = value
    }
    fun restart() { saved = SavedSettings(kv, this, { time }) }
    fun sync(server: Server) = saved.changed().let { saved.merge(it, server.save(it)) }
  }

  private val server = Server()

  @Test fun aNewPhoneGetsWhatWasSet_andBothFollowTheLatestChange() {
    val a = Phone().apply { set["accent"] = "green" }
    a.sync(server)
    val b = Phone().apply { sync(server) }
    assertEquals(mapOf("accent" to "green"), b.set)

    time = 2000; b.set["accent"] = "blue"; b.saved.changed()
    time = 3000; a.set["accent"] = "purple"; a.saved.changed()
    a.sync(server); b.sync(server)
    assertEquals("purple", b.set["accent"])

    time = 4000; b.set.remove("accent") // as usual again
    b.sync(server); a.sync(server)
    assertTrue(a.set.isEmpty())
    assertTrue(a.saved.changed().isEmpty() && b.saved.changed().isEmpty())
  }

  @Test fun whatWasSetBeforeAnyoneKeptCountGivesWay() {
    val a = Phone().apply { saved.changed(); time = 2000; set["theme"] = "Dark"; sync(server) }
    time = 9000
    val old = Phone().apply { set["theme"] = "Light"; set["swipe"] = "Archive"; sync(server) }
    assertEquals(mapOf("theme" to "Dark", "swipe" to "Archive"), old.set)
    a.sync(server)
    assertEquals(old.set, a.set)
  }

  @Test fun aChangeMadeWhileTheServerAnswersStaysAndIsSentNext() {
    val a = Phone().apply { set["textSize"] = "120" }
    val sending = a.saved.changed()
    val answer = server.save(sending)
    time = 2000; a.set["textSize"] = "140"
    a.saved.merge(sending, answer)
    assertEquals("140", a.set["textSize"])
    assertEquals(listOf(SavedSetting("textSize", "140", 2000)), a.saved.changed())
  }

  @Test fun whatWasChangedWhileTheAppWasClosedOrOfflineIsNotLost() {
    val a = Phone().apply { sync(server); time = 2000; set["shamsi"] = "true"; restart() }
    assertEquals(1, a.saved.changed().size)
    a.restart()
    a.sync(server)
    assertEquals("true", server.all["shamsi"]!!.value)
  }

  @Test fun aSettingThisVersionDoesNotKnowIsLeftAlone() {
    Phone().apply { set["later"] = "x"; sync(server) }
    val b = Phone(known = setOf("theme")).apply { sync(server) }
    assertTrue(b.set.isEmpty() && b.saved.changed().isEmpty())
    assertEquals("x", server.all["later"]!!.value)
  }

  @Test fun aPhoneWhoseClockIsBehindCanStillChangeWhatItGot() {
    time = 9000
    Phone().apply { saved.changed(); set["theme"] = "Dark"; sync(server) }
    time = 100
    val b = Phone().apply { sync(server); set["theme"] = "Light"; sync(server) }
    assertEquals("Light", server.all["theme"]!!.value)
    assertEquals("Light", b.set["theme"])
  }

  @Test fun theNextAccountKeepsItsOwn_andANewServerGetsAll() {
    val a = Phone().apply { saved.changed(); time = 5000; set["theme"] = "Dark"; sync(server) }
    val other = Server().apply { save(listOf(SavedSetting("theme", "Light", 10))) }
    a.saved.forgetWhen()
    a.sync(other)
    assertEquals("Light", a.set["theme"])

    val new = Server()
    a.saved.tellAgain()
    a.sync(new)
    assertEquals("Light", new.all["theme"]!!.value)
  }
}
