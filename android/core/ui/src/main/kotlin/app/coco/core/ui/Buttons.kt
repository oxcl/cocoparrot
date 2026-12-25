package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val ButtonPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
private val CompactPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)

/** The main thing to do on a screen: filled with the accent, optionally with an [icon] before its text. */
@Composable
fun PrimaryButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  icon: ImageVector? = null,
  content: @Composable RowScope.() -> Unit,
) = Button(onClick, modifier.heightIn(min = 46.dp), enabled, shape = MaterialTheme.shapes.small, colors = ButtonDefaults.buttonColors(containerColor = CocoTheme.colors.fill, contentColor = CocoTheme.colors.onFill), contentPadding = ButtonPadding) { IconAndText(icon, content) }

/**
 * Everything else: outlined in the accent. With [danger] (deleting for good) it is filled with a pale red instead, so that it
 * stands out from the others in an app whose accent is red too. [compact] is for an action inside a row of a list.
 */
@Composable
fun SecondaryButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  icon: ImageVector? = null,
  danger: Boolean = false,
  compact: Boolean = false,
  content: @Composable RowScope.() -> Unit,
) {
  val scheme = MaterialTheme.colorScheme
  val color = if (danger) scheme.error else scheme.primary
  OutlinedButton(
    onClick,
    modifier.heightIn(min = if (compact) 36.dp else 46.dp),
    enabled,
    shape = MaterialTheme.shapes.small,
    colors = ButtonDefaults.outlinedButtonColors(containerColor = if (danger) scheme.errorContainer else CocoTheme.colors.card, contentColor = color),
    border = if (danger) null else BorderStroke(1.dp, if (enabled) color else CocoTheme.colors.divider),
    contentPadding = if (compact) CompactPadding else ButtonPadding,
  ) { IconAndText(icon, content) }
}

@Composable
private fun RowScope.IconAndText(icon: ImageVector?, content: @Composable RowScope.() -> Unit) {
  if (icon != null) {
    Icon(icon, null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
  }
  content()
}

/** The floating button over a list that makes a new one: a message, a person, a pill. */
@Composable
fun CocoFab(icon: ImageVector, description: String, onClick: () -> Unit) = AddButton(icon, description, 56.dp, 24.dp, onClick)

@Composable
private fun AddButton(icon: ImageVector, description: String, size: Dp, iconSize: Dp, onClick: () -> Unit) {
  FloatingActionButton(
    onClick,
    Modifier.size(size),
    shape = RoundedCornerShape(size * 0.29f),
    containerColor = CocoTheme.colors.fill,
    contentColor = CocoTheme.colors.onFill,
    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp),
  ) { Icon(icon, description, Modifier.size(iconSize)) }
}
