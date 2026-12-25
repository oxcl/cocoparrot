package app.coco.mail

import app.coco.core.items.FilterContact
import app.coco.core.search.SearchPerson
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchPeopleTest {
  @Test fun `senders become people, grouped by name, without the own mailbox`() {
    val people = knownSenders(
      listOf("Ann Lee <Ann@x.com>", "\"Ann Lee\" <ann@work.com>", "Me <me@x.com>", "bob@y.com", "Ann Lee <ann@x.com>", "no address"),
      own = listOf("ME@x.com"),
    )
    assertEquals(listOf(SearchPerson("Ann Lee", listOf("ann@x.com", "ann@work.com")), SearchPerson("bob@y.com", listOf("bob@y.com"))), people)
    assertEquals(listOf(FilterContact("Ann Lee", "ann@work.com")), contactSuggestions(people, "work"))
    assertEquals(3, contactSuggestions(people, "").size)
  }
}
