package app.coco.jobs.data

import android.content.Context
import android.os.Build
import app.coco.core.common.InstallationId
import app.coco.core.push.CocoPush
import app.coco.core.push.PushRegistration
import app.coco.jobs.JobsApp

/**
 * Tells the server about this phone: how it wants to be notified and the session it is signed in with. Done at sign-in,
 * at every start, when the choice or the address changes and once a day in the background, so the session never idles
 * out and the server's copy stays right. The answer says what the server can do.
 */
object Registration {
  private const val KEY_DEVICE = "deviceId"

  suspend fun register(context: Context) {
    val app = JobsApp.of(context)
    // Not chosen yet: the server is asked what it can do, so that only that is offered.
    if (CocoPush.choice.value == null) {
      val none = PushRegistration("none")
      CocoPush.registered(app, none, send(app, none))
    } else CocoPush.sync(app, force = true) { send(app, it) }
  }

  private suspend fun send(app: JobsApp, push: PushRegistration): List<String> {
    val res = app.api.registerDevice(DeviceRequest(InstallationId.of(app), Build.MODEL ?: "Android phone", push))
    app.kv.putString(KEY_DEVICE, res.deviceId)
    return res.pushTransports
  }

  /** The server's id of this phone, once it is registered. */
  fun deviceId(context: Context): String? = kv(context).getString(KEY_DEVICE)

  /** Signing out on purpose: the server stops notifying this phone. */
  suspend fun forget(context: Context) {
    // First: removing the phone ends its connection, which would otherwise look like a session that ended by itself.
    CocoPush.signedOut(context)
    deviceId(context)?.let { id -> runCatching { JobsApp.of(context).api.removeDevice(id) } }
    clear(context)
  }

  fun clear(context: Context) = kv(context).remove(KEY_DEVICE)

  private fun kv(context: Context) = JobsApp.of(context).kv
}
