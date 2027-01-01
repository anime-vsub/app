package git.shin.animevsub.ui.components.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import git.shin.animevsub.R
import git.shin.animevsub.ui.components.holiday.HolidayIconDisc
import git.shin.animevsub.ui.theme.AccentGold
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.AccentTeal
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.ChristmasGold
import git.shin.animevsub.ui.theme.ChristmasGreen
import git.shin.animevsub.ui.theme.ChristmasRed
import git.shin.animevsub.ui.theme.DarkCard
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.theme.HolidayTheme
import git.shin.animevsub.ui.theme.LunarGold
import git.shin.animevsub.ui.theme.LunarJade
import git.shin.animevsub.ui.theme.LunarPeach
import git.shin.animevsub.ui.theme.NewYearCyan
import git.shin.animevsub.ui.theme.NewYearGold
import git.shin.animevsub.ui.theme.NewYearPink
import git.shin.animevsub.ui.theme.currentHolidayTheme
import git.shin.animevsub.ui.theme.isHolidayThemeActive
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun QuickLinksRow(
  onCatalogClick: () -> Unit,
  onScheduleClick: () -> Unit,
  onRankingsClick: () -> Unit
) {
  val theme = currentHolidayTheme()
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    QuickLinkItem(
      label = stringResource(R.string.catalog),
      icon = painterResource(id = R.drawable.icon_tool_alp),
      onClick = onCatalogClick,
      tint = when (theme) {
        HolidayTheme.CHRISTMAS -> ChristmasGold
        HolidayTheme.NEW_YEAR -> NewYearGold
        HolidayTheme.LUNAR_NEW_YEAR -> LunarGold
        HolidayTheme.NONE -> AccentMain
      },
      modifier = Modifier
        .weight(1f)
        .tvFocusScale()
    )
    QuickLinkItem(
      label = stringResource(R.string.schedule),
      icon = painterResource(id = R.drawable.icon_tool_calc),
      onClick = onScheduleClick,
      tint = when (theme) {
        HolidayTheme.CHRISTMAS -> ChristmasGreen
        HolidayTheme.NEW_YEAR -> NewYearCyan
        HolidayTheme.LUNAR_NEW_YEAR -> LunarJade
        HolidayTheme.NONE -> AccentTeal
      },
      modifier = Modifier
        .weight(1f)
        .tvFocusScale()
    )
    QuickLinkItem(
      label = stringResource(R.string.rankings),
      icon = painterResource(id = R.drawable.icon_tool_rank),
      onClick = onRankingsClick,
      tint = when (theme) {
        HolidayTheme.CHRISTMAS -> ChristmasRed
        HolidayTheme.NEW_YEAR -> NewYearPink
        HolidayTheme.LUNAR_NEW_YEAR -> LunarPeach
        HolidayTheme.NONE -> AccentGold
      },
      modifier = Modifier
        .weight(1f)
        .tvFocusScale()
    )
  }
}

@Composable
private fun QuickLinkItem(
  label: String,
  icon: Painter,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  tint: Color
) {
  val shape = RoundedCornerShape(16.dp)
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
    modifier = modifier
      .clip(shape)
      .background(DarkCard)
      .border(1.dp, CardBorder, shape)
      .clickable(onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 12.dp)
  ) {
    if (isHolidayThemeActive()) {
      HolidayIconDisc(
        painter = icon,
        contentDescription = label,
        onClick = onClick,
        size = 46.dp,
        tint = tint
      )
    } else {
      Box(
        modifier = Modifier
          .size(42.dp)
          .clip(CircleShape)
          .background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
      ) {
        Image(
          painter = icon,
          contentDescription = label,
          colorFilter = ColorFilter.tint(tint),
          modifier = Modifier.size(22.dp)
        )
      }
    }
    Spacer(modifier = Modifier.height(8.dp))
    Text(
      text = label,
      color = TextPrimary,
      style = MaterialTheme.typography.labelMedium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center
    )
  }
}
