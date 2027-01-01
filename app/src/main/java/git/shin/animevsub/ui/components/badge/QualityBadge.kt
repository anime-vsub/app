package git.shin.animevsub.ui.components.badge

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.ChristmasRed
import git.shin.animevsub.ui.theme.HolidayTheme
import git.shin.animevsub.ui.theme.LunarRed
import git.shin.animevsub.ui.theme.LunarRedDeep
import git.shin.animevsub.ui.theme.NewYearGold
import git.shin.animevsub.ui.theme.NewYearGoldDeep
import git.shin.animevsub.ui.theme.NewYearInk
import git.shin.animevsub.ui.theme.currentHolidayTheme

@Composable
fun QualityBadge(
  quality: String,
  modifier: Modifier = Modifier,
  isCarousel: Boolean = false
) {
  val theme = currentHolidayTheme()
  val backgroundModifier = when {
    theme == HolidayTheme.CHRISTMAS -> Modifier.background(
      Brush.horizontalGradient(listOf(ChristmasRed, Color(0xFFB92F2F))),
      RoundedCornerShape(4.dp)
    )
    theme == HolidayTheme.NEW_YEAR -> Modifier.background(
      Brush.horizontalGradient(listOf(NewYearGold, NewYearGoldDeep)),
      RoundedCornerShape(4.dp)
    )
    theme == HolidayTheme.LUNAR_NEW_YEAR -> Modifier.background(
      Brush.horizontalGradient(listOf(LunarRed, LunarRedDeep)),
      RoundedCornerShape(4.dp)
    )
    isCarousel -> Modifier.background(
      AccentMain.copy(alpha = 0.85f),
      RoundedCornerShape(4.dp)
    )
    else -> Modifier.background(
      Brush.horizontalGradient(listOf(Color(0xFF00D639), Color(0xFF00C234))),
      RoundedCornerShape(4.dp)
    )
  }
  val textColor = if (theme == HolidayTheme.NEW_YEAR) NewYearInk else Color.White

  @Suppress("DEPRECATION")
  Text(
    text = quality,
    color = textColor,
    fontSize = 10.sp,
    fontWeight = FontWeight.Bold,
    style = TextStyle(
      platformStyle = PlatformTextStyle(
        includeFontPadding = false
      )
    ),
    modifier = modifier
      .then(backgroundModifier)
      .padding(horizontal = 6.dp, vertical = 2.dp)
  )
}
