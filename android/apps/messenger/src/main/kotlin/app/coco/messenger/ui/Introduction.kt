package app.coco.messenger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePreview
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.IconLine
import app.coco.core.ui.LabelPill
import app.coco.core.ui.SheetRow
import app.coco.core.ui.Tones
import app.coco.messenger.ui.screens.Bubble
import app.coco.messenger.ui.screens.ConversationRow

/** The pages of the first start. Each shows the app itself at work, with invented people. */
val Introduction = listOf(
  Slide("All your texts", "A calm inbox for your SMS.") { Inbox(it) },
  Slide("In your language", "Texts in other languages are translated, and so are your answers.") { InTwoLanguages(it) },
  Slide("Spam stays out", "AI spots scams and advertising, and puts them away without a sound.") { SpamAway(it) },
  Slide("Advanced search", "Precise filters, and AI that looks for you when you ask.") { Finding(it) },
  Slide("On the web too", "Your own web app, with your messages saved in a cloud you own.") { OnTheWeb(it) },
  Slide("On all your devices", "Read and answer on whichever is at hand. They all show the same.") { TwoPhones(it) },
  Slide("Send it later", "Hold the send button and pick a time.") { Later(it) },
)

@Composable
private fun Inbox(shown: Boolean) = SlidePreview(shown) {
  Text("Inbox", Modifier.padding(start = 20.dp, top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineMedium)
  val now = remember { System.currentTimeMillis() }
  Talk("Maya", "You: Can't wait. See you there!", now - 4 * MINUTE, status = "sent", pinned = true)
  Talk("Oliver", "The parcel is with your neighbour", now - 22 * MINUTE, unread = 1)
  Talk("Maya, Nora, Sam", "Nora: Wow, count me in 🎉", now - 41 * MINUTE)
  Talk("City Library", "Your book is ready to collect.", now - 26 * 60 * MINUTE, starred = true)
}

@Composable
private fun Talk(who: String, says: String, date: Long, unread: Int = 0, status: String? = null, pinned: Boolean = false, starred: Boolean = false) =
  ConversationRow(who, says, date, unread, onClick = {}, pinned = pinned, starred = starred, status = status)

/** A chat with [who], as far as it fits a picture. */
@Composable
private fun Chat(who: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier) {
  Text(who, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
  HorizontalDivider(color = CocoTheme.colors.divider)
  Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun InTwoLanguages(shown: Boolean) = SlidePreview(shown) {
  Chat("Ani") {
    Bubble("Կտեսնվե՞նք վաղը ժամը հինգին", 0, fromMe = false, time = "4:31 PM", links = false)
    IconLine(Icons.Outlined.Translate, "Translated from Armenian", Modifier.padding(horizontal = 4.dp))
    Bubble("Shall we meet tomorrow at five?", 0, fromMe = false, time = "4:31 PM", links = false)
    Bubble("Gladly! At the café?", 0, fromMe = true, time = "4:35 PM", sent = "Սիրով։ Սրճարանու՞մ", state = "sent", links = false)
  }
}

/** Also the picture of the feature ([FilteringSpam]). */
@Composable
internal fun SpamInAndOut() {
  val now = remember { System.currentTimeMillis() }
  Talk("Oliver", "I can be there Thursday at 9", now - 3 * MINUTE, unread = 1)
  Talk("City Library", "Your code is 482 913", now - 9 * MINUTE)
  Column(Modifier.padding(12.dp).background(CocoTheme.colors.quiet, CocoTheme.cardShape).padding(vertical = 6.dp).alpha(0.7f)) {
    IconLine(Icons.Outlined.Report, "Spam", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    Talk("+1 555 0117", "You WON! Claim your prize now", now - 12 * MINUTE)
    Talk("+1 555 0142", "Your parcel is on hold, pay the fee", now - 50 * MINUTE)
  }
}

@Composable
private fun SpamAway(shown: Boolean) = SlidePreview(shown) {
  Text("Inbox", Modifier.padding(start = 20.dp, top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineMedium)
  SpamInAndOut()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Finding(shown: Boolean) = SlidePreview(shown) {
  Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Field(Icons.Outlined.Search, "when does the plumber come?")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      LabelPill("From Oliver", tone = Tones.Blue)
      LabelPill("This month", tone = Tones.Green)
      LabelPill("Unread", tone = Tones.Orange)
      LabelPill("With pictures", tone = Tones.Violet)
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer, CocoTheme.cardShape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      IconLine(Icons.Outlined.AutoAwesome, "On Thursday at 9 in the morning.")
      Text("Found in 1 text", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Bubble("I can be there Thursday at 9, if that suits you", 0, fromMe = false, time = "Dec 14", sender = "Oliver", links = false)
  }
}

/** Something typed, in a field of the app's shape. */
@Composable
private fun Field(icon: ImageVector, text: String) = Row(
  Modifier.fillMaxWidth().background(CocoTheme.colors.quiet, CircleShape).padding(horizontal = 16.dp, vertical = 12.dp),
  Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
  Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
  Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun OnTheWeb(shown: Boolean) = SlidePreview(shown, address = "your messages, in your cloud") {
  Row(Modifier.height(IntrinsicSize.Min)) {
    Column(Modifier.width(128.dp).padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      listOf("Maya", "Oliver", "Nora", "Sam", "Lena").forEachIndexed { i, name ->
        Row(
          Modifier.fillMaxWidth().background(if (i == 0) CocoTheme.colors.quiet else Color.Transparent, RoundedCornerShape(10.dp)).padding(8.dp),
          Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
          CocoAvatar(name, size = 26.dp)
          Text(name, style = MaterialTheme.typography.bodyMedium)
        }
      }
    }
    VerticalDivider(color = CocoTheme.colors.divider)
    Chat("Maya", Modifier.weight(1f)) {
      Bubble("Is it the place by the river?", 0, fromMe = false, time = "4:55 PM", links = false)
      Bubble("That's the one 🌊", 0, fromMe = true, time = "4:57 PM", state = "sent", links = false)
    }
  }
}

@Composable
private fun TwoPhones(shown: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
  @Composable
  fun Phone(where: String, modifier: Modifier) = SlidePreview(shown, modifier) {
    IconLine(Icons.Outlined.Smartphone, where, Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp))
    Chat("Nora") {
      Bubble("Dinner on Sunday?", 0, fromMe = false, time = "6:02 PM", links = false)
      Bubble("We'd love to!", 0, fromMe = true, time = "6:04 PM", state = "sent", links = false)
    }
  }
  Phone("Work", Modifier.weight(1f).padding(bottom = 36.dp))
  Phone("Private", Modifier.weight(1f).padding(top = 36.dp))
}

@Composable
private fun Later(shown: Boolean) = SlidePreview(shown) {
  Chat("Ada") {
    Bubble("Happy birthday, Ada! 🎂", 0, fromMe = true, time = "Tomorrow 8:00 AM", state = "scheduled", links = false)
  }
  Column(Modifier.fillMaxWidth().background(CocoTheme.colors.card, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).padding(top = 14.dp, bottom = 6.dp)) {
    Text("Send later", Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium)
    SheetRow(Icons.Outlined.Schedule, "This evening", "6:00 PM") {}
    SheetRow(Icons.Outlined.Schedule, "Tomorrow morning", "8:00 AM") {}
    SheetRow(Icons.Outlined.DateRange, "Pick a date and time") {}
  }
}

private const val MINUTE = 60_000L
