package app.coco.birthday.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.birthday.data.ANNIVERSARY
import app.coco.birthday.data.AppData
import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.DEATH
import app.coco.core.network.CocoJson
import app.coco.core.ui.CocoSnackbarHost
import app.coco.core.ui.IconTile
import app.coco.core.ui.Tones
import app.coco.core.ui.showMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

/** The app's data for the screens, or a test's. */
val LocalData = staticCompositionLocalOf<AppData> { error("No AppData provided") }
val LocalMessages = staticCompositionLocalOf<Messages> { error("No Messages provided") }

/** The line at the bottom that says what was done or what failed. One for the whole app, so it stays when its screen closes. */
class Messages(private val host: SnackbarHostState, private val scope: CoroutineScope) {
  @Composable
  fun Host() = CocoSnackbarHost(host)

  /** Says [message], which may be a [problem], in place of the one before. */
  fun tell(message: String, problem: Boolean = false) {
    scope.launch {
      host.currentSnackbarData?.dismiss()
      host.showMessage(message, problem)
    }
  }
}

@Composable
fun rememberMessages(): Messages {
  val scope = rememberCoroutineScope()
  return remember { Messages(SnackbarHostState(), scope) }
}

/** What a form holds while it is edited: survives turning the phone and the app being killed in the background. */
@Composable
fun <T : Any> rememberDraft(serializer: KSerializer<T>, start: () -> T): MutableState<T> = rememberSaveable(
  stateSaver = Saver(save = { CocoJson.encodeToString(serializer, it) }, restore = { CocoJson.decodeFromString(serializer, it) }),
) { mutableStateOf(start()) }

/** The body of a screen that isn't a form: [content] under each other, scrolling. */
@Composable
fun ScrollingColumn(padding: PaddingValues, content: @Composable ColumnScope.() -> Unit) = Column(
  Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
  verticalArrangement = Arrangement.spacedBy(12.dp),
  content = content,
)

/** What a date is, at a glance. */
@Composable
fun KindTile(kind: String, modifier: Modifier = Modifier) = when (kind) {
  BIRTHDAY -> IconTile(Icons.Outlined.Cake, modifier, Tones.Blue)
  ANNIVERSARY -> IconTile(Icons.Outlined.FavoriteBorder, modifier, Tones.Red)
  DEATH -> IconTile(Icons.Outlined.LocalFlorist, modifier, Tones.Neutral)
  else -> IconTile(Icons.Outlined.CalendarToday, modifier, Tones.Amber)
}
