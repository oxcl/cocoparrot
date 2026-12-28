package app.coco.core.push.unified

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.items.CocoItem
import app.coco.core.push.CocoPush
import app.coco.core.push.NoPush
import app.coco.core.push.PushAvailability
import app.coco.core.push.PushHandler
import app.coco.core.push.PushRegistration
import app.coco.core.push.UnifiedPush
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnifiedTransportTest {
  private val context: Application = RuntimeEnvironment.getApplication()
  private val kv = MemoryKeyValueStore()
  private val transport = UnifiedTransport { kv }
  private var changed = 0

  private val handler = object : PushHandler {
    override fun onItem(context: Context, item: CocoItem) = Unit
    override fun onRegistrationChanged(context: Context) { changed++ }
  }

  @Before fun setUp() {
    CocoPush.init(context, handler, own = listOf(transport, NoPush("Nothing")), kv = MemoryKeyValueStore(), found = emptyList())
  }

  private fun install(distributor: String) = shadowOf(context.packageManager).run {
    val receiver = ComponentName(distributor, "$distributor.Receiver")
    addReceiverIfNotPresent(receiver)
    addIntentFilterForReceiver(receiver, IntentFilter(UnifiedPush.REGISTER))
  }

  private fun asked(action: String) = shadowOf(context).broadcastIntents.filter { it.action == action }

  private fun say(action: String, token: String, extras: Intent.() -> Unit = {}) =
    transport.received(context, Intent(action).putExtra(UnifiedPush.TOKEN, token).apply(extras))

  private fun registration(): PushRegistration? = runBlocking { transport.registration(context) }

  @Test fun withoutADistributor_itCantBeChosen() {
    assertEquals("Coco Cloud", transport.title)
    assertTrue(transport.availability(context) is PushAvailability.Unavailable)
    assertNull(registration())
    assertTrue(asked(UnifiedPush.REGISTER).isEmpty())
  }

  @Test fun cocoPush_isAskedFirst_andItsAddressGoesToTheServer() {
    install("io.example.ntfy")
    install("com.cocoparrot.cloud")
    CocoPush.choose(context, "unified")
    assertEquals(1, changed)
    assertNull(registration())
    val ask = asked(UnifiedPush.REGISTER).single()
    assertEquals("com.cocoparrot.cloud", ask.`package`)
    val token = ask.getStringExtra(UnifiedPush.TOKEN)!!

    say(UnifiedPush.NEW_ENDPOINT, "somebody else") { putExtra(UnifiedPush.ENDPOINT, "https://evil.example.org/p") }
    assertEquals(1, changed)
    say(UnifiedPush.NEW_ENDPOINT, token) { putExtra(UnifiedPush.ENDPOINT, "https://push.example.org/p/1"); putExtra(UnifiedPush.ID, "m1") }
    assertEquals(2, changed)
    assertEquals("m1", asked(UnifiedPush.MESSAGE_ACK).single().getStringExtra(UnifiedPush.ID))
    val keys = transport.agreement(context)!!.keys
    assertEquals(PushRegistration("unified", """{"endpoint":"https://push.example.org/p/1","p256dh":"${keys.public}","auth":"${keys.auth}"}"""), registration())

    // Every start asks again with the same token; the same answer changes nothing.
    transport.start(context)
    assertEquals(token, asked(UnifiedPush.REGISTER).last().getStringExtra(UnifiedPush.TOKEN))
    say(UnifiedPush.NEW_ENDPOINT, token) { putExtra(UnifiedPush.ENDPOINT, "https://push.example.org/p/1") }
    assertEquals(2, changed)

    transport.stop(context)
    assertEquals(token, asked(UnifiedPush.UNREGISTER).single().getStringExtra(UnifiedPush.TOKEN))
    assertNull(transport.agreement(context))
  }

  @Test fun anAnswerThatComesLate_counts_andARefusedTokenIsntUsedAgain() {
    install("com.cocoparrot.cloud")
    CocoPush.choose(context, "unified")
    transport.start(context)
    val first = transport.agreement(context)!!.token
    say(UnifiedPush.REGISTRATION_FAILED, first) { putExtra(UnifiedPush.REASON, UnifiedPush.ACTION_REQUIRED) }
    assertEquals("Coco Cloud isn't set up yet. Open it.", transport.status.value.text)
    transport.start(context)
    val second = transport.agreement(context)!!.token
    assertNotEquals(first, second)
    say(UnifiedPush.REGISTRATION_FAILED, second) { putExtra(UnifiedPush.REASON, UnifiedPush.ACTION_REQUIRED) }
    // The person has set it up meanwhile.
    say(UnifiedPush.NEW_ENDPOINT, second) { putExtra(UnifiedPush.ENDPOINT, "https://push.example.org/p/2") }
    assertTrue(transport.status.value.ok)
    assertTrue(registration()!!.token!!.contains("/p/2"))
  }

  @Test fun aDistributorThatIsGone_isNoWayToReachThePhone() {
    install("com.cocoparrot.cloud")
    transport.start(context)
    say(UnifiedPush.NEW_ENDPOINT, transport.agreement(context)!!.token) { putExtra(UnifiedPush.ENDPOINT, "https://push.example.org/p/3") }
    shadowOf(context.packageManager).clearIntentFilterForReceiver(ComponentName("com.cocoparrot.cloud", "com.cocoparrot.cloud.Receiver"))
    assertNull(registration())
    assertFalse(transport.status.value.ok)
  }
}
