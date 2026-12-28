package app.coco.core.onboarding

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
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.coco.core.cloud.AiPart
import app.coco.core.ui.CocoTheme

// The features that several apps have, introduced the same way in all of them.

/** [what] is translated: "Texts". [more]: what else the app does with it. */
fun translationFeature(what: String, more: String = "") = Feature(
  "Read it in your language", "$what in another language are translated where they stand.$more", AiPart.Text,
) { FromTo("Կտեսնվե՞նք վաղը ժամը հինգին", Icons.Outlined.Translate, "Shall we meet tomorrow at five?") }

/** Search by what is meant. [asked] and [found] are an example in the app's own things; [text] says what it searches. */
fun aiSearchFeature(text: String, asked: String, found: String) = Feature("Search with AI", text, AiPart.Text) { FromTo(asked, Icons.Outlined.AutoAwesome, found) }

/** A demo for a [Feature]: something goes in, something better comes out. */
@Composable
fun FromTo(from: String, icon: ImageVector, to: String) {
  val shape = RoundedCornerShape(18.dp)
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(from, Modifier.background(CocoTheme.colors.quiet, shape).padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
      Text(to, Modifier.background(MaterialTheme.colorScheme.primaryContainer, shape).padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyMedium)
    }
  }
}
