package app.coco.jobs.data

import java.io.IOException
import kotlinx.coroutines.CancellationException

/** Why something failed, in words for the screen: what the server said, or that it can't be reached. */
fun reason(e: Throwable): String = e.message.takeIf { e !is IOException } ?: "the server can't be reached"

/** Something can't be done any more because it was done or taken back elsewhere meanwhile; the message says it all. */
class Overtaken(message: String) : Exception(message)

/** Runs [block]: null when it worked, else the [reason] it didn't. */
suspend fun failure(block: suspend () -> Unit): String? = try {
  block()
  null
} catch (e: CancellationException) {
  throw e
} catch (e: Exception) {
  reason(e)
}
