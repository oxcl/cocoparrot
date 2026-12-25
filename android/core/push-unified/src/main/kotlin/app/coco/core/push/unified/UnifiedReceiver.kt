package app.coco.core.push.unified

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Binder
import app.coco.core.push.CocoPush
import java.util.concurrent.Executors

/** What the app that receives for this one sends. Application.onCreate has set up [CocoPush] by now. */
class UnifiedReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val transport = CocoPush.transport("unified") as? UnifiedTransport ?: return
    val pending = goAsync()
    work.execute {
      try {
        transport.received(context.applicationContext, intent)
      } finally {
        pending?.finish()
      }
    }
  }

  private companion object {
    /** One at a time, in the order they came. */
    val work = Executors.newSingleThreadExecutor()
  }
}

/** See the manifest. */
class RaiseService : Service() {
  override fun onBind(intent: Intent?) = Binder()
}
