package app.coco.messenger.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import app.coco.core.ui.rememberCopy

/** A web or mail address in a text: where it stands, and what opening it opens. */
data class TextLink(val start: Int, val end: Int, val uri: String)

private const val HOST = """(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,24}"""

/** With https:// or www., a mail address, a site's page (site.am/page), or a bare site with one of the usual endings. */
private val LINK = Regex(
  """(?<web>https?://[^\s<>"]+|www\.[^\s<>"]+)|(?<mail>[a-z0-9._%+-]+@$HOST)|""" +
    """(?<![\p{L}\p{N}@._-])(?<bare>$HOST(?::\d+)?/[^\s<>"]*|(?:[a-z0-9-]{2,}\.)+(?:com|net|org|info|app|dev|io|am|ru|ir|me|co|gov|edu)(?![\p{L}\p{N}@_-]|\.[\p{L}\p{N}]))""",
  RegexOption.IGNORE_CASE,
)

fun linksIn(text: String): List<TextLink> = LINK.findAll(text).mapNotNull { m ->
  val found = trimEnd(m.value)
  if (found.substringAfter("://").removePrefix("www.").none { it.isLetterOrDigit() }) return@mapNotNull null
  val uri = when {
    m.groups[2] != null -> "mailto:$found"
    // Android matches the scheme as written: "Https://" would open nothing.
    found.contains("://") && m.groups[1] != null -> found.substringBefore("://").lowercase() + "://" + found.substringAfter("://")
    else -> "https://$found"
  }
  TextLink(m.range.first, m.range.first + found.length, uri)
}.toList()

/** The sentence's own punctuation after a link isn't part of it, nor a bracket that was opened before it. */
private fun trimEnd(link: String): String {
  var s = link
  while (s.isNotEmpty()) {
    val last = s.last()
    val closes = when (last) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null }
    val drop = if (closes != null) s.count { it == last } > s.count { it == closes } else last in ".,;:!?'\"»”’…։՝؟،؛*"
    if (!drop) break
    s = s.dropLast(1)
  }
  return s
}

fun openLink(context: Context, uri: String) {
  try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  } catch (e: ActivityNotFoundException) {
    Toast.makeText(context, "No app on this phone opens that", Toast.LENGTH_LONG).show()
  }
}

/**
 * A message's text with its links: a tap opens one, touching and holding copies it. Touches anywhere else, and all of them
 * while not [active] (messages are being selected), are left to what is around it.
 */
@Composable
fun LinkText(text: String, active: Boolean, modifier: Modifier = Modifier) {
  val ink = LocalContentColor.current
  // On a coloured message a link is as light as the text, and only underlined.
  val linkInk = if (ink == MaterialTheme.colorScheme.onSurface) MaterialTheme.colorScheme.primary else ink
  val links = remember(text) { linksIn(text) }
  if (links.isEmpty()) return Text(text, modifier)
  val context = LocalContext.current
  val copy by rememberUpdatedState(rememberCopy())
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val shown = remember(text, linkInk) {
    buildAnnotatedString {
      append(text)
      links.forEach { addStyle(SpanStyle(color = linkInk, textDecoration = TextDecoration.Underline), it.start, it.end) }
    }
  }
  fun address(link: TextLink) = text.substring(link.start, link.end)
  val touch = if (!active) Modifier else Modifier
    .pointerInput(text) {
      awaitEachGesture {
        val down = awaitFirstDown()
        val link = layout?.let { l -> links.firstOrNull { l.touches(it, down.position) } } ?: return@awaitEachGesture
        down.consume()
        try {
          val up = withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() } ?: return@awaitEachGesture
          up.consume()
          openLink(context, link.uri)
        } catch (_: PointerEventTimeoutCancellationException) {
          copy(address(link))
          waitForUpOrCancellation()?.consume()
        }
      }
    }
    .semantics {
      customActions = links.flatMap {
        listOf(
          CustomAccessibilityAction("Open ${address(it)}") { openLink(context, it.uri); true },
          CustomAccessibilityAction("Copy ${address(it)}") { copy(address(it)); true },
        )
      }
    }
  Text(shown, modifier.then(touch), onTextLayout = { layout = it })
}

private fun TextLayoutResult.touches(link: TextLink, at: Offset): Boolean =
  link.end <= layoutInput.text.length && (link.start until link.end).any { getBoundingBox(it).contains(at) }
