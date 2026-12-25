package app.coco.core.push.socket

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeoutOrNull

/** The [PushDialer] on [http] (a CocoHttp client with WebSockets); a refused upgrade is thrown as its ApiException. */
internal fun webSocketDialer(http: HttpClient, url: () -> String) = PushDialer { use ->
  var code: Int? = null
  http.webSocket(url()) {
    use(object : PushWire {
      override suspend fun send(text: String) = outgoing.send(Frame.Text(text))

      override suspend fun receive(): String? {
        while (true) {
          val frame = incoming.receiveCatching().getOrNull() ?: return null
          if (frame is Frame.Text) return frame.readText()
        }
      }
    })
    code = withTimeoutOrNull(2_000) { runCatching { closeReason.await()?.code?.toInt() }.getOrNull() }
  }
  code
}
