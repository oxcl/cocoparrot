package app.coco.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyValueStoreTest {
  private class Settings(kv: KeyValueStore) {
    var name: String? by kv.string("name")
    var greeting: String by kv.stringOr("greeting", "hi")
    var count: Long by kv.long("count")
    var tries: Int by kv.int("tries")
    var enabled: Boolean by kv.boolean("enabled")
  }

  @Test fun delegates_readDefaultsAndWriteThrough() {
    val kv = MemoryKeyValueStore()
    val s = Settings(kv)
    assertNull(s.name); assertEquals("hi", s.greeting); assertEquals(0L, s.count); assertEquals(0, s.tries); assertFalse(s.enabled)
    s.name = "ann"; s.greeting = "hello"; s.count = 5_000_000_000; s.tries = 3; s.enabled = true
    val again = Settings(kv) // a second view of the same store sees the values
    assertEquals("ann", again.name); assertEquals("hello", again.greeting); assertEquals(5_000_000_000, again.count)
    assertEquals(3, again.tries); assertTrue(again.enabled)
  }

  @Test fun nullRemoves_andRemoveTakesSeveralKeys() {
    val kv = MemoryKeyValueStore()
    val s = Settings(kv)
    s.name = "ann"; s.name = null
    assertNull(kv.getString("name"))
    kv.putString("a", "1"); kv.putString("b", "2"); kv.putString("c", "3")
    kv.remove("a", "b")
    assertNull(kv.getString("a")); assertNull(kv.getString("b")); assertEquals("3", kv.getString("c"))
  }

  @Test fun editBatches_andClearEmpties() {
    val kv = MemoryKeyValueStore()
    kv.edit(commit = true) {
      putString("x", "1")
      putLong("y", 2)
      putBoolean("z", true)
    }
    assertEquals("1", kv.getString("x")); assertEquals(2L, kv.getLong("y")); assertEquals(true, kv.getBoolean("z"))
    kv.clear()
    assertNull(kv.getString("x")); assertNull(kv.getLong("y")); assertNull(kv.getBoolean("z"))
  }

  @Test fun missingValuesAreNull_andDelegateDefaultsApply() {
    val kv = MemoryKeyValueStore()
    assertNull(kv.getLong("missing")); assertNull(kv.getInt("missing")); assertNull(kv.getBoolean("missing"))
    val retries by kv.int("retries", 3)
    assertEquals(3, retries)
  }
}
