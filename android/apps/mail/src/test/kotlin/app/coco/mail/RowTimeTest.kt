package app.coco.mail

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class RowTimeTest {
    private val zone = ZoneId.of("Asia/Tehran")
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val now = at(23, 0, 30)

    @Test fun `a block is named by the calendar day, not by hours passed`() {
        assertEquals("Today", dayGroup(at(23, 0, 1), now, zone))
        assertEquals("Yesterday", dayGroup(at(22, 23, 59), now, zone))
        assertEquals("Last week", dayGroup(at(21, 12), now, zone))
        assertEquals("Last week", dayGroup(at(16, 0), now, zone))
        assertEquals("Older", dayGroup(at(15, 23, 59), now, zone))
        assertEquals("Today", dayGroup(at(24, 9), now, zone)) // a sender's clock running ahead
    }

    @Test fun `a row says the time, then the weekday, then the date`() {
        fun time(ms: Long, use24Hour: Boolean = true) = rowTime(ms, now, zone, Locale.UK, use24Hour)
        assertEquals("00:01", time(at(23, 0, 1)))
        assertEquals("19:32", time(at(22, 19, 32)))
        assertEquals("7:32 pm", time(at(22, 19, 32), use24Hour = false).lowercase())
        assertEquals("Mon", time(at(21, 12)))
        assertEquals("Dec 1", time(at(1, 12)))
    }
}
