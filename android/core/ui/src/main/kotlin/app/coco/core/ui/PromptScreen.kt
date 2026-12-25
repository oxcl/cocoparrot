package app.coco.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap

/** The app's launcher icon, rounded (adaptive icons can't be drawn with painterResource). */
@Composable
fun AppIcon(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  // Without an icon (a simulator that can't look it up) the screen is simply drawn without it.
  val painter = remember {
    runCatching { BitmapPainter(context.packageManager.getApplicationIcon(context.packageName).toBitmap(256, 256).asImageBitmap()) }.getOrNull()
  }
  if (painter != null) Image(painter, contentDescription = null, modifier = modifier.clip(RoundedCornerShape(24.dp)))
}

/**
 * Full-screen "icon, title, explanation, buttons": onboarding steps such as permissions. The app's icon and name are
 * at the top, the buttons at the bottom within the thumb's reach, as wide as the screen; a long explanation scrolls.
 */
@Composable
fun PromptScreen(title: String, text: String, buttons: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    BrandName(Modifier.fillMaxWidth())
    BoxWithConstraints(Modifier.weight(1f)) {
      Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        AppIcon(Modifier.size(112.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally, content = buttons)
  }
}
