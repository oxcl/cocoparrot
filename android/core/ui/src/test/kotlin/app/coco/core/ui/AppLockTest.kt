package app.coco.core.ui

import app.coco.core.common.MemoryKeyValueStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLockTest {
  private val kv = MemoryKeyValueStore()

  @After fun off() = AppLock.set(false)

  @Test fun itLocksAtStartAndOnceItWasAwayForLong() {
    AppLock.init(kv)
    assertEquals(false, AppLock.locked.value)
    AppLock.set(true)
    assertEquals(false, AppLock.locked.value) // whoever turned it on is there
    AppLock.init(kv) // the app starts anew
    assertEquals(true, AppLock.locked.value)
    AppLock.shown(1_000)
    AppLock.unlock()
    AppLock.shown(2_000) // another screen of the app
    AppLock.gone(3_000)
    AppLock.gone(4_000)
    AppLock.shown(4_000 + AppLock.AWAY_MS)
    assertEquals(false, AppLock.locked.value)
    AppLock.gone(50_000)
    AppLock.shown(50_001 + AppLock.AWAY_MS)
    assertEquals(true, AppLock.locked.value)
    AppLock.set(false)
    assertEquals(false, AppLock.locked.value)
  }
}
