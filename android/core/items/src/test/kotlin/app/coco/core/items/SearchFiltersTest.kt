package app.coco.core.items

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFiltersTest {
  private val today = LocalDate.of(2026, 3, 5)
  private val zone = ZoneId.of("Asia/Tehran")

  private fun at(day: String, hour: Int = 12, minute: Int = 0) = LocalDate.parse(day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

  private fun sms(date: Long, fromMe: Boolean = false, who: String = "+989121234567") =
    CocoItem(app = "sms", id = "d:1", container = "1", thread = "t", date = date, who = who, snippet = "hello", fromMe = fromMe)

  @Test fun `no filters leave the text as typed`() {
    assertEquals("flight from:ann", SearchFilters().wire("  flight from:ann ", today))
    assertEquals("", SearchFilters().wire("  ", today))
  }

  @Test fun `every chip becomes a query word, before the typed text`() {
    val f = SearchFilters(
      date = DateFilter.Range(LocalDate.of(2026, 3, 4), LocalDate.of(2026, 3, 1)),
      contact = FilterContact("Ann", "+98 912 123 4567"),
      direction = Direction.Sent,
      unread = true,
      container = FilterContainer("7", "Work"),
    )
    val wire = f.wire("\"open quote", today)
    assertEquals("after:2026-03-01 before:2026-03-05 with:9121234567 is:sent is:unread \"open quote", wire)
    val q = CocoQuery.parse(wire)
    assertEquals(listOf("9121234567"), q.with)
    assertEquals("2026-03-01", q.after)
    assertEquals("2026-03-05", q.before)
    assertTrue(q.sent && q.unread)
  }

  @Test fun `the date chips count whole days back from today`() {
    fun wire(d: DateFilter) = SearchFilters(date = d).wire("", today)
    assertEquals("after:2026-03-05", wire(DateFilter.Today))
    assertEquals("after:2026-02-27", wire(DateFilter.Last7Days))
    assertEquals("after:2026-02-04", wire(DateFilter.Last30Days))
    assertEquals("after:2026-01-01", wire(DateFilter.ThisYear))
  }

  @Test fun `an address with a space is quoted`() {
    assertEquals("with:\"Ann Lee\"", SearchFilters(contact = FilterContact("Ann Lee", "Ann Lee")).wire("", today))
  }

  @Test fun `days start at midnight of the person's zone`() {
    val q = CocoQuery.parse("after:2026-03-01 before:2026-03-02")
    assertFalse(q.matches(sms(at("2026-02-28", 23, 59)), zone = zone))
    assertTrue(q.matches(sms(at("2026-03-01", 0, 0)), zone = zone))
    assertTrue(q.matches(sms(at("2026-03-01", 23, 59)), zone = zone))
    assertFalse(q.matches(sms(at("2026-03-02", 0, 0)), zone = zone))
  }

  @Test fun `with matches the other party in either direction and is filters the direction`() {
    val mail = CocoItem(
      app = "mail", id = "1:a", container = "1", thread = "t", date = 1, who = "Me <me@x.com>", fromMe = true,
      data = buildJsonObject { put("to_addr", "Ann <ann@y.com>") },
    )
    assertTrue(CocoQuery.parse("with:ann@y.com").matches(mail))
    assertTrue(CocoQuery.parse("with:me@x.com").matches(mail))
    assertTrue(CocoQuery.parse("is:sent").matches(mail))
    assertFalse(CocoQuery.parse("is:received").matches(mail))
    assertFalse(CocoQuery.parse("is:sent is:received").matches(mail))
    assertTrue(CocoQuery.parse("with:9121234567 is:received").matches(sms(1)))
    assertFalse(CocoQuery.parse("with:9120000000").matches(sms(1)))
  }

  @Test fun `a contact saved as a national number matches its international form, as on the server`() {
    val armenia = sms(1, who = "+37477123456")
    val netherlands = sms(1, who = "+31612345678")
    fun wire(saved: String) = CocoQuery.parse(SearchFilters(contact = FilterContact("Ann", saved)).wire("", today))
    assertTrue(wire("077 123456").matches(armenia))
    assertTrue(wire("0612345678").matches(netherlands))
    assertTrue(CocoQuery.parse("from:\"06 12 34 56 78\"").matches(netherlands))
    assertTrue(CocoQuery.parse("with:0031612345678").matches(netherlands))
    assertTrue("stored nationally too", wire("0612345678").matches(sms(1, who = "0612345678")))
    assertFalse(wire("077 999999").matches(armenia))
    assertFalse("a short number keeps its zero", CocoQuery.parse("with:012").matches(sms(1, who = "+3112345")))
  }

  @Test fun `a line or account alone matches everything in it`() {
    val none = CocoQuery.parse("")
    assertTrue(none.matchesIn("1", sms(1)))
    assertFalse(none.matchesIn("2", sms(1)))
    assertFalse(none.matchesIn(null, sms(1)))
    assertFalse(CocoQuery.parse("nothing").matchesIn("1", sms(1)))
    assertTrue(CocoQuery.parse("hello").matchesIn("1", sms(1)))
  }
}
