package app.coco.pills.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoJson
import app.coco.core.store.JdbcSqlDb
import app.coco.pills.core.Dose
import app.coco.pills.core.Merge
import app.coco.pills.core.Pill
import app.coco.pills.core.STOCK_REFILL
import app.coco.pills.core.Schedule
import app.coco.pills.core.StockEntry
import app.coco.pills.core.TAKEN
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

/** Without an account, signing in and out, and changing accounts: nothing is lost, and nothing is there twice. */
class AccountTest {
  private val hour = 3_600_000L
  private val day = 24 * hour
  private val start = 1_798_243_200_000L // 26 December 2026, 00:00 UTC
  private var now = start

  /** One account on a server, with the rules of workers/pills/src/store.ts; answers [page] rows of a kind at a time. */
  private inner class Server(val page: Int = 1000) {
    var rev = 0L
    val pills = LinkedHashMap<String, Pair<PillChange, Long>>()
    val doses = LinkedHashMap<Pair<String, Long>, Pair<Dose, Long>>()
    val stock = LinkedHashMap<String, Pair<StockEntry, Long>>()
    var online = true

    fun answer(b: SyncBody): SyncAnswer {
      if (!online) throw IOException("offline")
      if (b.pills.size + b.doses.size + b.stock.size > 0) rev++
      for (p in b.pills.map(SyncEngine::fromJson)) if (p.updatedAt >= (pills[p.id]?.first?.updatedAt ?: 0)) pills[p.id] = p to rev
      for (d in b.doses) if (Merge.dose(doses[d.pillId to d.dueAt]?.first, d) === d) doses[d.pillId to d.dueAt] = d to rev
      for (s in b.stock) if (Merge.stock(stock[s.id]?.first, s) === s) stock[s.id] = s to rev
      val gone = pills.values.map { it.first }.filterIsInstance<PillChange.Delete>().map { it.id }
      doses.keys.removeAll { it.first in gone }
      stock.values.removeAll { it.first.pillId in gone }
      val revs = (pills.values.map { it.second } + doses.values.map { it.second } + stock.values.map { it.second }).filter { it > b.cursor }.sorted()
      val upto = revs.getOrNull(page - 1) ?: rev
      fun <T> since(rows: Collection<Pair<T, Long>>) = rows.filter { it.second > b.cursor && it.second <= upto }.map { it.first }
      return SyncAnswer(upto, upto < rev, since(pills.values).map(SyncEngine::toJson), since(doses.values), since(stock.values))
    }
  }

  private inner class Phone {
    val repo = PillsRepository(JdbcSqlDb(LocalDb.SCHEMA)) { now }
    var account: String? = null
    var name = "mia"
    var server: Server? = null
    val engine = SyncEngine(repo, { account?.let { Owner(it, name) } }) {
      PillsApi({ "https://p.test/" }, object : BearerTokenProvider {
        override suspend fun accessToken() = "tok"
        override suspend fun refreshAfterRejected(rejected: String): String? = null
      }, MockEngine { req ->
        val body = CocoJson.decodeFromString(SyncBody.serializer(), String(req.body.toByteArray()))
        respond(CocoJson.encodeToString(SyncAnswer.serializer(), server!!.answer(body)), headers = headersOf(HttpHeaders.ContentType, "application/json"))
      })
    }

    fun signIn(to: Server, key: String = "1@https://a.test") = apply { account = key; server = to; sync() }
    fun sync() = runBlocking { engine.sync() }
    fun add(id: String, name: String, stock: Double = 30.0, schedule: Schedule = daily) =
      repo.createPill(Pill(id, name, schedule = schedule, startAt = 0, restockThreshold = 5.0, updatedAt = 0), stock)
    fun take(id: String, dueAt: Long) = assertEquals(AnswerResult.OK, repo.answer(id, dueAt, TAKEN, ZoneOffset.UTC))
    val names get() = repo.state.value.pills.map { it.name }
    fun stock(id: String) = repo.state.value.stock(id)
    fun taken(id: String) = repo.state.value.records(id).values.filter { it.status == TAKEN }.map { it.dueAt }.toSet()
  }

  private val daily = Schedule.Calendar(1, "day", listOf("08:00"), "2026-12-26")

  @Test fun withoutAnAccountNothingIsSentAndEverythingWorks() {
    val phone = Phone()
    phone.add("a", "Iron")
    now += 8 * hour
    phone.take("a", start + 8 * hour)
    phone.sync() // no server at all: it would throw
    assertEquals(29.0, phone.stock("a"), 0.0)
    assertNull(phone.repo.state.value.owner)
  }

  @Test fun thePillsOfAPhoneWithoutAnAccountGoUpAndReachTheOther() {
    val server = Server(page = 2)
    val one = Phone().apply { add("a", "Iron"); add("b", "Zinc") }
    val two = Phone().apply { add("c", "Magnesium") }
    now += 8 * hour
    one.take("a", start + 8 * hour)
    one.signIn(server)
    two.signIn(server)
    one.sync()
    for (phone in listOf(one, two)) {
      assertEquals(listOf("Iron", "Magnesium", "Zinc"), phone.names)
      assertEquals(29.0, phone.stock("a"), 0.0)
      assertTrue(phone.repo.dirty(10).isEmpty)
    }
  }

  @Test fun theSamePillEnteredOnTwoPhonesIsOne() {
    val server = Server()
    val one = Phone().apply { add("a", "Vitamin D", stock = 28.0) }
    val two = Phone().apply { add("b", "vitamin d ", stock = 30.0, schedule = daily.copy(start = "2026-12-20")); add("c", "vitamin d", schedule = daily.copy(times = listOf("20:00"))) }
    now += 8 * hour
    one.take("a", start + 8 * hour)
    two.take("b", start + 8 * hour)
    now += day
    two.take("b", start + day + 8 * hour)
    one.signIn(server)
    two.signIn(server)
    one.sync()
    for (phone in listOf(one, two)) {
      // The one at another time is another reminder: only the person can say.
      assertEquals(setOf("a", "c"), phone.repo.state.value.pills.map { it.id }.toSet())
      assertEquals(setOf(start + 8 * hour, start + day + 8 * hour), phone.taken("a"))
      assertEquals(27.0, phone.stock("a"), 0.0)
      assertTrue(phone.repo.dirty(10).isEmpty)
    }
  }

  @Test fun onesCountedFromTheLastDoseAreNeverTakenForEachOther() {
    val server = Server()
    val cold = Schedule.Interval(360, "taken", start)
    Phone().apply { add("a", "Cold", schedule = cold) }.signIn(server)
    val two = Phone().apply { add("b", "Cold", schedule = cold) }.signIn(server)
    assertEquals(listOf("Cold", "Cold"), two.names)
  }

  @Test fun signedOutKeepingThePillsAndInAgainTheyAreTheSame() {
    val server = Server()
    val phone = Phone().apply { add("a", "Iron"); add("b", "Zinc"); add("c", "Selenium") }.signIn(server)
    val other = Phone().signIn(server)
    phone.account = null
    phone.repo.release()
    now += hour
    phone.repo.deletePill("b")
    phone.repo.addStock("a", STOCK_REFILL, 10.0)
    other.repo.deletePill("c")
    other.sync()
    phone.signIn(server)
    other.sync()
    for (p in listOf(phone, other)) {
      assertEquals(listOf("Iron"), p.names)
      assertEquals(40.0, p.stock("a"), 0.0)
    }
  }

  @Test fun aSessionTheServerEndedLosesNothing() {
    val server = Server()
    val phone = Phone().apply { add("a", "Iron") }.signIn(server)
    val cursor = phone.repo.cursor
    phone.account = null
    phone.add("b", "Zinc")
    phone.sync()
    assertEquals(listOf("Iron", "Zinc"), phone.names)
    phone.signIn(server)
    assertTrue(phone.repo.cursor > cursor)
    assertEquals(setOf("a", "b"), server.pills.keys)
  }

  @Test fun anotherAccountGetsNothingBeforeThePersonSaysSo() {
    val first = Server()
    val second = Server()
    val phone = Phone().apply { add("a", "Iron") }.signIn(first)
    Phone().apply { add("z", "Zinc") }.signIn(second)
    // The first user of another server, with the same number.
    phone.name = "tom"
    phone.signIn(second, "1@https://b.test")
    assertEquals(listOf("Iron"), phone.names)
    assertEquals(setOf("z"), second.pills.keys)
    assertTrue(phone.repo.state.value.isOfAnotherThan("1@https://b.test"))
    assertEquals("mia", phone.repo.state.value.ownerName)

    phone.repo.release()
    phone.sync()
    assertEquals("tom", phone.repo.state.value.ownerName)
    assertEquals(listOf("Iron", "Zinc"), phone.names)
    assertEquals(setOf("z", "a"), second.pills.keys)
  }

  @Test fun removedFromThisPhoneTheyStayOnTheServer() {
    val first = Server()
    val phone = Phone().apply { add("a", "Iron") }.signIn(first)
    phone.repo.clear()
    phone.signIn(Server().also { Phone().apply { add("z", "Zinc") }.signIn(it) }, "2@https://a.test")
    assertEquals(listOf("Zinc"), phone.names)
    assertEquals(setOf("a"), first.pills.keys)
  }

  @Test fun offlineAtTheFirstSignInNothingChanges() {
    val server = Server().apply { online = false }
    val phone = Phone().apply { add("a", "Iron") }
    assertTrue(runCatching { phone.signIn(server) }.isFailure)
    assertNull(phone.repo.state.value.owner)
    server.online = true
    phone.sync()
    assertEquals(listOf("Iron"), phone.names)
    assertEquals(setOf("a"), server.pills.keys)
  }
}
