package app.coco.jobs.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.cloud.AiPart
import app.coco.core.onboarding.Feature
import app.coco.core.onboarding.FromTo
import app.coco.core.ui.CocoTheme

// What Coco Jobs can do once there is a server, and AI on it: introduced where it would be used (core:onboarding rememberFeature).
// Without any of it the app is a whole job tracker, so none of this comes up by itself.

/** The mark of what Coco does itself. */
val BY_COCO = Icons.Outlined.AutoAwesome

val Preparing = Feature(
  "Let Coco write your application",
  "Coco reads the posting, finds out about the company and writes your resume, cover letter and the answers for the form. You read them and send them yourself. The resume as a PDF needs Cloudflare's paid plan.",
  AiPart.Text,
) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text("Frontend Engineer, Acme", Modifier.background(CocoTheme.colors.quiet, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyMedium)
    for (made in listOf("Your resume for this job, on one page", "A cover letter that fits the form", "Answers to what the form asks")) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Icon(Icons.Outlined.Check, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
      Text(made, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

val AskingCoco = Feature(
  "Ask Coco",
  "Ask anything about your jobs, or have something done with all of them at once. Coco does it and says what it did, and you can undo it.",
  AiPart.Text,
) { FromTo("Skip every job that needs German", BY_COCO, "Skipped 3. For the other two it is only a plus.") }

/** [Feature.ai] is left out: the assistant brings its own. */
val FindingJobs = Feature(
  "New jobs, found for you",
  "Connect an assistant such as Claude or ChatGPT. It looks for jobs that fit what you want and saves them here.",
) { FromTo("Remote IT jobs, or in Berlin", Icons.Outlined.Search, "5 new jobs saved this morning") }
