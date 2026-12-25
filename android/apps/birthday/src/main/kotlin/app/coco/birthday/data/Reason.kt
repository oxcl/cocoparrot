package app.coco.birthday.data

import java.io.IOException
import java.net.URI

/**
 * Why a call to [serverUrl] failed, in words for a person. A network failure's own words name sockets and ports; a
 * server's answer already says what is wrong.
 */
fun Throwable.reason(serverUrl: String): String =
  if (this is IOException) "Couldn't reach ${runCatching { URI(serverUrl).host }.getOrNull() ?: "the server"}. Check your connection." else message ?: "Something went wrong."
