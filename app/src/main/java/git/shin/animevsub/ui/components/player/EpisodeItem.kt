package git.shin.animevsub.ui.components.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import git.shin.animevsub.data.model.ChapterInfo
import git.shin.animevsub.data.model.WatchProgress
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.AccentTeal
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.LocalHistoryColor
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun EpisodeItem(
  chap: ChapterInfo,
  isSelected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  isLarge: Boolean = false,
  progress: WatchProgress? = null,
  isLocalProgress: Boolean = false
) {
  val shape = RoundedCornerShape(if (isLarge) 10.dp else 8.dp)
  Box(
    modifier = modifier
      .height(if (isLarge) 44.dp else 36.dp)
      .widthIn(min = if (isLarge) 0.dp else 45.dp)
      .tvFocusScale(scale = 1.04f)
      .clip(shape)
      .border(
        width = 1.dp,
        color = if (isSelected) AccentMain else CardBorder,
        shape = shape
      )
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center
  ) {
    Text(
      text = chap.name,
      modifier = Modifier.padding(horizontal = if (isLarge) 6.dp else 12.dp),
      color = if (isSelected) AccentMain else TextPrimary,
      style = if (isLarge) {
        MaterialTheme.typography.labelLarge
      } else {
        MaterialTheme.typography.labelMedium
      },
      fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )

    if (progress != null && progress.dur > 0) {
      val percent = (progress.cur.toFloat() / progress.dur.toFloat()).coerceIn(0f, 1f)
      Box(
        modifier = Modifier
          .matchParentSize()
          .padding(start = 2.dp, end = 2.dp, bottom = 1.dp),
        contentAlignment = Alignment.BottomStart
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(1.dp))
            .background(Color.White.copy(alpha = 0.12f))
        )
        Box(
          modifier = Modifier
            .fillMaxWidth(percent)
            .height(2.dp)
            .clip(RoundedCornerShape(1.dp))
            .background(
              when {
                isLocalProgress -> LocalHistoryColor
                isSelected -> AccentMain
                else -> AccentTeal
              }
            )
        )
      }
    }
  }
}
