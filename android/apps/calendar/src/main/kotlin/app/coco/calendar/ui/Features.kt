package app.coco.calendar.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.onboarding.Feature

// What the calendar can do once there is a server: introduced where it would be used (core:onboarding rememberFeature).

val OtherCalendars = Feature(
  "Google and Outlook calendars, here too",
  "Events of the accounts you connected in Coco Mail stand next to your own, and can remind you like them.",
) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Sample("#3f51b5", "Dinner with Sam", "Your calendar")
    Sample("#0b8043", "Team meeting", "Google")
    Sample("#f4511e", "Dentist", "Outlook")
  }
}

@Composable
private fun Sample(color: String, title: String, from: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
  ColorDot(color)
  Column(Modifier.weight(1f)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Text(from, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
