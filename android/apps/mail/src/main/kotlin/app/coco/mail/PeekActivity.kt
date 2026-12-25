package app.coco.mail

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.coco.core.ai.PushTranslation
import app.coco.core.calendar.Calendar
import app.coco.core.items.CocoItem
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoPeekActivity

/**
 * Mail's Peek (core:ui CocoPeekActivity: header, reply field and action bar are shared): the message body. The
 * snippet from the notification shows at once, then the copy kept on the phone, then the server's. A mail that is
 * always translated is translated here too, like its notification.
 */
class PeekActivity : CocoPeekActivity() {
  override val brand: CocoBrand = MailBrand
  override val maxHeightFraction = 0.62f
  override val calendar: Calendar get() = Mail.settings.calendar.value

  @Composable
  override fun ColumnScope.Body(item: CocoItem) {
    var body by remember(item) { mutableStateOf(readableSnippet(item.snippet)) }
    LaunchedEffect(item) {
      val ref = MailRef.of(item) ?: return@LaunchedEffect
      var original: String? = null
      suspend fun show(m: FullMessage?) {
        val text = m?.let(::peekBody)?.takeIf { it.isNotBlank() && it != original } ?: return
        original = text
        // A translated snippet stays until the whole text is translated, instead of giving way to the original.
        if (!PushTranslation.isTranslated(item)) body = text
        body = translatedPeekBody(m, Mail.api.translate, Mail.translation, item.who) ?: text
      }
      // The copy kept on the phone (core:store) at once, then the server's, which is kept too.
      show(runCatching { Mail.cache.cachedMessage(ref.account, ref.message) }.getOrNull())
      show(runCatching { Mail.cache.message(item.toMailItem()) }.getOrNull())
    }
    SelectionContainer(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
      Text(body, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
    }
  }
}
