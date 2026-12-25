package app.coco.core.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/**
 * The "Translation" section of an app's settings, in the spirit of Chrome's: whether to offer translating, the
 * language to translate into, and the standing choices made from the translate bar (always / never for a language,
 * always / never for a contact), each changeable or removable here. [contactName] turns a stored contact key back into
 * something readable.
 */
@Composable
fun TranslationSettingsSection(prefs: TranslationPrefs, contactName: (String) -> String = { it.substringAfter(':') }) {
  val s by prefs.settings.collectAsStateWithLifecycle()
  SettingsSection("Translation") {
    SwitchRow(
      "Offer to translate", s.offer, prefs::setOffer,
      note = "Messages in another language get a bar with a Translate button. Translations are made on Coco's server and kept there.",
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Text("Translate into", Modifier.weight(1f))
      var open by remember { mutableStateOf(false) }
      Box {
        SecondaryButton(onClick = { open = true }) { Text(Languages.name(s.target)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
          (listOf(Languages.device()) + Languages.common).distinct().forEach { code ->
            DropdownMenuItem(text = { Text(Languages.name(code)) }, onClick = { open = false; prefs.setTarget(code) })
          }
        }
      }
    }
    if (s.languages.isEmpty() && s.contacts.isEmpty()) {
      SettingsNote("Choose \"Always translate\" or \"Never translate\" in the menu at the start of the bar and it shows up here.")
    }
    s.languages.toSortedMap().forEach { (lang, rule) ->
      RuleRow(Languages.name(lang), rule, onChange = { prefs.setLanguage(lang, it) })
    }
    s.contacts.toSortedMap().forEach { (key, rule) ->
      RuleRow(contactName(key), rule, onChange = { prefs.setContact(key, it) })
    }
  }
}

@Composable
private fun RuleRow(name: String, rule: Rule, onChange: (Rule?) -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
    Text(name, Modifier.weight(1f))
    var open by remember { mutableStateOf(false) }
    Box {
      TextButton(onClick = { open = true }) { Text(if (rule == Rule.Always) "Always translate" else "Never translate") }
      DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(text = { Text("Always translate") }, onClick = { open = false; onChange(Rule.Always) })
        DropdownMenuItem(text = { Text("Never translate") }, onClick = { open = false; onChange(Rule.Never) })
        DropdownMenuItem(text = { Text("Ask") }, onClick = { open = false; onChange(null) })
      }
    }
  }
}
