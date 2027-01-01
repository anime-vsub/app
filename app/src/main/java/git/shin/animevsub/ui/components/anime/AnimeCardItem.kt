package git.shin.animevsub.ui.components.anime

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import git.shin.animevsub.R
import git.shin.animevsub.data.model.AnimeCard
import git.shin.animevsub.data.remote.api.AnimeDataSource
import git.shin.animevsub.ui.components.badge.QualityBadge
import git.shin.animevsub.ui.components.holiday.HolidayCardDecoration
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.ChristmasGold
import git.shin.animevsub.ui.theme.DarkBackground
import git.shin.animevsub.ui.theme.StarColor
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.theme.HolidayTheme
import git.shin.animevsub.ui.theme.LunarGold
import git.shin.animevsub.ui.theme.NewYearGold
import git.shin.animevsub.ui.theme.currentHolidayTheme
import git.shin.animevsub.ui.theme.isHolidayThemeActive
import git.shin.animevsub.ui.utils.tvFocusScale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AnimeCardItem(
  anime: AnimeCard,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  showQuality: Boolean = true,
  trendingIndex: Int? = null,
  showRating: Boolean = false,
  onLongClick: (() -> Unit)? = null
) {
  val context = LocalContext.current
  val imageRequest = remember(anime.image) {
    ImageRequest.Builder(context)
      .data(anime.image)
      .apply {
        AnimeDataSource.getHeaders(anime.image ?: "").forEach { (key, value) ->
          addHeader(key, value)
        }
      }
      .crossfade(true)
      .build()
  }

  val hapticFeedback = LocalHapticFeedback.current
  val posterShape = RoundedCornerShape(12.dp)

  Column(
    modifier = modifier
      .tvFocusScale()
      .then(
        if (onLongClick != null) {
          Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = {
              hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
              onLongClick()
            }
          )
        } else {
          Modifier.clickable(onClick = onClick)
        }
      )
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(2f / 3f)
        .clip(posterShape)
        .border(
          width = 1.dp,
          color = when (currentHolidayTheme()) {
            HolidayTheme.CHRISTMAS -> ChristmasGold.copy(alpha = 0.35f)
            HolidayTheme.NEW_YEAR -> NewYearGold.copy(alpha = 0.38f)
            HolidayTheme.LUNAR_NEW_YEAR -> LunarGold.copy(alpha = 0.42f)
            HolidayTheme.NONE -> CardBorder
          },
          shape = posterShape
        )
    ) {
      AsyncImage(
        model = imageRequest,
        contentDescription = anime.name,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
      )

      // Gradient overlay at bottom
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(72.dp)
          .align(Alignment.BottomCenter)
          .background(
            Brush.verticalGradient(
              colorStops = arrayOf(
                0f to Color.Transparent,
                0.55f to Color.Black.copy(alpha = 0.28f),
                1f to Color.Black.copy(alpha = 0.78f)
              )
            )
          )
      )

      // Wreath frame cut from the wreath artwork: a bough along the bottom that
      // curls up both sides. Bitmaps, not drawn needles, so a grid of cards
      // still scrolls smoothly.
      if (isHolidayThemeActive()) {
        HolidayCardDecoration(
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(30.dp)
        )
      }

      @Suppress("DEPRECATION")
      val badgeTextStyle = TextStyle(
        platformStyle = PlatformTextStyle(
          includeFontPadding = false
        )
      )

      // Chapter badge
      if (anime.lastEpisode != null) {
        Text(
          text = stringResource(id = R.string.ep_label, anime.lastEpisode.name),
          color = Color.White,
          fontSize = 10.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          style = badgeTextStyle,
          modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(6.dp)
            .background(
              DarkBackground.copy(alpha = 0.86f),
              RoundedCornerShape(6.dp)
            )
            .padding(horizontal = 6.dp, vertical = 3.dp)
        )
      }

      // Quality badge
      if (showQuality && !anime.quality.isNullOrEmpty()) {
        QualityBadge(
          quality = anime.quality,
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
        )
      }

      // Trending index with custom images
      if (trendingIndex != null) {
        val rankResId = when (trendingIndex) {
          1 -> R.drawable.bangumi_rank_ic_1
          2 -> R.drawable.bangumi_rank_ic_2
          3 -> R.drawable.bangumi_rank_ic_3
          4 -> R.drawable.bangumi_rank_ic_4
          5 -> R.drawable.bangumi_rank_ic_5
          6 -> R.drawable.bangumi_rank_ic_6
          7 -> R.drawable.bangumi_rank_ic_7
          8 -> R.drawable.bangumi_rank_ic_8
          9 -> R.drawable.bangumi_rank_ic_9
          10 -> R.drawable.bangumi_rank_ic_10
          else -> null
        }

        if (rankResId != null) {
          Image(
            painter = painterResource(id = rankResId),
            contentDescription = "Rank $trendingIndex",
            contentScale = ContentScale.Fit,
            modifier = Modifier
              .fillMaxWidth(0.4f)
              .padding(0.dp)
              .align(Alignment.TopStart)
          )
        }
      }

      // Rating
      if (showRating && anime.rate > 0) {
        Row(
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(6.dp)
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Icon(
            imageVector = Icons.Default.Star,
            contentDescription = null,
            tint = StarColor,
            modifier = Modifier.size(12.dp)
          )
          Spacer(modifier = Modifier.width(2.dp))
          Text(
            text = String.format("%.1f", anime.rate),
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            style = badgeTextStyle
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(8.dp))

    Text(
      text = anime.name,
      color = TextPrimary,
      style = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium
      ),
      maxLines = 2,
      overflow = TextOverflow.Ellipsis
    )
  }
}
