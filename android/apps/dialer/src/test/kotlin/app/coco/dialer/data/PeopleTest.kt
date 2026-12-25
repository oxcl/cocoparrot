package app.coco.dialer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleTest {
  private fun person(id: Long, card: Card) = Person(id, "k$id", card, card, setOf(id))
  private val index = PeopleIndex(
    listOf(
      person(1, card("John Smith", "+374 77 123456").copy(emails = listOf(Entry("js@bakery.am")))),
      person(2, card("Élodie Brun", "010 555 777").copy(company = "Bakery")),
      person(3, card("Taxi", "112")),
      person(4, card("علی", "0912 345 6789")),
    ),
  )
  private fun names(people: List<Person>) = people.map { it.card.name }

  @Test fun aNumber_isTheSame_withAndWithoutItsCountry() {
    assertTrue(sameNumber("+374 77 123456", "077-12-34-56"))
    assertTrue(sameNumber("+98 912 345 6789", "09123456789"))
    assertFalse(sameNumber("+374 77 123456", "+374 77 123457"))
    // Short ones are what they are.
    assertFalse(sameNumber("112", "0112"))
    assertEquals("John Smith", index.byNumber("077123456")?.card?.name)
    assertEquals("Taxi", index.byNumber("112")?.card?.name)
    assertNull(index.byNumber(""))
    assertNull(index.byNumber("911"))
  }

  @Test fun theKeypad_findsByLettersAndByDigits() {
    assertEquals(listOf("John Smith"), index.byKeys("5646").map { it.first.title }.distinct())
    assertEquals(listOf("John Smith"), index.byKeys("764").map { it.first.title }.distinct())
    assertEquals(listOf("John Smith"), index.byKeys("564676").map { it.first.title }.distinct())
    assertEquals(listOf("Élodie Brun"), index.byKeys("3563").map { it.first.title }.distinct())
    assertEquals(listOf("John Smith"), index.byKeys("0771").map { it.first.title }.distinct())
    assertEquals(listOf("علی"), index.byKeys("3456789").map { it.first.title }.distinct())
    assertEquals(emptyList<String>(), index.byKeys("").map { it.first.title }.distinct())
  }

  @Test fun digitsOfANumber_giveOnlyThatNumber_andANameAllOfThem() {
    val card = Card("Boris", phones = listOf(Entry("091 22 33 44"), Entry("010 555 777")))
    val boris = PeopleIndex(listOf(Person(1, "k", card, card, setOf(1))))
    assertEquals(listOf("091 22 33 44"), boris.byKeys("0912").map { it.second.value })
    assertEquals(2, boris.byKeys("26747").size)
  }

  @Test fun theSearch_findsNamesCompaniesAddressesAndNumbers() {
    assertEquals(listOf("John Smith"), names(index.search("smi jo")))
    assertEquals(listOf("John Smith", "Élodie Brun"), names(index.search("bakery")))
    assertEquals(listOf("Élodie Brun"), names(index.search("elodie")))
    assertEquals(listOf("John Smith"), names(index.search("077 123")))
    assertEquals(listOf("علی"), names(index.search("علي")))
    assertEquals(4, index.search(" ").size)
  }

  @Test fun onlyANumber_canBeDialled() {
    assertEquals("+37477123456", dialled("+374 (77) 12-34-56"))
    assertEquals("*100#", dialled("*100#"))
    listOf("", "7", "anna 77", "a1b2").forEach { assertNull(it, dialled(it)) }
  }

  @Test fun callsOfOneNumberInARow_areOneRow() {
    var id = 0L
    fun call(number: String, kind: CallKind, time: Long) = LoggedCall(id++, number, kind, time, 0)
    val rows = recents(
      listOf(
        call("077123456", CallKind.Missed, 205), call("+37477123456", CallKind.Missed, 201), call("077123456", CallKind.Outgoing, 200),
        call("077123456", CallKind.Outgoing, 199), call("1", CallKind.Outgoing, 150),
      ),
    ) { it / 100 }
    assertEquals(listOf(2, 1, 1, 1), rows.map { it.calls.size })
  }

  @Test fun aCard_isCutToWhatTheServerTakes() {
    val c = Card(" A ".padEnd(300, 'x'), phones = listOf(Entry(" 1 ", " Mobile "), Entry("", "Home"), Entry("1", "Work"))).tidy()
    assertEquals(200, c.name.length)
    assertEquals(listOf(Entry("1", "Mobile")), c.phones)
  }

  @Test fun labels_goBothWays() {
    assertEquals("Mobile", Labels.Phones.word(2, null))
    assertEquals(2 to null, Labels.Phones.type("mobile"))
    assertEquals(0 to "Dacha", Labels.Phones.type("Dacha"))
    assertEquals("Dacha", Labels.Phones.word(0, "Dacha"))
    assertEquals(3 to null, Labels.Emails.type(""))
  }
}
