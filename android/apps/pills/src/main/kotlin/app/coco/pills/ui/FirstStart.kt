package app.coco.pills.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.coco.core.onboarding.ForReminders
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.ui.CocoCard
import app.coco.pills.PillsBrand
import app.coco.pills.core.State

/** What the choice of notifications is about here, at the first start and on the account's page. */
private const val NOTIFICATIONS_ABOUT = "Coco Cloud rings your pill reminders on this phone whichever you choose. This only brings what you " +
  "changed on your other devices and the web, so a dose you answered there stops ringing here."

/** What Coco Pills says and asks at its first start. Coco Cloud does the ringing. */
val PillsOnboarding = Onboarding(
  appName = PillsBrand.appName,
  slides = listOf(
    Slide("Every pill at its time", "Add what you take and when: every day, every few weeks or every few hours. Today shows what is next.") { SampleDay(it) },
    Slide("Rings until you answer", "Or one quiet notification: you choose for each pill. Coco Cloud does the ringing, so have it on this phone too.") {
      SlidePicture(Icons.Outlined.Alarm, listOf(Icons.Outlined.Check, Icons.Outlined.Snooze, Icons.Outlined.Notifications), it)
    },
    Slide("Always enough at home", "It counts what is left and tells you when to buy more. The history shows what you took.") {
      SlidePicture(Icons.Outlined.Inventory2, listOf(Icons.Outlined.ShoppingCart, Icons.Outlined.History, Icons.Outlined.TaskAlt), it)
    },
  ),
  permissions = listOf(ForReminders),
  syncs = "your pills",
  notifications = NOTIFICATIONS_ABOUT,
)

/** A made-up day, in the rows of the Today tab, that come in one after the other. */
@Composable
private fun SampleDay(shown: Boolean) = Column(Modifier.clearAndSetSemantics {}.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
  SampleDose(shown, 0, "#f2b705", "☀️", "Vitamin D", "1000 IU", "1 capsule") { StatusPill(State.TAKEN) }
  SampleDose(shown, 1, "#c0392b", "🩸", "Iron", "14 mg", "1 tablet") { SampleTime("13:00") }
  SampleDose(shown, 2, "#5b6abf", "🌙", "Magnesium", "375 mg", "2 tablets") { SampleTime("22:00") }
}

@Composable
private fun SampleTime(time: String) = Text(time, style = MaterialTheme.typography.titleMedium)

@Composable
private fun SampleDose(shown: Boolean, place: Int, color: String, icon: String, name: String, strength: String, dose: String, end: @Composable () -> Unit) {
  val still = remember { !ValueAnimator.areAnimatorsEnabled() }
  val here by animateFloatAsState(if (shown || still) 1f else 0f, tween(450, delayMillis = place * 160), label = "dose")
  CocoCard(Modifier.graphicsLayer { alpha = here; translationY = (1 - here) * 32.dp.toPx() }) {
    PillRow(pillName(name, strength), listOf(dose), start = { PillBadge(color, icon) }, end = end)
  }
}
