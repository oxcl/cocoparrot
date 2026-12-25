package app.coco.birthday.data

import app.coco.core.calendar.CalDate
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoJson
import app.coco.core.store.JdbcSqlDb
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Token : BearerTokenProvider {
  override suspend fun accessToken() = "tok"
  override suspend fun refreshAfterRejected(rejected: String): String? = null
}

class BirthdaysTest {
  private var clock = 1_000L
  private var today = CalDate(2026, 12, 19)
  private var told = 0
  private val db = JdbcSqlDb().also { db -> LocalDb.SCHEMA.forEach { db.exec(it) } }
  private val kv = MemoryKeyValueStore()
  private fun phone() = Birthdays({ db }, kv, { clock }, { today }) { told++ }
  private val here = phone()

  /** The server's side: what it was sent, and what it has. */
  private val sent = mutableListOf<SyncRequest>()
  private var there = listOf<SyncedPerson>()
  private var times = ReminderTimes(listOf(9), 3)
  private var status = HttpStatusCode.OK
  private var during: () -> Unit = {}
  private val api = BirthdayApi({ "https://b.test/" }, Token(), MockEngine { req ->
    assertEquals("https://b.test/api/v1/sync", req.url.toString())
    assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
    val request = CocoJson.decodeFromString<SyncRequest>(String(req.body.toByteArray()))
    during()
    if (status == HttpStatusCode.OK) {
      sent += request
      val ids = request.changes.map { it.id }
      there = there.filter { it.id !in ids } + request.changes.mapNotNull { c -> c.person?.let { SyncedPerson(c.id, it.name, it.starred, it.contactKey, it.notes, it.presents, it.events, c.updatedAt) } }
      request.settings.notifyHours?.let { times = ReminderTimes(it, request.settings.daysBefore!!) }
    }
    respond(if (status == HttpStatusCode.OK) CocoJson.encodeToString(SyncResponse.serializer(), SyncResponse(there, times)) else """{"error":"A day off"}""", status, headersOf(HttpHeaders.ContentType, "application/json"))
  })
  private suspend fun sync(account: String = "s#1", on: Birthdays = here) = on.sync(api, account, "mia")

  private fun person(name: String, month: Int = 12, day: Int = 22, year: Int? = 1990) = PersonDto(name = name, events = listOf(EventDto(BIRTHDAY, month = month, day = day, year = year)))
  private fun remote(id: String, name: String, at: Long = 1) = SyncedPerson(id, name, false, null, "", emptyList(), person(name).events, at)
  private val names get() = here.people.value!!.map { it.name }
  private fun one(name: String) = here.people.value!!.first { it.name == name }

  @Test fun everythingWorksWithoutAnAccount_andIsThereAfterARestart() = runTest {
    here.load()
    assertEquals(emptyList<PersonDto>(), here.people.value)
    here.save(person("Ali"))
    here.save(person("Mia", 12, 18))
    here.setStarred(listOf(one("Ali")), true)
    here.setTimes(ReminderTimes(listOf(8, 18), 5))
    val again = phone().also { it.load() }
    assertEquals(listOf("Ali" to 3, "Mia" to 364), again.people.value!!.map { it.name to it.soonest.daysAway })
    assertEquals(36, again.people.value!!.first().soonest.turning)
    assertTrue(again.people.value!!.first().starred)
    assertEquals(ReminderTimes(listOf(8, 18), 5), again.times.value)
    assertEquals(4, told)
    today = CalDate(2026, 12, 22)
    here.load()
    assertEquals(0, one("Ali").soonest.daysAway)
    here.delete(listOf(one("Ali"), one("Mia")))
    assertEquals(0, db.query("SELECT 1 FROM people") {}.size)
  }

  @Test fun aDateRepeatsInItsOwnCalendar_andNobodyWhoDiedGetsOlder() {
    val p = PersonDto("x", "Sara", events = listOf(EventDto(BIRTHDAY, calendar = "jalali", month = 12, day = 30, year = 1370), EventDto(DEATH, month = 1, day = 2, year = 2020), EventDto(OTHER, "Now", month = 12, day = 19, year = 2026)))
    val (now, death, birthday) = p.comingUp(today).events
    assertEquals(Triple("2026-12-19", 0, null), Triple(now.next, now.daysAway, now.turning))
    assertEquals(Triple("2027-01-02", 14, 7), Triple(death.next, death.daysAway, death.turning))
    // 1405 has no 30 Esfand: the 29th.
    assertEquals(Triple("2027-03-20", "1405-12-29", null), Triple(birthday.next, birthday.nextDate, birthday.turning))
  }

  @Test fun firstSignIn_bringsEveryoneAlong_andTakesWhoIsThere() = runTest {
    there = listOf(remote("r1", "Ravi"))
    here.save(person("Ali"))
    val id = one("Ali").id!!
    sync()
    assertEquals(listOf("Ali", "Ravi"), names)
    val change = sent.single().changes.single()
    assertEquals(Triple(id, false, "Ali"), Triple(change.id, change.known, change.person!!.name))
    assertTrue(!change.deleted)
    assertEquals(SettingsDto(ZoneId.systemDefault().id), sent.single().settings)
    sync()
    assertEquals(emptyList<Change>(), sent.last().changes)
    // From now on they are known: changed and deleted by that id.
    clock = 2_000
    here.delete(listOf(one("Ravi")))
    assertEquals(listOf("Ali"), names)
    sync()
    assertEquals(Change("r1", 2_000, known = true, deleted = true, person = null), sent.last().changes.single())
    // Deleted elsewhere.
    there = emptyList()
    sync()
    assertEquals(emptyList<String>(), names)
  }

  @Test fun changesWait_whileTheServerCantBeReached() = runTest {
    status = HttpStatusCode.InternalServerError
    here.save(person("Ali"))
    assertThrows(Exception::class.java) { kotlinx.coroutines.runBlocking { sync() } }
    assertEquals(listOf("Ali"), names)
    status = HttpStatusCode.OK
    sync()
    assertEquals(1, sent.single().changes.size)
  }

  @Test fun aChangeMadeWhileSyncing_isKept_andGoesNext() = runTest {
    here.save(person("Ali"))
    var ali = one("Ali")
    // The clock doesn't move: a change is newer all the same.
    during = { during = {}; kotlinx.coroutines.runBlocking { here.save(ali.copy(notes = "Tea")) } }
    sync()
    assertEquals("Tea", one("Ali").notes)
    assertEquals("", there.single().notes)
    sync()
    assertEquals("Tea", there.single().notes)
    assertTrue(sent.last().changes.single().known)
    ali = one("Ali")
    assertEquals(1_001, there.single().updatedAt)
  }

  @Test fun moreThanTheServerTakesAtOnce_goInSeveralRounds() = runTest {
    here.import((1..230).map { person("P$it") })
    sync()
    assertEquals(listOf(100, 100, 30), sent.map { it.changes.size })
    assertEquals(230, names.size)
  }

  @Test fun whenToBeReminded_isSentOnlyWhenChangedHere() = runTest {
    times = ReminderTimes(listOf(7), 1)
    sync()
    assertEquals(ReminderTimes(listOf(7), 1), here.times.value)
    here.setTimes(ReminderTimes(listOf(20), 2))
    sync()
    assertEquals(ReminderTimes(listOf(20), 2), times)
    times = ReminderTimes(listOf(6), 0)
    sync()
    assertEquals(ReminderTimes(listOf(6), 0), here.times.value)
  }

  @Test fun anotherAccountsPeople_areNotSent_untilThePersonSaysSo() = runTest {
    there = listOf(remote("r1", "Ravi"))
    sync("s#1")
    assertNull(here.belongsToAnother("s#1"))
    assertEquals("mia", here.belongsToAnother("s#2"))
    sent.clear()
    there = emptyList()
    sync("s#2")
    assertEquals(0, sent.size)
    assertEquals(listOf("Ravi"), names)
    here.detach()
    assertNull(here.belongsToAnother("s#2"))
    sync("s#2")
    val change = sent.single().changes.single()
    assertEquals("Ravi" to false, change.person!!.name to change.known)
    assertNotEquals("r1", change.id)
    here.clear()
    assertEquals(emptyList<String>(), names)
    assertEquals(ReminderTimes(), here.times.value)
  }

  @Test fun importingContacts_addsNobodyTwice() = runTest {
    val contacts = listOf(person("Ali").copy(contactKey = "a"), person("Mia").copy(contactKey = "b"), person("Mia").copy(contactKey = "b"))
    assertEquals(ImportResult(2, 1), here.import(contacts))
    assertEquals(ImportResult(0, 3), here.import(contacts))
    assertEquals(2, names.size)
    assertTrue(here.takeImportOffer())
    assertTrue(!here.takeImportOffer())
  }
}
