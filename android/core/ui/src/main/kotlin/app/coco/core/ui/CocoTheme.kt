package app.coco.core.ui

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * One colour in its strengths: as text on light and on dark, and as what fills a button: [ink] on light, with near-white text,
 * and [fill] on dark, with near-black text. A person's own messages are on [ink] in both.
 */
@Immutable
data class Accent(val light: Color, val dark: Color, val fill: Color, val ink: Color)

/** The accents of the suite. They, the neutrals and the [Tones] are the web's too (packages/web-ui/src/theme.ts); TokensTest compares them. */
object Accents {
  val Orange = Accent(Color(0xFF9A4A08), Color(0xFFE98E54), Color(0xFFE78A4E), Color(0xFFB5561F))
  val Red = Accent(Color(0xFFA83232), Color(0xFFF28B82), Color(0xFFEA6962), Color(0xFFBE463E))
  val Green = Accent(Color(0xFF566020), Color(0xFFA9B665), Color(0xFFA9B665), Color(0xFF66722A))
  val Blue = Accent(Color(0xFF35606A), Color(0xFF7DAEA3), Color(0xFF7DAEA3), Color(0xFF3A766E))

  val all = mapOf("orange" to Orange, "red" to Red, "green" to Green, "blue" to Blue)

  /** What a person can choose from, for an app or a contact, under names that are kept. Only the phone has the ones no app has of its own. */
  val choices = linkedMapOf(
    "red" to Red,
    "orange" to Orange,
    "gold" to Accent(Color(0xFF75570A), Color(0xFFD8A657), Color(0xFFD8A657), Color(0xFF856413)),
    "green" to Green,
    "teal" to Blue,
    "blue" to Accent(Color(0xFF38578F), Color(0xFF92B0E3), Color(0xFF8AA9DE), Color(0xFF46669F)),
    "purple" to Accent(Color(0xFF6B4796), Color(0xFFC3A4E8), Color(0xFFB998E0), Color(0xFF7A55A6)),
    "pink" to Accent(Color(0xFF99315F), Color(0xFFEE9BBD), Color(0xFFE58CB0), Color(0xFFAE4272)),
    "grey" to Accent(Color(0xFF605C54), Color(0xFFC4BEB2), Color(0xFFC4BEB2), Color(0xFF625D54)),
  )
}

/**
 * What makes an app look like itself: its name, a plain line [icon] beside it and one accent. Everything else (the
 * neutrals, tints, type, shapes, components) is shared and derived here (DESIGN.md).
 */
@Immutable
data class CocoBrand(val appName: String, val icon: ImageVector, val accent: Accent) {
  /** The accent for notifications (ARGB). */
  val notificationColor: Int get() = accent.light.toArgb()
}

/** The colours every app shares: soft near-white paper and a calm near-black, a little warm, never pure white or black. */
@Immutable
data class CocoNeutrals(
  /** Behind everything. */
  val page: Color,
  /** What lies on it: cards, fields, menus, dialogs. */
  val card: Color,
  /** One step further: the floating bars, quiet fills, a disabled button. */
  val muted: Color,
  val divider: Color,
  /** The edge of a field or an outlined control. */
  val border: Color,
  val ink: Color,
  /** Secondary text. */
  val inkMuted: Color,
  /** People's pictures: one quiet colour for everyone. */
  val avatar: Color,
  val onAvatar: Color,
  val error: Color,
  val errorTint: Color,
  val onErrorTint: Color,
)

val LightNeutrals = CocoNeutrals(
  page = Color(0xFFFAF8F3),
  card = Color(0xFFFFFEFB),
  muted = Color(0xFFF0EDE5),
  divider = Color(0xFFE9E5DB),
  border = Color(0xFFCFC9BC),
  ink = Color(0xFF26241F),
  inkMuted = Color(0xFF6B665E),
  avatar = Color(0xFFEDE8DD),
  onAvatar = Color(0xFF5A5348),
  error = Color(0xFF9D2B2B),
  errorTint = Color(0xFFF7E3DD),
  onErrorTint = Color(0xFF7C1F1F),
)

val DarkNeutrals = CocoNeutrals(
  page = Color(0xFF1F1E1C),
  card = Color(0xFF2A2926),
  muted = Color(0xFF33312D),
  divider = Color(0xFF32302C),
  border = Color(0xFF57534B),
  ink = Color(0xFFECE9E2),
  inkMuted = Color(0xFFA8A297),
  avatar = Color(0xFF3A3733),
  onAvatar = Color(0xFFD8D3C8),
  error = Color(0xFFF4968E),
  errorTint = Color(0xFF45292A),
  onErrorTint = Color(0xFFFADAD4),
)

/** The dark colours on pure black, for a screen that then uses no light: the one exception to "never pure black", by the person's choice. */
val BlackNeutrals = DarkNeutrals.copy(
  page = Color.Black,
  card = Color(0xFF161514),
  muted = Color(0xFF23211F),
  divider = Color(0xFF262421),
)

internal fun neutrals(dark: Boolean, black: Boolean = false): CocoNeutrals = if (!dark) LightNeutrals else if (black) BlackNeutrals else DarkNeutrals

/** The colours Material has no role for. */
@Immutable
data class CocoColors(
  val dark: Boolean,
  val card: Color,
  /** A heading inside a card, a card that is only a remark. */
  val strip: Color,
  /** The floating bars at the bottom. */
  val bar: Color,
  val divider: Color,
  val avatar: Color,
  val onAvatar: Color,
  /** The accent at full strength: buttons, ticks; [onFill] is the text on it. */
  val fill: Color,
  val onFill: Color,
  /** Quiet fills: the open item of the drawer, a message from the other side. */
  val quiet: Color,
  /** A chat's own messages; [onMine] is the text on it. */
  val mine: Color,
  val onMine: Color,
  val star: Color = Color(0xFFD8A657),
)

private const val MINE_DARK = 0.72f
private val MineInk = Color(0xFFF7F4EC)

/** [share] of [a] in [b], channel by channel as the web does it. */
private fun mix(a: Color, b: Color, share: Float) =
  Color(a.red * share + b.red * (1 - share), a.green * share + b.green * (1 - share), a.blue * share + b.blue * (1 - share))

internal fun colorsOf(brand: CocoBrand, dark: Boolean, black: Boolean = false): CocoColors {
  val n = neutrals(dark, black)
  return CocoColors(
    dark, n.card, lerp(n.card, n.muted, if (dark) 0.5f else 0.2f), if (dark) n.muted else n.card, n.divider, n.avatar, n.onAvatar,
    fill = if (dark) brand.accent.fill else brand.accent.ink, onFill = if (dark) n.page else n.card, quiet = n.muted,
    mine = if (dark) mix(brand.accent.ink, n.page, MINE_DARK) else brand.accent.ink, onMine = if (dark) MineInk else n.card,
  )
}

private val LocalBrand = staticCompositionLocalOf<CocoBrand?> { null }
private val LocalColors = staticCompositionLocalOf<CocoColors> { error("Wrap the screen in CocoTheme(brand)") }

// One variable font file (Inter, OFL: assets/inter-OFL.txt). Scripts it doesn't have (Armenian, Persian…) come from the phone's own fonts.
private val Inter = FontFamily(
  listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
    Font(R.font.inter, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
  },
)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
  // Each text runs in its own direction: a Persian message right to left on an English phone.
  TextStyle(fontFamily = Inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.em, textDirection = TextDirection.Content)

// What a person reads and taps, in Inter; [CocoTypography] sets the large titles.
private val InterTypography = Typography(
  displayLarge = type(48, 56, FontWeight.Bold, -0.02),
  displayMedium = type(40, 48, FontWeight.Bold, -0.02),
  displaySmall = type(34, 42, FontWeight.Bold, -0.02),
  headlineLarge = type(30, 38, FontWeight.Bold, -0.02),
  headlineMedium = type(26, 34, FontWeight.Bold, -0.02),
  headlineSmall = type(23, 30, FontWeight.Bold, -0.015),
  titleLarge = type(20, 26, FontWeight.Bold, -0.015),
  titleMedium = type(16, 22, FontWeight.SemiBold, -0.005),
  titleSmall = type(14, 20, FontWeight.SemiBold),
  bodyLarge = type(16, 23),
  bodyMedium = type(14, 20),
  bodySmall = type(12, 17),
  labelLarge = type(14, 20, FontWeight.SemiBold),
  labelMedium = type(12, 16, FontWeight.Medium),
  labelSmall = type(11, 15, FontWeight.Medium),
)

// The large titles: Newsreader (OFL: assets/newsreader-OFL.txt). It has no other scripts, so what a person wrote stays in Inter.
private val Newsreader = FontFamily(Font(R.font.newsreader, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))))

private fun TextStyle.serif(size: Int, line: Int) = copy(fontFamily = Newsreader, fontWeight = FontWeight.Medium, fontSize = size.sp, lineHeight = line.sp, letterSpacing = (-0.01).em)

/** Shared typography, the same in every app: large titles in a book face, and size and space do more of the work than bold letters. */
val CocoTypography = InterTypography.run {
  copy(
    displayLarge = displayLarge.serif(50, 56),
    displayMedium = displayMedium.serif(42, 48),
    displaySmall = displaySmall.serif(37, 43),
    headlineLarge = headlineLarge.serif(34, 40),
    headlineMedium = headlineMedium.serif(29, 35),
    headlineSmall = headlineSmall.serif(25, 31),
    titleLarge = titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = titleMedium.copy(fontWeight = FontWeight.Medium),
    titleSmall = titleSmall.copy(fontWeight = FontWeight.Medium),
    bodyMedium = bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
    bodySmall = bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
    labelMedium = labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
  )
}

/** Menus, selected items, fields, cards, dialogs; buttons are full pills ([CocoTheme.buttonShape]). Material reads its components' corners from here. */
val CocoShapes = Shapes(
  extraSmall = RoundedCornerShape(12.dp),
  small = RoundedCornerShape(12.dp),
  medium = RoundedCornerShape(18.dp),
  large = RoundedCornerShape(20.dp),
  extraLarge = RoundedCornerShape(26.dp),
)

/** The theme of every Coco screen: [brand]'s accent, or the one the person chose ([Looks]), on the shared colours, type and shapes. */
@Composable
fun CocoTheme(brand: CocoBrand, content: @Composable () -> Unit) {
  val look by Looks.current.collectAsState()
  val dark = isDark(look)
  // The page goes on under the system's buttons, without the white strip Android would lay behind them.
  val window = LocalActivity.current?.window
  if (window != null) SideEffect {
    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    // The system's own signs over the page stay readable when the app isn't as light or dark as the phone.
    if (look.theme != ThemeChoice.Phone) WindowCompat.getInsetsController(window, window.decorView).run {
      isAppearanceLightStatusBars = !dark
      isAppearanceLightNavigationBars = !dark
    }
  }
  val chosen = remember(brand, look.accent) { Accents.choices[look.accent]?.let { brand.copy(accent = it) } ?: brand }
  Colored(chosen, dark, look.black, content)
}

/** A part of an app in a colour of its own: the chat with somebody who has one. Without [accent] it is as everything around it. */
@Composable
fun WithAccent(accent: Accent?, content: @Composable () -> Unit) {
  if (accent == null) return content()
  Colored(CocoTheme.brand.copy(accent = accent), CocoTheme.colors.dark, Looks.current.collectAsState().value.black, content)
}

@Composable
private fun Colored(brand: CocoBrand, dark: Boolean, black: Boolean, content: @Composable () -> Unit) {
  val scheme = remember(brand, dark, black) { cocoColorScheme(brand, dark, black) }
  val colors = remember(brand, dark, black) { colorsOf(brand, dark, black) }
  CompositionLocalProvider(LocalBrand provides brand, LocalColors provides colors) {
    MaterialTheme(
      colorScheme = scheme,
      shapes = CocoShapes,
      typography = CocoTypography,
      content = content,
    )
  }
}

/** Text on a fill of [accent]: the light card's colour, or the dark page's where that would be hard to read. */
fun onAccent(accent: Color): Color = if (contrast(LightNeutrals.card, accent) >= 4.5f) LightNeutrals.card else DarkNeutrals.page

/** How far apart two colours are to the eye (WCAG): 1 the same, 21 black on white; text needs 4.5. */
fun contrast(a: Color, b: Color): Float {
  val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
  return (light + 0.05f) / (dark + 0.05f)
}

/**
 * Every Material role, made from the brand's one accent and the shared neutrals: the accent on buttons and icons
 * (`primary`), a pale tint of it on selected things (`primaryContainer`, `secondaryContainer`), and nothing of Material's own
 * colours, so a plain Material component already looks like Coco.
 */
fun cocoColorScheme(brand: CocoBrand, dark: Boolean, black: Boolean = false): ColorScheme {
  val n = neutrals(dark, black)
  val accent = if (dark) brand.accent.dark else brand.accent.light
  val on = onAccent(accent)
  val tint = lerp(if (dark) n.page else n.card, accent, 0.14f)
  val onTint = lerp(accent, n.ink, 0.35f)
  return (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = accent,
    onPrimary = on,
    primaryContainer = tint,
    onPrimaryContainer = onTint,
    inversePrimary = if (dark) brand.accent.light else brand.accent.dark,
    secondary = accent,
    onSecondary = on,
    secondaryContainer = tint,
    onSecondaryContainer = onTint,
    tertiary = accent,
    onTertiary = on,
    tertiaryContainer = tint,
    onTertiaryContainer = onTint,
    background = n.page,
    onBackground = n.ink,
    surface = n.page,
    onSurface = n.ink,
    surfaceVariant = n.muted,
    onSurfaceVariant = n.inkMuted,
    surfaceTint = n.card,
    inverseSurface = n.ink,
    inverseOnSurface = n.page,
    error = n.error,
    onError = onAccent(n.error),
    errorContainer = n.errorTint,
    onErrorContainer = n.onErrorTint,
    outline = n.border,
    outlineVariant = n.divider,
    surfaceBright = n.card,
    surfaceDim = n.muted,
    surfaceContainerLowest = n.card,
    surfaceContainerLow = n.card,
    surfaceContainer = n.card,
    surfaceContainerHigh = n.card,
    surfaceContainerHighest = n.muted,
  )
}

object CocoTheme {
  val brand: CocoBrand
    @Composable @ReadOnlyComposable get() = LocalBrand.current ?: error("Wrap the screen in CocoTheme(brand)")

  val colors: CocoColors
    @Composable @ReadOnlyComposable get() = LocalColors.current

  /** Cards and other blocks on the page. */
  val cardShape: Shape
    @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.large

  val buttonShape: Shape = CircleShape
}
