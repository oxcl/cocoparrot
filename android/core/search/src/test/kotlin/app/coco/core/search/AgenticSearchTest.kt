package app.coco.core.search

import app.coco.core.items.CocoItem
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgenticSearchTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var server: FakeAgentServer? = null
  private val kept = CopyOnWriteArrayList<CocoItem>()

  @After fun close() {
    scope.cancel()
    server?.close()
  }

  private fun search(people: List<SearchPerson> = emptyList(), answer: FakeAgentServer.Response.() -> Unit): AgenticSearch {
    val s = FakeAgentServer(answer).also { server = it }
    val client = AgentSearchClient(CocoHttp.client(s.url), "api/search/agent")
    return AgenticSearch(scope, client, people = { people }, keep = { kept.addAll(it) }, zone = { ZoneId.of("Asia/Tehran") })
  }

  private fun AgenticSearch.await(predicate: (AgentState) -> Boolean): AgentState = runBlocking { withTimeout(10_000) { state.first(predicate) } }
  private fun AgenticSearch.done() = await { it is AgentState.Done || it is AgentState.Failed }

  private val result = """{"type":"result","items":[{"item":{"app":"mail","id":"1:a","container":"1","thread":"1:t","date":5,"who":"Ann","snippet":"the flight"},""" +
    """"preview":"Your flight 😀 is booked","highlights":[[5,11],[12,14],[-1,2],[3,3],[20,99],[4]],"written":true}],"note":null,"searches":3,"extra":1}"""

  @Test fun `progress then the result, over lines split anywhere, with keep-alives and unknown lines`() {
    val search = search(people = listOf(SearchPerson("Ann", listOf("ann@x.com")))) {
      write("\n")
      write("{\"type\":\"progress\",\"step\":1,\"te")
      write("xt\":\"Searching “flight”\"}\n{\"type\":\"thinking\",\"x\":1}\nnot json\n\n")
      Thread.sleep(300)
      val bytes = result + "\n"
      write(bytes.substring(0, 40))
      write(bytes.substring(40))
      end()
    }
    search.start("flight is:sent", "1", "k")
    assertEquals(AgentState.Running("Searching “flight”"), search.await { it is AgentState.Running && it.step != AgenticSearch.STARTING })
    val done = search.done() as AgentState.Done
    val hit = done.hits.single()
    assertEquals("Your flight 😀 is booked", hit.preview)
    assertEquals(listOf(5 until 11, 12 until 14), hit.highlights)
    assertEquals("flight", hit.preview.substring(hit.highlights[0]))
    assertEquals("😀", hit.preview.substring(hit.highlights[1]))
    assertTrue(hit.written)
    assertEquals(listOf("1:a"), kept.map { it.id })

    val request = server!!.requests.single()
    assertTrue(request.line, request.line.startsWith("POST /api/search/agent "))
    val body = CocoJson.decodeFromString(AgentRequest.serializer(), request.body)
    assertEquals(AgentRequest("flight is:sent", "Asia/Tehran", listOf(SearchPerson("Ann", listOf("ann@x.com"))), "1"), body)
  }

  @Test fun `no people and no container are left out of the request`() {
    val search = search { write("$result\n"); end() }
    search.start("flight", null, "k")
    search.done()
    assertEquals("""{"q":"flight","tz":"Asia/Tehran"}""", server!!.requests.single().body)
  }

  @Test fun `a bare offset goes as the Etc zone of its hours`() {
    assertEquals("Europe/Berlin", ZoneId.of("Europe/Berlin").wireName())
    assertEquals("Etc/GMT-3", ZoneId.of("GMT+03:30").wireName())
    assertEquals("Etc/GMT+5", ZoneId.of("-05:00").wireName())
    assertEquals("UTC", ZoneId.of("Z").wireName())
  }

  @Test fun `people are cut to what the server takes`() {
    val many = List(4000) { SearchPerson("n".repeat(300), List(30) { i -> "$i@x.com" }) }
    val cut = AgenticSearch.withinLimits(many + SearchPerson("none", emptyList()))
    assertTrue(cut.size in 1..3000)
    assertTrue(cut.all { it.name.length == 200 && it.addresses.size == 20 })
    assertTrue(CocoJson.encodeToString(AgentRequest.serializer(), AgentRequest("q", people = cut)).toByteArray().size < 1_000_000)
  }

  @Test fun `an error line fails with the server's words`() {
    val search = search { write("{\"type\":\"error\",\"error\":\"ai_timeout\",\"message\":\"It took too long, sorry.\"}\n"); end() }
    search.start("x", null, "k")
    assertEquals(AgentState.Failed("It took too long, sorry."), search.done())
  }

  private fun found(id: String, preview: String) = """{"type":"found","items":[{"item":{"app":"mail","id":"$id","container":"1","thread":"1:t","date":5},"preview":"$preview"}]}""" + "\n"

  @Test fun `results show while the search goes on, and the last line has the final ones`() {
    val search = search {
      write("{\"type\":\"progress\",\"step\":1,\"text\":\"a\"}\n" + found("1:a", "one") + found("1:b", "two") + found("1:a", "better"))
      Thread.sleep(400)
      write("{\"type\":\"progress\",\"step\":2,\"text\":\"b\"}\n")
      Thread.sleep(400)
      write("$result\n")
      end()
    }
    search.start("flight", null, "k")
    val running = search.await { it.hits.size == 2 && it.hits[0].preview == "better" } as AgentState.Running
    assertEquals("a", running.step)
    assertEquals(listOf("1:a", "1:b"), search.await { it is AgentState.Running && it.step == "b" }.hits.map { it.item.id })
    assertEquals(1, search.done().hits.size)
  }

  @Test fun `what was found stays when the connection is lost or the person stops`() {
    val lost = search { write(found("1:a", "one")); end() }
    lost.start("flight", null, "k")
    val done = lost.done() as AgentState.Done
    assertEquals(listOf("1:a"), done.hits.map { it.item.id })
    assertTrue(done.note!!.contains("may be more"))
    server!!.close()
    val stopped = search { write(found("1:a", "one")); repeat(200) { Thread.sleep(20); write("\n") } }
    stopped.start("flight", null, "k")
    stopped.await { it.hits.isNotEmpty() }
    stopped.stop()
    assertEquals(1, (stopped.state.value as AgentState.Done).hits.size)
    assertTrue(server!!.hungUp.await(10, TimeUnit.SECONDS))
  }

  @Test fun `a server without AI is not offered again`() {
    val search = search { head(501, "application/json"); write("{\"error\":\"ai_off\",\"message\":\"No AI\"}"); end() }
    search.start("x", null, "k")
    assertTrue(search.done() is AgentState.Failed)
    assertEquals(false, search.available.value)
  }

  @Test fun `a stream that stops without an answer is a lost connection, and Try again asks again`() {
    var calls = 0
    val search = search {
      if (++calls == 1) { write("{\"type\":\"progress\",\"step\":1,\"text\":\"a\"}\n{\"type\":\"res"); end() } else { write("$result\n"); end() }
    }
    search.start("flight", "7", "k")
    val failed = search.done() as AgentState.Failed
    assertTrue(failed.message, failed.message.contains("connection"))
    search.retry()
    assertTrue(search.await { it is AgentState.Done } is AgentState.Done)
    assertEquals(2, server!!.requests.size)
    assertEquals(server!!.requests[0].body, server!!.requests[1].body)
  }

  @Test fun `changing the query closes the connection, and nothing late comes back`() {
    val search = search {
      write("{\"type\":\"progress\",\"step\":1,\"text\":\"a\"}\n")
      repeat(200) { Thread.sleep(20); write("\n") }
      write("$result\n")
      end()
    }
    search.start("flight", null, "k")
    search.await { it == AgentState.Running("a") }
    search.follow("k") // the same query: it goes on
    assertEquals(AgentState.Running("a"), search.state.value)
    search.follow("other")
    assertEquals(AgentState.Idle, search.state.value)
    assertTrue("the server should see the hang-up", server!!.hungUp.await(10, TimeUnit.SECONDS))
    assertEquals(AgentState.Idle, search.state.value)
    assertTrue(kept.isEmpty())
  }

  @Test fun `no server is said so`() {
    val search = search { }
    server!!.close()
    search.start("x", null, "k")
    assertEquals(AgentState.Failed("Can't reach the server."), search.done())
  }
}
