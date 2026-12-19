package git.shin.animevsub.ui.components.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import git.shin.animevsub.data.model.AnimeCard
import git.shin.animevsub.data.model.SelectedFilter
import git.shin.animevsub.ui.components.badge.QualityBadge
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.AccentMainLight
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.ChristmasGold
import git.shin.animevsub.ui.theme.ChristmasRed
import git.shin.animevsub.ui.theme.StarColor
import git.shin.animevsub.ui.theme.isChristmasThemeActive
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.absoluteValue

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CarouselSection(
  items: List<AnimeCard>,
  onItemClick: (AnimeCard) -> Unit,
  onNavigateToCategory: (List<SelectedFilter>) -> Unit,
  windowSize: WindowSizeClass
) {
  val pagerState = rememberPagerState(pageCount = { items.size })

  // Auto-scroll
  LaunchedEffect(pagerState) {
    while (true) {
      delay(5000)
      if (items.isNotEmpty() && !pagerState.isScrollInProgress) {
        val nextPage = (pagerState.currentPage + 1) % items.size
        pagerState.animateScrollToPage(nextPage)
      }
    }
  }

  val compactHeight = windowSize.heightSizeClass == WindowHeightSizeClass.Compact
  val aspectRatio = when {
    compactHeight -> {
      if (windowSize.widthSizeClass == WindowWidthSizeClass.Expanded) 16f / 4f else 16f / 5f
    }

    windowSize.widthSizeClass == WindowWidthSizeClass.Expanded -> 16f / 6f
    windowSize.widthSizeClass == WindowWidthSizeClass.Medium -> 16f / 8f
    else -> 16f / 10f
  }

  Column(modifier = Modifier.fillMaxWidth()) {
    HorizontalPager(
      state = pagerState,
      modifier = Modifier.fillMaxWidth(),
      contentPadding = PaddingValues(horizontal = 16.dp),
      pageSpacing = 12.dp
    ) { page ->
      val item = items[page]
      val pageOffset = (
        (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
        ).absoluteValue

      val scale = 1f - (pageOffset * 0.02f).coerceIn(0f, 0.02f)
      val alpha = 1f - (pageOffset * 0.05f).coerceIn(0f, 0.05f)
      val cardShape = RoundedCornerShape(20.dp)

      Box(
        modifier = Modifier
          .graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
          }
          .aspectRatio(aspectRatio)
          .clip(cardShape)
          .border(1.dp, CardBorder, cardShape)
          .clickable { onItemClick(item) }
      ) {
        AsyncImage(
          model = item.image,
          contentDescription = item.name,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize()
        )

        // Layered scrim keeps the meta text legible over bright artwork.
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(
              Brush.verticalGradient(
                colorStops = arrayOf(
                  0f to Color.Transparent,
                  0.45f to Color.Black.copy(alpha = 0.10f),
                  0.74f to Color.Black.copy(alpha = 0.66f),
                  1f to Color.Black.copy(alpha = 0.94f)
                )
              )
            )
        )

        // Info
        Column(
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
          Spacer(modifier = Modifier.weight(1f))

          if (!item.quality.isNullOrEmpty()) {
            QualityBadge(quality = item.quality, isCarousel = true)
            Spacer(modifier = Modifier.height(6.dp))
          }

          Text(
            text = item.name,
            color = Color.White,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )

          Spacer(modifier = Modifier.height(4.dp))

          Row(verticalAlignment = Alignment.CenterVertically) {
            if (item.rate > 0) {
              Icon(
                imageVector = Icons.Default.Star,
                contentDescription = null,
                tint = if (isChristmasThemeActive()) ChristmasGold else StarColor,
                modifier = Modifier.size(14.dp)
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = String.format(Locale.US, "%.1f", item.rate),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "  •  ",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.labelMedium
              )
            }

            val metaInfo = mutableListOf<String>()
            item.year?.let { metaInfo.add(it.toString()) }
            item.process?.let { metaInfo.add(it) }

            Text(
              text = metaInfo.joinToString("  •  "),
              color = Color.White.copy(alpha = 0.82f),
              style = MaterialTheme.typography.labelMedium
            )
          }

          if (item.genre.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              item.genre.forEach { genre ->
                val clickable = genre.filters.isNotEmpty()
                val chipColor = if (clickable) {
                  if (isChristmasThemeActive()) ChristmasGold else AccentMainLight
                } else {
                  Color.White.copy(alpha = 0.74f)
                }
                Text(
                  text = genre.name,
                  color = chipColor,
                  style = MaterialTheme.typography.labelSmall,
                  modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(enabled = clickable) {
                      onNavigateToCategory(genre.filters)
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                )
              }
            }
          }

          val description = item.description?.trim()
          if (!description.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = description,
              color = Color.White.copy(alpha = 0.78f),
              style = MaterialTheme.typography.bodySmall,
              maxLines = if (compactHeight) 1 else 2,
              lineHeight = 17.sp,
              overflow = TextOverflow.Ellipsis
            )
          }
        }
      }
    }

    // Indicators
    Row(
      modifier = Modifier
        .align(Alignment.CenterHorizontally)
        .padding(vertical = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      repeat(items.size) { index ->
        val isSelected = pagerState.currentPage == index
        val dotWidth by animateDpAsState(
          targetValue = if (isSelected) 20.dp else 6.dp,
          animationSpec = tween(durationMillis = 220),
          label = "carousel-dot-width"
        )
        Box(
          modifier = Modifier
            .height(6.dp)
            .width(dotWidth)
            .clip(CircleShape)
            .background(
              if (isSelected) {
                if (isChristmasThemeActive()) ChristmasRed else AccentMain
              } else {
                Color.White.copy(alpha = 0.24f)
              }
            )
        )
      }
    }
  }
}
