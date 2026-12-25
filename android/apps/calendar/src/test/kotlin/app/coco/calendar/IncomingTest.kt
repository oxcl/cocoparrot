package app.coco.calendar

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.coco.core.calendar.Zones
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IncomingTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private fun read(intent: Intent) = runBlocking { IncomingIntents.read(context, intent) }
  private fun view(uri: String) = read(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))

  private fun file(content: ByteArray, uri: String = "content://com.example.files/invite.ics"): Uri =
    Uri.parse(uri).also { shadowOf(context.contentResolver).registerInputStream(it, content.inputStream()) }

  @Test fun ownLinks() {
    assertEquals(Incoming.OpenEvent("a b", "2026-12-24T15:00"), view("cococalendar://event/a%20b?at=2026-12-24T15%3A00"))
    assertEquals(Incoming.OpenEvent("a", null), view("cococalendar://event/a"))
    assertEquals(Incoming.OpenDate(Zones.dayOf("2026-12-24")), view("cococalendar://date/2026-12-24"))
    for (bad in listOf("cococalendar://date/2026-02-31", "cococalendar://date/soon", "cococalendar://event/", "cococalendar://other/x", "cococalendar:event")) assertNull(bad, view(bad))
    assertNull(read(Intent(Intent.ACTION_MAIN)))
  }

  @Test fun anOpenedOrSharedFileIsRead() {
    val ics = "BEGIN:VCALENDAR\r\nSUMMARY:نوروز\r\nEND:VCALENDAR"
    assertEquals(Incoming.ImportIcs(ics), read(Intent(Intent.ACTION_VIEW).setDataAndType(file(ics.toByteArray()), "text/calendar")))
    assertEquals(Incoming.ImportIcs(ics), read(Intent(Intent.ACTION_SEND).setType("text/calendar").putExtra(Intent.EXTRA_STREAM, file(("\uFEFF$ics").toByteArray()))))
  }

  @Test fun anythingElseIsRefused() {
    fun problem(i: Incoming?) = assertTrue("$i", i is Incoming.Problem)
    problem(view("file:///data/data/com.cocoparrot.calendar/databases/calendar.db"))
    problem(view(file("BEGIN:VCALENDAR".toByteArray(), "content://${context.packageName}.files/x.ics").toString()))
    problem(view(file("PK..".toByteArray()).toString()))
    problem(view(file("BEGIN:VCALENDAR".toByteArray() + ByteArray(IncomingIntents.MAX_ICS_BYTES)).toString()))
    problem(view("https://example.com/x.ics"))
    problem(read(Intent(Intent.ACTION_SEND).setType("text/calendar")))
  }
}
