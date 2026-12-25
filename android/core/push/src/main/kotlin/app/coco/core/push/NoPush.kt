package app.coco.core.push

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The server sends nothing; the app's own periodic work, if it has any, is all there is. [summary] says what that means in
 * the app, [now] what it does. An app whose periodic work only checks while this is the way in use schedules it in
 * [onStart] and ends it in [onStop].
 */
class NoPush(
  override val summary: String,
  override val title: String = "Check now and then",
  now: String = "Checking about every 15 minutes",
  private val onStart: (Context) -> Unit = {},
  private val onStop: (Context) -> Unit = {},
) : PushTransport {
  override val id = "none"
  override val rank = 0
  override val withoutServer = true
  override val status: StateFlow<PushStatus> = MutableStateFlow(PushStatus(now))

  override suspend fun registration(context: Context) = PushRegistration(id)
  override fun start(context: Context) = onStart(context)
  override fun stop(context: Context) = onStop(context)
}
