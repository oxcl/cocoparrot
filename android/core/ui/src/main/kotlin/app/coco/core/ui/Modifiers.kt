package app.coco.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed

/** A click without the ripple (dim backgrounds, banners). */
fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = composed {
  clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}
