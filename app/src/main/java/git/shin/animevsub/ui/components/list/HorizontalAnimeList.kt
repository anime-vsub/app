package git.shin.animevsub.ui.components.list

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import git.shin.animevsub.ui.components.anime.AnimePreviewOverlay
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import git.shin.animevsub.R
import git.shin.animevsub.data.model.AnimeCard
import git.shin.animevsub.ui.components.anime.AnimeCardItem
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun HorizontalAnimeList(
  items: List<AnimeCard>,
  onItemClick: (AnimeCard) -> Unit,
  modifier: Modifier = Modifier,
  showTrending: Boolean = false,
  showRating: Boolean = false,
  showTimeline: Boolean = false,
  state: LazyListState = rememberLazyListState()
) {
  val scope = rememberCoroutineScope()
  var preview by remember { mutableStateOf<Pair<AnimeCard, Rect>?>(null) }
  val now = LocalDateTime.now()
  val locale = LocalConfiguration.current.locales[0]

  LazyRow(
    state = state,
    modifier = modifier,
    contentPadding = PaddingValues(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    items(items.size) { index ->
      val anime = items[index]
      val card = @Composable {
        AnimeCardItem(
          anime = anime,
          onClick = { onItemClick(anime) },
          trendingIndex = if (showTrending) index + 1 else null,
          showRating = showRating,
          modifier = Modifier.width(110.dp),
          onLongClick = { preview = anime to it }
        )
      }

      if (showTimeline) {
        val timeRelease = try {
          anime.timeRelease?.let {
            LocalDateTime.ofInstant(
              Instant.ofEpochSecond(it),
              ZoneId.systemDefault()
            )
          }
        } catch (e: Exception) {
          null
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
              .width(110.dp)
              .height(35.dp)
              .clickable { scope.launch { state.animateScrollToItem(index) } }
          ) {
            @Suppress("DEPRECATION")
            val timelineTextStyle = TextStyle(
              platformStyle = PlatformTextStyle(
                includeFontPadding = false
              )
            )

            if (timeRelease != null) {
              val isToday = timeRelease.toLocalDate().isEqual(now.toLocalDate())
              val isTomorrow = timeRelease.toLocalDate().isEqual(now.toLocalDate().plusDays(1))

              if (isToday || isTomorrow) {
                Text(
                  text = timeRelease.format(DateTimeFormatter.ofPattern("HH:mm")),
                  fontSize = 12.sp,
                  color = Color.White,
                  style = timelineTextStyle
                )
                Text(
                  text = stringResource(if (isToday) R.string.today else R.string.tomorrow),
                  fontSize = 10.sp,
                  color = Color.Gray,
                  style = timelineTextStyle
                )
              } else {
                val pattern = if (timeRelease.year == now.year) "MM-dd" else "yyyy-MM-dd"
                Text(
                  text = timeRelease.format(DateTimeFormatter.ofPattern(pattern)),
                  fontSize = 12.sp,
                  color = Color.White,
                  style = timelineTextStyle
                )
                Text(
                  text = timeRelease.format(DateTimeFormatter.ofPattern("EEEE", locale)),
                  fontSize = 10.sp,
                  color = Color.Gray,
                  style = timelineTextStyle
                )
              }
            } else {
              Text(
                text = stringResource(id = R.string.upcoming),
                fontSize = 12.sp,
                color = Color.Gray,
                style = timelineTextStyle,
                modifier = Modifier.padding(top = 8.dp)
              )
            }
          }

          Spacer(modifier = Modifier.height(4.dp))

          Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
              modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(Color.Gray)
            )
          }

          Spacer(modifier = Modifier.height(4.dp))
          card()
        }
      } else {
        card()
      }
    }
  }

  preview?.let { (anime, originRect) ->
    AnimePreviewOverlay(
      anime = anime,
      originRect = originRect,
      onDismiss = { preview = null },
      onOpenDetail = {
        preview = null
        onItemClick(it)
      }
    )
  }
}
