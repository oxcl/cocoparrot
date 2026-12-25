package app.coco.dialer.data

import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSyncTest {
  private val phone = FakePhone()
  private val server = FakeServer()
  private val store = FakeStore()
  private val sync = ContactSync(phone, server, store)

  private fun sync(manyGone: ManyGone = ManyGone.Ask, account: String = "me") = runBlocking { sync.sync(account, manyGone) }
  private fun same(vararg cards: Card) {
    val byName = compareBy<Card> { it.name }.thenBy { it.phones.toString() }
    assertEquals(cards.toList().sortedWith(byName), phone.contacts.values.sortedWith(byName))
    assertEquals(cards.toList().sortedWith(byName), server.alive.map { it.card }.sortedWith(byName))
  }
  /** Nothing is left to do: another sync writes nothing on either side. */
  private fun quiet() {
    val before = phone.writes to server.uploads
    sync()
    assertEquals(before, phone.writes to server.uploads)
  }

  @Test fun theFirstSync_bringsBothTogether_withoutDoubles() {
    phone.add(card("Anna", "077 123456"))
    phone.add(card("Only here", "1"))
    server.put(Card("Anna", notes = "Baker", phones = listOf(Entry("+374 77 123456", "Mobile"))))
    server.put(card("Only there", "2"))
    // The same name is not the same person when the numbers are others.
    phone.add(card("Ali", "5551111"))
    server.put(card("Ali", "5552222"))
    sync()
    assertEquals(5, phone.contacts.size)
    assertEquals(5, server.alive.size)
    assertEquals("Baker", phone.contacts.values.single { it.name == "Anna" }.notes)
    quiet()
  }

  @Test fun everyChange_reachesTheOtherSide() {
    listOf("A", "B", "C", "D").forEach { phone.add(card(it, "1")) }
    sync()
    phone.edit("A") { it.copy(notes = "new", starred = true) }
    phone.remove("B")
    phone.add(card("E", "5"))
    server.edit("C") { it.copy(company = "Bakery", phones = it.phones + Entry("2", "Work")) }
    server.remove("D")
    server.put(card("F", "6"))
    sync()
    same(
      card("A", "1").copy(notes = "new", starred = true), card("C", "1").copy(company = "Bakery", phones = listOf(Entry("1", "Mobile"), Entry("2", "Work"))),
      card("E", "5"), card("F", "6"),
    )
    quiet()
  }

  @Test fun changesOfOneContactOnBothSides_areBothKept() {
    phone.add(card("A", "1", "2"))
    sync()
    phone.edit("A") { it.copy(notes = "from here", phones = listOf(Entry("1", "Work"), Entry("3", "Mobile"))) }
    server.edit("A") { it.copy(company = "from there", phones = it.phones + Entry("4", "Home")) }
    sync()
    same(Card("A", "from there", "from here", phones = listOf(Entry("1", "Work"), Entry("3", "Mobile"), Entry("4", "Home"))))
    quiet()
  }

  @Test fun aChange_winsOverADeletion() {
    phone.add(card("A", "1"))
    phone.add(card("B", "2"))
    sync()
    phone.edit("A") { it.copy(notes = "still needed") }
    server.remove("A")
    phone.remove("B")
    server.edit("B") { it.copy(notes = "still needed") }
    sync()
    same(card("A", "1").copy(notes = "still needed"), card("B", "2").copy(notes = "still needed"))
    quiet()
  }

  @Test fun manyGoneAtOnce_waitForAnAnswer_whileTheRestGoesOn() {
    repeat(20) { phone.add(card("P$it", "$it")) }
    sync()
    phone.contacts.keys.toList().take(15).forEach { phone.contacts.remove(it) }
    phone.add(card("New", "99"))
    assertEquals(SyncResult.Gone(15), sync())
    assertEquals(21, server.alive.size)
    assertEquals(SyncResult.Gone(15), sync())
    assertEquals(SyncResult.Done, sync(ManyGone.PutBack))
    assertEquals(21, phone.contacts.size)
    quiet()
    phone.contacts.clear()
    assertEquals(SyncResult.Gone(21), sync())
    assertEquals(SyncResult.Done, sync(ManyGone.Delete))
    same()
  }

  @Test fun contactsThatComeBackWithNewIds_areTheSameOnes() {
    repeat(12) { phone.add(card("P$it", "555000$it")) }
    sync()
    val ids = server.alive.map { it.id }.toSet()
    // The account was removed from the phone and added again.
    val cards = phone.contacts.values.toList()
    phone.contacts.clear()
    cards.forEach { phone.add(it) }
    assertEquals(SyncResult.Done, sync())
    assertEquals(ids, server.alive.map { it.id }.toSet())
    assertEquals(12, phone.contacts.size)
    quiet()
  }

  @Test fun anotherAccount_startsOver_andDeletesNothing() {
    phone.add(card("A", "1"))
    sync()
    val other = FakeServer().apply { put(card("B", "2")) }
    runBlocking { ContactSync(phone, other, store).sync("someone else") }
    assertEquals(setOf("A", "B"), phone.contacts.values.map { it.name }.toSet())
    assertEquals(setOf("A", "B"), other.alive.map { it.name }.toSet())
  }

  @Test fun aPhoneThatWritesThingsItsOwnWay_isNotWrittenToAgainAndAgain_norItsWayTakenForAChange() {
    val own = FakePhone { c -> c.copy(notes = c.notes.take(5), phones = c.phones.take(2)) }
    val sync = ContactSync(own, server, store)
    val web = card("A", "1", "2", "3").copy(notes = "a long note")
    server.put(web)
    runBlocking { repeat(3) { sync.sync("me") } }
    assertEquals(1, own.writes)
    assertEquals(web, server.alive.single().card)
    // A change here leaves what the phone couldn't hold.
    own.edit("A") { it.copy(company = "Bakery") }
    runBlocking { sync.sync("me") }
    assertEquals(web.copy(company = "Bakery"), server.alive.single().card)
  }

  @Test fun anEmptiedContact_isNotSent() {
    phone.add(card("A", "1"))
    sync()
    phone.edit("A") { Card() }
    sync()
    assertEquals("A", server.alive.single().name)
  }

  /** Whatever happens on both sides, and wherever the connection breaks, both end up the same and no one is lost or doubled. */
  @Test fun anything_endsTheSameOnBothSides() {
    repeat(400) { seed ->
      val random = Random(seed)
      val phone = FakePhone()
      val server = FakeServer()
      val store = FakeStore()
      val sync = ContactSync(phone, server, store)
      var n = 0
      fun new() = card("N${n++}", "${random.nextInt(1_000_000, 9_999_999)}")
      fun change(c: Card) = when (random.nextInt(4)) {
        0 -> c.copy(notes = "n${random.nextInt(9)}")
        1 -> c.copy(phones = c.phones + Entry("${random.nextInt(1_000_000, 9_999_999)}", "Work"))
        2 -> c.copy(phones = c.phones.drop(1))
        else -> c.copy(starred = !c.starred)
      }
      val deleted = mutableSetOf<String>()
      repeat(12) {
        repeat(random.nextInt(4)) {
          val here = phone.contacts.values.randomOrNull(random)
          val there = server.alive.randomOrNull(random)
          when (random.nextInt(6)) {
            0 -> phone.add(new())
            1 -> server.put(new())
            2 -> here?.let { phone.edit(it.name, ::change) }
            3 -> there?.let { server.edit(it.name, ::change) }
            4 -> here?.let { phone.remove(it.name); deleted += it.name }
            else -> there?.let { server.remove(it.name); deleted += it.name }
          }
        }
        server.failBefore = if (random.nextInt(3) == 0) random.nextInt(4) else -1
        server.failAfter = if (random.nextInt(4) == 0) 0 else -1
        try {
          runBlocking { sync.sync("me", ManyGone.Delete) }
        } catch (_: IOException) {
        }
      }
      server.failBefore = -1
      server.failAfter = -1
      runBlocking { sync.sync("me", ManyGone.Delete) }
      val here = phone.contacts.values.associateBy { it.name }
      val there = server.alive.map { it.card }
      assertEquals("seed $seed: doubled", here.size, phone.contacts.size)
      assertEquals("seed $seed", here, there.associateBy { it.name })
      assertEquals("seed $seed: doubled", here.size, there.size)
      val lost = (0 until n).map { "N$it" }.filter { it !in here && it !in deleted }
      assertTrue("seed $seed lost $lost", lost.isEmpty())
      val writes = phone.writes to server.uploads
      runBlocking { sync.sync("me") }
      assertEquals("seed $seed isn't quiet", writes, phone.writes to server.uploads)
    }
  }
}
