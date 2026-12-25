package app.coco.calendar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.EventMark
import app.coco.calendar.core.Mark
import app.coco.calendar.core.MarkIcon
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.FormDialog
import app.coco.core.ui.PickerField
import app.coco.core.ui.Tone
import app.coco.core.ui.Tones
import app.coco.core.ui.colors

val MarkIcon.image: ImageVector
  get() = when (this) {
    MarkIcon.NONE -> Icons.Outlined.Block
    MarkIcon.MORNING -> Icons.Outlined.WbSunny
    MarkIcon.MIDDLE -> Icons.Outlined.WbTwilight
    MarkIcon.NIGHT -> Icons.Outlined.DarkMode
    MarkIcon.BIRTHDAY -> Icons.Outlined.Cake
    MarkIcon.HOLIDAY -> Icons.Outlined.Flag
    MarkIcon.MEETING -> Icons.Outlined.Groups
    MarkIcon.CALL -> Icons.Outlined.Call
    MarkIcon.INTERVIEW -> Icons.Outlined.RecordVoiceOver
    MarkIcon.WORK -> Icons.Outlined.WorkOutline
    MarkIcon.TRAVEL -> Icons.Outlined.Flight
    MarkIcon.HEALTH -> Icons.Outlined.MedicalServices
    MarkIcon.STUDY -> Icons.Outlined.School
    MarkIcon.MONEY -> Icons.Outlined.Payments
    MarkIcon.FOOD -> Icons.Outlined.Restaurant
    MarkIcon.PARTY -> Icons.Outlined.Celebration
    MarkIcon.SPORT -> Icons.Outlined.FitnessCenter
    MarkIcon.HOME -> Icons.Outlined.Home
    MarkIcon.HEART -> Icons.Outlined.FavoriteBorder
    MarkIcon.FLOWER -> Icons.Outlined.LocalFlorist
    MarkIcon.STAR -> Icons.Outlined.StarBorder
  }

private val MarkIcon.tone: Tone
  get() = when (this) {
    MarkIcon.NONE -> Tones.Neutral
    MarkIcon.MORNING, MarkIcon.STAR, MarkIcon.MONEY -> Tones.Amber
    MarkIcon.MIDDLE, MarkIcon.CALL, MarkIcon.TRAVEL -> Tones.Blue
    MarkIcon.NIGHT, MarkIcon.INTERVIEW, MarkIcon.FLOWER -> Tones.Violet
    MarkIcon.BIRTHDAY, MarkIcon.PARTY -> Tones.Pink
    MarkIcon.HOLIDAY, MarkIcon.SPORT -> Tones.Teal
    MarkIcon.MEETING, MarkIcon.FOOD -> Tones.Orange
    MarkIcon.WORK, MarkIcon.HOME, MarkIcon.STUDY -> Tones.Green
    MarkIcon.HEALTH, MarkIcon.HEART -> Tones.Red
  }

/** The icon alone, in its colour. */
@Composable
fun MarkImage(icon: MarkIcon, size: Dp, modifier: Modifier = Modifier) =
  Icon(icon.image, null, modifier.size(size), tint = if (CocoTheme.colors.dark) icon.tone.dot else icon.tone.text)

/** The icon in a circle: what says it all without a name. */
@Composable
fun MarkCircle(icon: MarkIcon, size: Dp, modifier: Modifier = Modifier) {
  val (fill, ink) = icon.tone.colors()
  Box(modifier.size(size).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
    Icon(icon.image, null, Modifier.size(size * 0.64f), tint = ink)
  }
}

/** How an event called [title] looks in the month, and a dialog to choose it. */
@Composable
fun MarkField(mark: Mark?, title: String, onChange: (MarkIcon, String) -> Unit) {
  var choosing by remember { mutableStateOf(false) }
  PickerField(mark?.spoken ?: MarkIcon.NONE.title, { choosing = true }, label = "In the month", icon = (mark?.icon ?: MarkIcon.NONE).image)
  if (choosing) MarkDialog(mark, title, onDismiss = { choosing = false }) { icon, label ->
    choosing = false
    onChange(icon, label)
  }
}

@Composable
private fun MarkDialog(mark: Mark?, title: String, onDismiss: () -> Unit, onPick: (MarkIcon, String) -> Unit) {
  var icon by remember { mutableStateOf(mark?.icon ?: MarkIcon.NONE) }
  var label by remember { mutableStateOf(mark?.label.orEmpty()) }
  // A name that was typed stays when another icon is tried.
  var typed by remember { mutableStateOf(mark != null && mark.label != Mark.name(mark.icon, title)) }
  FormDialog("In the month", "Save", onConfirm = { onPick(icon, label) }, onDismiss = onDismiss) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      for (choice in MarkIcon.entries) {
        val on = choice == icon
        Box(
          Modifier.size(48.dp).clip(CircleShape).clickable {
            icon = choice
            if (!typed) label = Mark.name(choice, title)
          }.border(2.dp, if (on) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
            .semantics { contentDescription = choice.title; selected = on },
          contentAlignment = Alignment.Center,
        ) { MarkCircle(choice, 36.dp) }
      }
    }
    Text(icon.title, style = MaterialTheme.typography.titleMedium)
    if (icon != MarkIcon.NONE) CocoTextField(
      label, { label = it.take(EventMark.MAX_LABEL); typed = true }, Modifier.fillMaxWidth(), label = { Text("Short name") }, singleLine = true,
      supportingText = { Text("Empty shows only the icon") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
  }
}
