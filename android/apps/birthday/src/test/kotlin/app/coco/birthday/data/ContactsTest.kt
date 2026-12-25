package app.coco.birthday.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactsTest {
  @Test fun parsesFullDates() {
    assertEquals(ContactDate(7, 14, 1990), Contacts.parseDate("1990-07-14"))
    assertEquals(ContactDate(1, 2, 2001), Contacts.parseDate(" 2001-1-2 "))
  }

  @Test fun parsesDatesWithoutAYear() {
    assertEquals(ContactDate(7, 14, null), Contacts.parseDate("--07-14"))
    assertEquals(ContactDate(12, 31, null), Contacts.parseDate("12-31"))
  }

  @Test fun anInventedYearCountsAsNoYear() {
    assertEquals(ContactDate(7, 14, null), Contacts.parseDate("1604-07-14")) // Google's "no year"
    assertEquals(ContactDate(7, 14, null), Contacts.parseDate("0000-07-14"))
  }

  @Test fun ignoresATimeAfterTheDate() {
    assertEquals(ContactDate(7, 14, 1990), Contacts.parseDate("1990-07-14T00:00:00Z"))
  }

  @Test fun rejectsWhatIsNotADate() {
    assertNull(Contacts.parseDate(null))
    assertNull(Contacts.parseDate(""))
    assertNull(Contacts.parseDate("July 14"))
    assertNull(Contacts.parseDate("1990-13-01"))
    assertNull(Contacts.parseDate("1990-00-10"))
    assertNull(Contacts.parseDate("1990-07-32"))
  }

  @Test fun formatsTheWayContactsStoreIt() {
    assertEquals("1990-07-04", ContactDate(7, 4, 1990).format())
    assertEquals("--07-04", ContactDate(7, 4, null).format())
  }

  @Test fun aContactBecomesAPersonWithItsDates() {
    val p = Contacts.toPerson(ContactInfo("k1", "Ali", ContactDate(7, 14, 1990), ContactDate(6, 1, null)))
    assertEquals("Ali", p.name)
    assertEquals("k1", p.contactKey)
    assertEquals(listOf(BIRTHDAY, ANNIVERSARY), p.events.map { it.kind })
    assertEquals(1990, p.events[0].year)
    assertNull(p.events[1].year)
  }
}
