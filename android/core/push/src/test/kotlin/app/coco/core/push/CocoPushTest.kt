package app.coco.core.push

import android.content.Context
import android.content.ContextWrapper
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.items.CocoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CocoPushTest {
  private class RecordingHandler : PushHandler {
    val items = mutableListOf<CocoItem>()
    val syncs = mutableListOf<String>()
    val notices = mutableListOf<String>()
    var registrations = 0
    var dropped = 0
    override fun onItem(context: Context, item: CocoItem) { items += item }
    override fun onSync(context: Context, app: String) { syncs += app }
    override fun onNotice(context: Context, app: String, notice: String, message: String) { notices += "$app/$notice: $message" }
    override fun onRegistrationChanged(context: Context) { registrations++ }
    override fun onDropped(context: Context) { dropped++ }
  }

  private class FakeTransport(
    override val id: String,
    override val rank: Int,
    private val token: String? = null,
    private val availability: PushAvailability = PushAvailability.Available,
    override val skippedAfterCrash: Boolean = false,
  ) : PushTransport {
    var on = false
    override val title = id
    override val summary = ""
    override val status = MutableStateFlow(PushStatus(""))
    override fun availability(context: Context) = availability
    override suspend fun registration(context: Context) = PushRegistration(id, token)
    override fun start(context: Context) { on = true }
    override fun stop(context: Context) { on = false }
  }

  private val context: Context = ContextWrapper(null)
  private val kv = MemoryKeyValueStore()
  private val handler = RecordingHandler()
  private val google = FakeTransport("fcm", 100, "f1", skippedAfterCrash = true)
  private val socket = FakeTransport("socket", 50)
  private val none = NoPush("")

  private fun start(vararg transports: PushTransport = arrayOf(socket, none, google), safeMode: Boolean = false) =
    CocoPush.init(context, handler, own = transports.toList(), safeMode = safeMode, kv = kv, found = emptyList())

  private suspend fun register(vararg can: String = arrayOf("socket", "fcm")) = CocoPush.sync(context, force = true) { can.toList() }

  @Test fun nothingIsChosen_untilThePersonDoes_andTheChoiceIsKept() = runTest {
    start()
    assertNull(CocoPush.choice.value)
    assertNull(CocoPush.registration())
    assertEquals(listOf("fcm", "socket", "none"), CocoPush.options(context).map { it.transport.id })
    CocoPush.choose(context, "socket")
    assertEquals(1, handler.registrations)
    start()
    assertEquals("socket", CocoPush.choice.value)
    assertEquals(PushRegistration("socket"), CocoPush.registration())
  }

  @Test fun aWayThatAnUpdateTookAway_isChosenAnew_andTheServerHearsOfIt() = runTest {
    start()
    CocoPush.choose(context, "fcm")
    register()
    start(socket, none)
    assertNull(CocoPush.choice.value)
    assertFalse(socket.on)
    CocoPush.choose(context, "socket")
    register()
    assertTrue(socket.on)
  }

  @Test fun theOldTransport_stopsOnlyOnceTheServerHasTheNewOne() = runTest {
    start()
    CocoPush.choose(context, "fcm")
    assertFalse(google.on) // not signed in: nothing listens
    register()
    assertTrue(google.on)

    CocoPush.choose(context, "socket")
    assertTrue(google.on && !socket.on)
    register()
    assertTrue(!google.on && socket.on)

    // The next start of the app goes on listening without asking anyone.
    socket.on = false
    start()
    assertTrue(socket.on)
  }

  /** An app with one way needs no choice, but without a server there is still nothing to listen to. */
  @Test fun theOnlyTransport_listensOnlyWhileTheServerHasThePhone() = runTest {
    start(socket)
    assertFalse(socket.on)
    register()
    assertTrue(socket.on)
    socket.on = false
    start(socket)
    assertTrue(socket.on)
    CocoPush.signedOut(context)
    assertFalse(socket.on)
  }

  @Test fun aServerWithoutGooglePush_makesItUnavailable_andTheOldOneGoesOn() = runTest {
    start()
    CocoPush.choose(context, "socket")
    register()
    CocoPush.choose(context, "fcm")
    CocoPush.registrar.refused(listOf("socket"))
    CocoPush.start(context)
    assertTrue(socket.on && !google.on)
    val options = CocoPush.options(context).associate { it.transport.id to it.isAvailable }
    assertEquals(mapOf("fcm" to false, "socket" to true, "none" to true), options)
  }

  @Test fun signingOut_stopsListening_butKeepsTheChoice() = runTest {
    start()
    CocoPush.choose(context, "socket")
    register()
    CocoPush.dropped(context, "fcm") // an old one says goodbye: nothing changes
    assertTrue(socket.on)
    CocoPush.dropped(context, "socket")
    assertFalse(socket.on)
    assertEquals(1, handler.dropped)
    start()
    assertFalse(socket.on)
    assertEquals("socket", CocoPush.choice.value)
  }

  @Test fun theServerEndingTheTransportThePersonJustLeft_isNotADrop() = runTest {
    start()
    CocoPush.choose(context, "socket")
    register()
    CocoPush.choose(context, "fcm")
    CocoPush.dropped(context, "socket") // may arrive before the answer to the change
    assertEquals(0, handler.dropped)
    assertEquals(PushRegistration("socket"), CocoPush.registrar.server.value.has)
  }

  @Test fun anAppWithOneTransport_needsNoChoice() = runTest {
    start(google)
    assertEquals("fcm", CocoPush.choice.value)
    register()
    assertTrue(google.on)
    assertEquals("Push: on", CocoPush.statusText("Push"))
    CocoPush.registrationChanged(context, "fcm")
    assertEquals(1, handler.registrations)

    start(FakeTransport("fcm", 100, availability = PushAvailability.Unavailable("This build has no Firebase settings.")))
    assertEquals("Push: off (This build has no Firebase settings)", CocoPush.statusText("Push"))
  }

  @Test fun afterACrash_googleStaysOff() = runTest {
    start(google, safeMode = true)
    assertFalse(google.on)
    assertNull(CocoPush.token())
    assertEquals("Push: paused after a crash; reopen the app later", CocoPush.statusText("Push"))
  }

  @Test fun messages_reachTheHandler() {
    start(google)
    assertTrue(CocoPush.dispatch(context, mapOf("kind" to "item", "app" to "mail", "id" to "3:abc", "thread" to "3:t1", "date" to "5")))
    assertTrue(CocoPush.dispatch(context, mapOf("kind" to "sync", "app" to "sms")))
    assertTrue(CocoPush.dispatch(context, mapOf("kind" to "notice", "app" to "mail", "notice" to "storage", "message" to "90% full")))
    assertEquals(listOf("mail/3:abc"), handler.items.map { it.key })
    assertEquals(listOf("sms"), handler.syncs)
    assertEquals(listOf("mail/storage: 90% full"), handler.notices)
  }

  @Test fun unreadableOrUnknownMessages_areDropped() {
    start(google)
    assertFalse(CocoPush.dispatch(context, mapOf("type" to "mail", "accountId" to "3")))
    assertFalse(CocoPush.dispatch(context, mapOf("kind" to "item", "app" to "mail")))
    assertFalse(CocoPush.dispatch(context, mapOf("kind" to "future-thing")))
    assertTrue(handler.items.isEmpty() && handler.syncs.isEmpty())
  }
}
