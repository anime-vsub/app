package git.shin.animevsub.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
// ---------------------------------------------------------------------------
// Palette state
//
// The rest of the app references these colors by name (AccentMain, DarkSurface…)
// all over the place, so instead of threading a new theme object through ~30
// screens we expose them as getters backed by a snapshot state. Compose reads
// that state while composing, so flipping it recomposes every screen that uses
// the palette — that is how holiday themes recolor the whole app.
// ---------------------------------------------------------------------------

private val activeHolidayTheme = mutableStateOf(HolidayTheme.NONE)

internal fun setHolidayTheme(theme: HolidayTheme) {
  // Guarded so a recomposition that reads the palette cannot loop forever.
  if (activeHolidayTheme.value != theme) {
    activeHolidayTheme.value = theme
  }
}

/** Currently applied holiday theme (safe to read during composition). */
fun currentHolidayTheme(): HolidayTheme = activeHolidayTheme.value

fun isHolidayThemeActive(): Boolean = activeHolidayTheme.value != HolidayTheme.NONE

/** Whether the Christmas theme is currently applied. */
fun isChristmasThemeActive(): Boolean = activeHolidayTheme.value == HolidayTheme.CHRISTMAS

fun isNewYearThemeActive(): Boolean = activeHolidayTheme.value == HolidayTheme.NEW_YEAR

fun isLunarNewYearThemeActive(): Boolean = activeHolidayTheme.value == HolidayTheme.LUNAR_NEW_YEAR

private fun palette(base: Color, christmas: Color, newYear: Color, lunarNewYear: Color): Color = when (activeHolidayTheme.value) {
  HolidayTheme.NONE -> base
  HolidayTheme.CHRISTMAS -> christmas
  HolidayTheme.NEW_YEAR -> newYear
  HolidayTheme.LUNAR_NEW_YEAR -> lunarNewYear
}

// Theme Colors
val DarkBackground: Color get() = palette(Color(0xFF0F172A), Color(0xFF130F1E), Color(0xFF0B1026), Color(0xFF1E0A0C))
val DarkSurface: Color get() = palette(Color(0xFF162033), Color(0xFF1A1428), Color(0xFF121B38), Color(0xFF2A0E12))
val DarkCard: Color get() = palette(Color(0xFF1C2940), Color(0xFF211936), Color(0xFF19264A), Color(0xFF351419))
val AccentMain: Color get() = palette(Color(0xFF8B85FF), ChristmasRose, NewYearGold, LunarRed)
val AccentMainLight: Color get() = palette(Color(0xFFB4B0FF), Color(0xFFF591C1), Color(0xFFFFE7A8), Color(0xFFFF9A8B))
val AccentTeal: Color get() = palette(Color(0xFF5ED7C0), ChristmasGreen, NewYearCyan, LunarJade)
val AccentGold: Color get() = palette(Color(0xFFFFC857), ChristmasGold, NewYearGold, LunarGold)
val TextPrimary: Color get() = palette(Color(0xFFFFFFFF), Color(0xFFFFF5FA), Color(0xFFF7F9FF), Color(0xFFFFF6E9))
val TextSecondary: Color get() = palette(Color(0xFFC2C8D6), Color(0xFFDDCCE2), Color(0xFFC5D1EC), Color(0xFFE7C9B8))
val TextGrey: Color get() = palette(Color(0xFF8E98AE), Color(0xFFA896B8), Color(0xFF8E9CBF), Color(0xFFB39382))
val ErrorColor: Color get() = palette(Color(0xFFCF6679), Color(0xFFFF8A9E), Color(0xFFFF8A9E), Color(0xFFFF8A80))
val GithubBlue: Color get() = palette(Color(0xFF58A6FF), Color(0xFF8FD6B4), Color(0xFF8FD6FF), Color(0xFFD9A441))

/** Hairline used to give cards a crisp edge on the dark canvas. */
val CardBorder: Color
  get() = palette(Color(0xFF2C3A55), Color(0x38FFC94D), Color(0x40FFD166), Color(0x45FFC857))

/** Soft accent wash behind selected navigation items and icon discs. */
val AccentContainer: Color
  get() = palette(Color(0x298B85FF), Color(0x33EB67A7), Color(0x33FFD166), Color(0x33E5484D))

// Season-neutral colors (same in every palette)
val StarColor = Color(0xFFFFD700)
val SuccessColor = Color(0xFF4CAF50)
val MainColor = Color(0xFF00D639)

// Progress color for local-only history (sync disabled while logged in)
val LocalHistoryColor = Color(0xFFFF2D95)

// Christmas accents — pastel pink + teal + warm gold, following the
// "Christmas App (3D)" reference: rose is the primary action colour, teal is
// the tree, gold is only a highlight, and the festive cards themselves are
// light lavender/blush so the 3D artwork keeps its volume.
val ChristmasRose = Color(0xFFEB67A7)
val ChristmasRoseDeep = Color(0xFFD6488C)

/** Legacy name kept for the many call sites that use it as the CTA colour. */
val ChristmasRed = ChristmasRose
val ChristmasGreen = Color(0xFF37A98F)
val ChristmasGold = Color(0xFFFFC94D)
val ChristmasDeepPlum = Color(0xFF130F1E)

// Light surfaces for festive cards placed on the dark app background.
val ChristmasBlush = Color(0xFFF8DDF5)
val ChristmasMist = Color(0xFFEFF2FF)
val ChristmasCream = Color(0xFFFFF4FA)
val ChristmasInk = Color(0xFF1C1431)
val ChristmasInkSoft = Color(0xFF6F6685)
val ChristmasNavy = Color(0xFF102783)

// New Year (Tết Dương lịch) — midnight blue, fireworks gold, cyan and pink.
val NewYearGold = Color(0xFFFFD166)
val NewYearGoldDeep = Color(0xFFD49A2A)
val NewYearCyan = Color(0xFF7BE3F6)
val NewYearPink = Color(0xFFFF8FB3)
val NewYearSilver = Color(0xFFE8EEFF)
val NewYearMidnight = Color(0xFF0B1026)
val NewYearInk = Color(0xFF2B2108)

// Lunar New Year (Tết Âm lịch) — lacquer red, gold, jade and apricot blossom.
val LunarRed = Color(0xFFE5484D)
val LunarRedDeep = Color(0xFFB71C2B)
val LunarGold = Color(0xFFFFC857)
val LunarJade = Color(0xFF4FC08D)
val LunarCream = Color(0xFFFFF3DE)
val LunarInk = Color(0xFF3A160B)
val LunarInkSoft = Color(0xFF7A4A3A)
val LunarPeach = Color(0xFFFFB3C1)

/** Primary accent for the active holiday theme (base palette when none). */
val HolidayAccent: Color get() = AccentMain

/** Warm gold highlight used for stars, badges and titles during holidays. */
val HolidayGoldAccent: Color
  get() = when (activeHolidayTheme.value) {
    HolidayTheme.NONE -> AccentGold
    HolidayTheme.CHRISTMAS -> ChristmasGold
    HolidayTheme.NEW_YEAR -> NewYearGold
    HolidayTheme.LUNAR_NEW_YEAR -> LunarGold
  }

/** Deeper shade of [HolidayAccent] for gradients and shadows. */
val HolidayAccentDeep: Color
  get() = when (activeHolidayTheme.value) {
    HolidayTheme.NONE -> Color(0xFF6F68E8)
    HolidayTheme.CHRISTMAS -> ChristmasRoseDeep
    HolidayTheme.NEW_YEAR -> NewYearGoldDeep
    HolidayTheme.LUNAR_NEW_YEAR -> LunarRedDeep
  }

/** Content color that stays readable on top of [HolidayAccent]. */
val HolidayOnAccent: Color
  get() = when (activeHolidayTheme.value) {
    HolidayTheme.NEW_YEAR -> NewYearInk
    else -> Color.White
  }

/**
 * Hairline used to outline cards and chips while the Christmas theme is on:
 * a soft rose stroke reads as gift-wrap ribbon instead of a generic divider.
 */
val ChristmasHairline: Color
  get() = if (activeHolidayTheme.value == HolidayTheme.CHRISTMAS) {
    ChristmasRose.copy(alpha = 0.28f)
  } else {
    Color.Transparent
  }

/** Rose → gold → teal ribbon brush reused by headers, dividers and badges. */
fun christmasRibbonBrush(): Brush = Brush.horizontalGradient(
  listOf(ChristmasRose, ChristmasGold, ChristmasGreen, ChristmasRose)
)

/** Vertical scrim used behind text placed over festive artwork. */
fun christmasPineScrim(alpha: Float = 0.92f): Brush = Brush.verticalGradient(
  listOf(
    ChristmasDeepPlum.copy(alpha = alpha * 0.15f),
    ChristmasDeepPlum.copy(alpha = alpha * 0.75f),
    ChristmasDeepPlum.copy(alpha = alpha)
  )
)

/**
 * Background of every festive card: the pale blush-to-lavender wash of the
 * reference design. Light cards are what make the full-colour 3D artwork read
 * as a scene rather than as stickers lost on a dark surface.
 */
fun christmasCardBrush(): Brush = Brush.linearGradient(
  listOf(ChristmasCream, ChristmasMist, ChristmasBlush.copy(alpha = 0.85f))
)

private fun darkScheme(theme: HolidayTheme) = when (theme) {
  HolidayTheme.CHRISTMAS -> darkColorScheme(
    primary = ChristmasRose,
    onPrimary = ChristmasInk,
    primaryContainer = ChristmasGreen,
    secondary = ChristmasGold,
    onSecondary = Color(0xFF3B2400),
    background = Color(0xFF130F1E),
    onBackground = Color(0xFFFFF5FA),
    surface = Color(0xFF1A1428),
    onSurface = Color(0xFFFFF5FA),
    surfaceVariant = Color(0xFF211936),
    onSurfaceVariant = Color(0xFFDDCCE2),
    error = Color(0xFFFF8A9E),
    onError = Color.White,
    outline = Color(0xFF4A3560)
  )
  HolidayTheme.NEW_YEAR -> darkColorScheme(
    primary = NewYearGold,
    onPrimary = NewYearInk,
    primaryContainer = NewYearCyan,
    secondary = NewYearCyan,
    onSecondary = NewYearInk,
    background = Color(0xFF0B1026),
    onBackground = Color(0xFFF7F9FF),
    surface = Color(0xFF121B38),
    onSurface = Color(0xFFF7F9FF),
    surfaceVariant = Color(0xFF19264A),
    onSurfaceVariant = Color(0xFFC5D1EC),
    error = Color(0xFFFF8A9E),
    onError = Color.White,
    outline = Color(0xFF2F3E68)
  )
  HolidayTheme.LUNAR_NEW_YEAR -> darkColorScheme(
    primary = LunarRed,
    onPrimary = Color.White,
    primaryContainer = LunarGold,
    secondary = LunarGold,
    onSecondary = LunarInk,
    background = Color(0xFF1E0A0C),
    onBackground = Color(0xFFFFF6E9),
    surface = Color(0xFF2A0E12),
    onSurface = Color(0xFFFFF6E9),
    surfaceVariant = Color(0xFF351419),
    onSurfaceVariant = Color(0xFFE7C9B8),
    error = Color(0xFFFF8A80),
    onError = Color.White,
    outline = Color(0xFF5A2A2E)
  )
  HolidayTheme.NONE -> darkColorScheme(
    primary = Color(0xFF8B85FF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB4B0FF),
    secondary = Color(0xFF5ED7C0),
    onSecondary = Color(0xFF06231D),
    background = Color(0xFF0F172A),
    onBackground = Color.White,
    surface = Color(0xFF162033),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1C2940),
    onSurfaceVariant = Color(0xFFC2C8D6),
    error = Color(0xFFCF6679),
    onError = Color.White,
    outline = Color(0xFF2C3A55)
  )
}

// One shared type scale so headings, metadata and controls stay in step.
private val AppTypography = Typography(
  headlineLarge = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Bold,
    fontSize = 30.sp,
    lineHeight = 36.sp,
    letterSpacing = (-0.4).sp
  ),
  headlineMedium = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Bold,
    fontSize = 26.sp,
    lineHeight = 32.sp,
    letterSpacing = (-0.3).sp
  ),
  headlineSmall = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 22.sp,
    lineHeight = 28.sp,
    letterSpacing = (-0.2).sp
  ),
  titleLarge = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 20.sp,
    lineHeight = 26.sp,
    letterSpacing = (-0.1).sp
  ),
  titleMedium = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 16.sp,
    lineHeight = 22.sp
  ),
  titleSmall = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 14.sp,
    lineHeight = 20.sp
  ),
  bodyLarge = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 24.sp
  ),
  bodyMedium = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Normal,
    fontSize = 14.sp,
    lineHeight = 20.sp
  ),
  bodySmall = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Normal,
    fontSize = 12.sp,
    lineHeight = 16.sp
  ),
  labelLarge = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 14.sp,
    lineHeight = 20.sp
  ),
  labelMedium = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
    lineHeight = 16.sp
  ),
  labelSmall = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Medium,
    fontSize = 11.sp,
    lineHeight = 14.sp,
    letterSpacing = 0.2.sp
  )
)

private val AppShapes = Shapes(
  extraSmall = RoundedCornerShape(6.dp),
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(14.dp),
  large = RoundedCornerShape(20.dp),
  extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun AnimeVsubTheme(
  dynamicColor: Boolean = false,
  holidayTheme: HolidayTheme = HolidayTheme.NONE,
  content: @Composable () -> Unit
) {
  val context = LocalContext.current

  // Apply the palette before composing the content so every screen sees it.
  setHolidayTheme(holidayTheme)

  val colorScheme = when {
    holidayTheme != HolidayTheme.NONE -> darkScheme(holidayTheme)
    dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
      dynamicDarkColorScheme(context)
    }
    else -> darkScheme(HolidayTheme.NONE)
  }

  MaterialTheme(
    colorScheme = colorScheme,
    typography = AppTypography,
    shapes = AppShapes,
    content = content
  )
}
