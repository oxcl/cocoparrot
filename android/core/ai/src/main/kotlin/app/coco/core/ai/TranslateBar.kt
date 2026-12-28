package app.coco.core.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.colors

/**
 * Chrome's translate bar, at the top of a conversation or mail: asks "Translate from
 * Armenian?" with a Translate button, a ⋮ and an X. The ⋮ opens the menu of standing choices (always / never for the language and for the
 * contact, and [onSettings]). While translated it says so and offers Show original, and [onRetranslate], if given, is
 * a rare action in the menu. Nothing is shown when [t] has nothing to offer. [onTranslate] is what its button does, for an app that
 * first introduces translation to who hasn't set up AI (`rememberFeature`, core:onboarding).
 */
@Composable
fun TranslateBar(
  t: Translation,
  what: String,
  contact: String,
  onSettings: () -> Unit,
  modifier: Modifier = Modifier,
  onRetranslate: (() -> Unit)? = null,
  onTranslate: () -> Unit = t::translate,
) {
  val phase = t.phase
  if (phase is TranslationPhase.Idle) return
  Bar(modifier) {
    if (phase is TranslationPhase.Working) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    Text(
      when (phase) {
        is TranslationPhase.Offer -> "Translate from ${Languages.name(phase.lang)}?"
        is TranslationPhase.Working -> "Translating${from(phase.lang)}…"
        is TranslationPhase.Translated -> "Translated${from(phase.lang)}" + if (t.truncated) ". This $what is very long: only its beginning is translated." else ""
        is TranslationPhase.Failed -> "Couldn't translate: ${phase.message}"
        TranslationPhase.Idle -> ""
      },
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f).padding(vertical = 6.dp),
    )
    when (phase) {
      is TranslationPhase.Offer -> PrimaryButton(onClick = onTranslate) { Text("Translate") }
      is TranslationPhase.Translated -> TextButton(onClick = t::showOriginal) { Text("Show original") }
      is TranslationPhase.Failed -> TextButton(onClick = t::retry) { Text("Retry") }
      else -> {}
    }
    var menu by remember { mutableStateOf(false) }
    // The menu opens under its button.
    Box {
      IconButton(onClick = { menu = true }, Modifier.width(40.dp)) { Icon(Icons.Default.MoreVert, "Translation options") }
      DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        val lang = t.sourceLanguage?.let(Languages::name)
        fun item(label: String, onClick: () -> Unit) = @Composable {
          DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onClick() })
        }
        if (lang != null) {
          val rule = t.languageRule()
          item(if (rule == Rule.Always) "Stop always translating $lang" else "Always translate $lang") { t.setLanguageRule(if (rule == Rule.Always) null else Rule.Always) }()
          item(if (rule == Rule.Never) "Stop never translating $lang" else "Never translate $lang") { t.setLanguageRule(if (rule == Rule.Never) null else Rule.Never) }()
        }
        if (t.contactKey != null) {
          val c = t.contactRule()
          item(if (c == Rule.Always) "Stop always translating $contact" else "Always translate $contact") { t.setContactRule(if (c == Rule.Always) null else Rule.Always) }()
          item(if (c == Rule.Never) "Stop never translating $contact" else "Never translate $contact") { t.setContactRule(if (c == Rule.Never) null else Rule.Never) }()
        }
        (t as? ConversationTranslation)?.sendChoice?.let { choice ->
          val into = Languages.name(choice.into ?: t.sourceLanguage ?: return@let)
          item(if (choice.into != null) "Ask before sending in $into" else "Offer to send in $into", t::forgetSendChoice)()
        }
        // A failed retranslation leaves the old one on screen; its button is Retry.
        if (phase is TranslationPhase.Failed && t.answered) item("Show original", t::showOriginal)()
        if (onRetranslate != null && phase is TranslationPhase.Translated && !t.busy) item("Retranslate", onRetranslate)()
        item("Translation settings", onSettings)()
      }
    }
    IconButton(onClick = { t.dismiss() }, Modifier.width(40.dp)) { Icon(Icons.Outlined.Close, "Not now") }
  }
}

/** The bar's question on a phone without a server, which couldn't translate yet: [onTranslate] introduces it. */
@Composable
fun TranslateOffer(lang: String, onTranslate: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) = Bar(modifier) {
  Text("Translate from ${Languages.name(lang)}?", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
  PrimaryButton(onClick = onTranslate) { Text("Translate") }
  IconButton(onClick = onDismiss, Modifier.width(40.dp)) { Icon(Icons.Outlined.Close, "Not now") }
}

@Composable
private fun Bar(modifier: Modifier, content: @Composable RowScope.() -> Unit) =
  Surface(shape = MaterialTheme.shapes.medium, color = CocoTheme.colors.strip, border = BorderStroke(1.dp, CocoTheme.colors.divider), modifier = modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
    Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), content = content)
  }

private fun from(lang: String?) = lang?.let { " from ${Languages.name(it)}" }.orEmpty()
