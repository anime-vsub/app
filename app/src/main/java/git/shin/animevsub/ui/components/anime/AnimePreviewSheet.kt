package git.shin.animevsub.ui.components.anime

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import git.shin.animevsub.R
import git.shin.animevsub.data.model.AnimeCard
import git.shin.animevsub.data.remote.api.AnimeDataSource
import git.shin.animevsub.ui.components.badge.QualityBadge
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.MainColor
import git.shin.animevsub.ui.theme.StarColor
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.theme.TextSecondary
import git.shin.animevsub.ui.utils.formatNumber
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Long-press preview for an anime card, mirroring the desktop web hover
 * card: poster, name, views + premiere date, quality/year/rating/episode
 * meta row, description ("Giới thiệu") and genre tags. Tapping
 * "Xem ngay" opens the detail screen just like tapping the card.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AnimePreviewSheet(
  anime: AnimeCard,
  onDismiss: () -> Unit,
  onOpenDetail: (AnimeCard) -> Unit,
  onRequireLogin: () -> Unit = {},
  followViewModel: AnimePreviewFollowViewModel = hiltViewModel()
) {
  val context = LocalContext.current
  val followState by followViewModel.uiState.collectAsState()

  LaunchedEffect(anime.animeId) {
    followViewModel.bind(anime.animeId)
  }

  LaunchedEffect(followState.requiresLogin) {
    if (followState.requiresLogin) {
      followViewModel.consumeLoginRequest()
      onRequireLogin()
    }
  }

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

  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp)
        .padding(bottom = 32.dp)
    ) {
      Row(verticalAlignment = Alignment.Top) {
        AsyncImage(
          model = imageRequest,
          contentDescription = anime.name,
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .width(84.dp)
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(8.dp))
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = anime.name,
            color = TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 22.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
          )

          Spacer(modifier = Modifier.height(6.dp))

          val metaParts = mutableListOf<String>()
          anime.views?.let { metaParts.add(stringResource(R.string.views_count, formatNumber(it))) }
          anime.timeRelease?.let { epochSec ->
            val dateText = try {
              LocalDateTime.ofInstant(Instant.ofEpochSecond(epochSec), ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))
            } catch (e: Exception) {
              null
            }
            if (dateText != null) metaParts.add(dateText)
          }
          if (metaParts.isNotEmpty()) {
            Text(
              text = metaParts.joinToString(" • "),
              color = TextSecondary,
              fontSize = 12.sp,
              lineHeight = 16.sp
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(16.dp))

      Row(verticalAlignment = Alignment.CenterVertically) {
        if (!anime.quality.isNullOrEmpty()) {
          QualityBadge(quality = anime.quality)
          MetaDivider()
        }
        anime.year?.let { year ->
          Text(text = year.toString(), color = TextPrimary, fontSize = 13.sp)
          MetaDivider()
        }
        if (anime.rate > 0) {
          Icon(
            imageVector = Icons.Default.Star,
            contentDescription = null,
            tint = StarColor,
            modifier = Modifier.size(14.dp)
          )
          Spacer(modifier = Modifier.width(3.dp))
          Text(
            text = String.format(Locale.getDefault(), "%.1f", anime.rate),
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
          )
          MetaDivider()
        }
        anime.process?.takeIf { it.isNotBlank() }?.let { process ->
          Text(text = process, color = TextPrimary, fontSize = 13.sp)
        } ?: anime.lastEpisode?.let { lastEpisode ->
          Text(
            text = stringResource(R.string.ep_label, lastEpisode.name),
            color = TextPrimary,
            fontSize = 13.sp
          )
        }
      }

      if (!anime.studio.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = anime.studio, color = TextSecondary, fontSize = 12.sp)
      }

      if (!anime.description.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(14.dp))
        Text(
          text = stringResource(R.string.description),
          color = TextPrimary,
          fontSize = 14.sp,
          fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = anime.description,
          color = TextSecondary,
          fontSize = 13.sp,
          lineHeight = 19.sp
        )
      }

      if (anime.genre.isNotEmpty()) {
        Spacer(modifier = Modifier.height(14.dp))
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          anime.genre.forEach { genre ->
            Box(
              modifier = Modifier
                .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
              Text(
                text = "#" + genre.name,
                color = if (genre.filters.isNotEmpty()) MainColor else TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
              )
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(20.dp))

      Row(verticalAlignment = Alignment.CenterVertically) {
        AnimePreviewFollowButton(
          isFollowed = followState.isFollowed,
          isLoading = followState.isLoading || followState.isToggling,
          onClick = { followViewModel.toggle() }
        )
        Spacer(modifier = Modifier.weight(1f))
        Button(
          onClick = { onOpenDetail(anime) },
          modifier = Modifier
            .wrapContentWidth()
            .height(48.dp),
          contentPadding = PaddingValues(horizontal = 24.dp),
          shape = RoundedCornerShape(12.dp),
          colors = ButtonDefaults.buttonColors(containerColor = AccentMain)
        ) {
          Text(
            text = stringResource(R.string.watch_now),
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
          )
        }
      }
    }
  }
}

@Composable
private fun MetaDivider() {
  Box(
    modifier = Modifier
      .padding(horizontal = 10.dp)
      .size(width = 2.dp, height = 12.dp)
      .background(Color.White.copy(alpha = 0.2f))
  )
}
