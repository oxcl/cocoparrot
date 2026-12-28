package app.coco.messenger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.coco.core.cloud.AiPart
import app.coco.core.onboarding.Feature
import app.coco.core.onboarding.aiSearchFeature
import app.coco.core.onboarding.translationFeature

// What messenger can do once there is a server, and AI on it: introduced where it would be used (core:onboarding rememberFeature).

/** The mark of a line whose SIM is in this phone, and of one that is reached through the server. */
val SIM_HERE = Icons.Outlined.SimCard to "SIM card in this phone"
val SIM_ELSEWHERE = Icons.Outlined.Cloud to "On another phone, through your server"

val Translating = translationFeature("Texts", " What you answer can go out translated too.")

val AiSearching = aiSearchFeature(
  "Ask for a text in your own words. AI looks through all of them and finds what you mean, also in other languages.",
  "When does the plumber come?", "“I can be there Thursday at 9”",
)

val FilteringSpam = Feature("Spam stays out", "Texts from numbers you don't know are checked as they arrive. Scams and advertising go to Spam without a sound.", AiPart.Decide) {
  Column { SpamInAndOut() }
}

val AnotherPhone = Feature("Your other phone's SIM, here too", "Texts to a SIM card in another phone show up on this one, and you can answer them from here.") {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Sim("SIM 1", "This phone", SIM_HERE)
    Sim("SIM 1", "Your other phone", SIM_ELSEWHERE)
  }
}

@Composable
private fun Sim(name: String, where: String, mark: Pair<ImageVector, String>) = Row(verticalAlignment = Alignment.CenterVertically) {
  Column(Modifier.weight(1f)) {
    Text(name, style = MaterialTheme.typography.bodyLarge)
    Text(where, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
  Icon(mark.first, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
