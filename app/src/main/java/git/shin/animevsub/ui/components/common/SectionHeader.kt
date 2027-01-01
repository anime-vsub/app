package git.shin.animevsub.ui.components.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import git.shin.animevsub.R
import git.shin.animevsub.ui.components.christmas.ChristmasSticker
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.ChristmasGold
import git.shin.animevsub.ui.theme.ChristmasRose
import git.shin.animevsub.ui.theme.HolidayGoldAccent
import git.shin.animevsub.ui.theme.HolidayTheme
import git.shin.animevsub.ui.theme.LunarGold
import git.shin.animevsub.ui.theme.LunarRed
import git.shin.animevsub.ui.theme.NewYearCyan
import git.shin.animevsub.ui.theme.NewYearGold
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.theme.currentHolidayTheme

@Composable
fun SectionHeader(
  title: String,
  modifier: Modifier = Modifier,
  onViewAll: (() -> Unit)? = null,
  onAddClick: (() -> Unit)? = null,
  compactArrow: Boolean = false
) {
  val theme = currentHolidayTheme()
  val holiday = theme != HolidayTheme.NONE
  val actionColor = if (holiday) HolidayGoldAccent else AccentMain
  Row(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 12.dp)
      .then(if (onViewAll != null) Modifier.clickable(onClick = onViewAll) else Modifier),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.weight(1f)
    ) {
      when (theme) {
        HolidayTheme.CHRISTMAS -> {
          ChristmasSticker(imageRes = R.drawable.xm_christmas_ornament_bauble, size = 17.dp)
          Spacer(modifier = Modifier.width(8.dp))
          Box(
            modifier = Modifier
              .width(3.dp)
              .height(16.dp)
              .background(
                Brush.verticalGradient(listOf(ChristmasRose, ChristmasGold)),
                RoundedCornerShape(2.dp)
              )
          )
          Spacer(modifier = Modifier.width(8.dp))
        }
        HolidayTheme.NEW_YEAR -> {
          Text(text = "✦", color = NewYearGold, fontSize = 16.sp)
          Spacer(modifier = Modifier.width(8.dp))
          Box(
            modifier = Modifier
              .width(3.dp)
              .height(16.dp)
              .background(
                Brush.verticalGradient(listOf(NewYearGold, NewYearCyan)),
                RoundedCornerShape(2.dp)
              )
          )
          Spacer(modifier = Modifier.width(8.dp))
        }
        HolidayTheme.LUNAR_NEW_YEAR -> {
          Text(text = "🏮", fontSize = 15.sp)
          Spacer(modifier = Modifier.width(8.dp))
          Box(
            modifier = Modifier
              .width(3.dp)
              .height(16.dp)
              .background(
                Brush.verticalGradient(listOf(LunarRed, LunarGold)),
                RoundedCornerShape(2.dp)
              )
          )
          Spacer(modifier = Modifier.width(8.dp))
        }
        HolidayTheme.NONE -> Unit
      }
      Text(
        text = title,
        color = if (holiday) HolidayGoldAccent else TextPrimary,
        style = MaterialTheme.typography.titleLarge.copy(
          fontSize = 18.sp,
          lineHeight = 24.sp
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
    if (onViewAll != null) {
      Spacer(modifier = Modifier.width(8.dp))
      if (!compactArrow) {
        Text(
          text = stringResource(R.string.view_all),
          color = actionColor,
          style = MaterialTheme.typography.labelMedium
        )
        Spacer(modifier = Modifier.width(2.dp))
      }
      Icon(
        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
        contentDescription = if (compactArrow) stringResource(R.string.view_all) else null,
        tint = actionColor,
        modifier = Modifier.size(15.dp)
      )
    }
    if (onAddClick != null) {
      IconButton(
        onClick = onAddClick,
        modifier = Modifier.size(32.dp)
      ) {
        Icon(
          imageVector = Icons.Default.Add,
          contentDescription = stringResource(R.string.create_playlist),
          tint = AccentMain,
          modifier = Modifier.size(20.dp)
        )
      }
    }
  }
}
