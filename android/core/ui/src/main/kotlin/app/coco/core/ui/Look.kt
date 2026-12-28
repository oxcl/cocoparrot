package app.coco.core.ui

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Light or dark: as the phone is, or always one of them. */
enum class ThemeChoice(val label: String) { Phone("Like the phone"), Light("Light"), Dark("Dark") }

/** How the person wants an app to look. [black]: the dark theme on pure black. [accent]: one of [Accents.choices], null for the app's own. */
@Immutable
data class Look(val theme: ThemeChoice = ThemeChoice.Phone, val black: Boolean = false, val accent: String? = null)

/** The app's [Look], which every [CocoTheme] follows. An app that offers the choice calls [init] in `Application.onCreate`; any other looks as it always did. */
object Looks {
  private val _current = MutableStateFlow(Look())
  val current: StateFlow<Look> = _current.asStateFlow()
  private var kv: KeyValueStore? = null

  fun init(context: Context) = init(SharedPreferencesStore(context, "look"))

  internal fun init(store: KeyValueStore) {
    kv = store
    _current.value = Look(
      ThemeChoice.entries.firstOrNull { it.name == store.getString("theme") } ?: ThemeChoice.Phone,
      store.getBoolean("black") == true,
      store.getString("accent")?.takeIf { it in Accents.choices },
    )
  }

  fun change(context: Context, change: (Look) -> Look) {
    val before = _current.value
    _current.update(change)
    val look = _current.value
    kv?.edit {
      putString("theme", look.theme.name)
      putBoolean("black", look.black)
      putString("accent", look.accent)
    }
    // Android draws the app's window before the app does, in the same light.
    if (Build.VERSION.SDK_INT >= 31 && look.theme != before.theme) context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
      when (look.theme) {
        ThemeChoice.Phone -> UiModeManager.MODE_NIGHT_AUTO
        ThemeChoice.Light -> UiModeManager.MODE_NIGHT_NO
        ThemeChoice.Dark -> UiModeManager.MODE_NIGHT_YES
      },
    )
  }
}

/** Whether [look] is dark on this phone now. */
@Composable
fun isDark(look: Look): Boolean = when (look.theme) {
  ThemeChoice.Phone -> isSystemInDarkTheme()
  ThemeChoice.Light -> false
  ThemeChoice.Dark -> true
}

/** The colours to choose from, as discs, after [own] (the app's usual one, null); the [selected] one has a tick. Ids are those of [Accents.choices]. */
@Composable
fun AccentPicker(selected: String?, own: Accent, ownLabel: String, onSelect: (String?) -> Unit, modifier: Modifier = Modifier) {
  FlowRow(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    AccentDisc(own, ownLabel, selected == null) { onSelect(null) }
    Accents.choices.forEach { (id, accent) -> if (accent != own) AccentDisc(accent, id.replaceFirstChar(Char::uppercase), selected == id) { onSelect(id) } }
  }
}

@Composable
private fun AccentDisc(accent: Accent, name: String, selected: Boolean, onClick: () -> Unit) {
  val color: Color = if (CocoTheme.colors.dark) accent.fill else accent.ink
  Box(
    Modifier.size(48.dp).clip(CircleShape).selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name }
      .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier).padding(6.dp).background(color, CircleShape),
    contentAlignment = Alignment.Center,
  ) { if (selected) Icon(Icons.Outlined.Check, null, tint = if (CocoTheme.colors.dark) DarkNeutrals.page else LightNeutrals.card) }
}
