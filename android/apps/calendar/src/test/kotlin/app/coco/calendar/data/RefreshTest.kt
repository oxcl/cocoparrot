package app.coco.calendar.data

import app.coco.calendar.google
import app.coco.calendar.own
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

/** What a refresh does, and what it says. */
class RefreshTest {
  private val done = ArrayList<String>()

  @Test fun theOtherCalendarsAreReadBeforeThePhoneSyncs() = runBlocking {
    assertNull(refreshAll({ done += "read"; listOf(own, google) }, { done += "sync" }))
    assertEquals(listOf("read", "sync"), done)
  }

  @Test fun itNamesTheCalendarsThatFailed() = runBlocking {
    assertEquals("Couldn't read Work. Settings says why.", refreshAll({ listOf(own, google.copy(error = "Connect the account again")) }, {}))
  }

  @Test fun ourOwnSyncEvenWhenTheOthersCannotBeRead() = runBlocking {
    assertEquals("Couldn't refresh: too slow", refreshAll({ throw IOException("too slow") }, { done += "sync" }))
    assertEquals(listOf("sync"), done)
  }

  @Test fun withoutAConnectionItSaysSo() = runBlocking {
    assertEquals("Couldn't refresh: no connection", refreshAll({ throw IOException() }, { throw IOException() }))
  }
}
