package git.shin.animevsub.ui.components.anime

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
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
import kotlinx.coroutines.launch

/**
 * iOS-style long-press preview: the pressed card's poster flies/grows
 * from its on-screen rect into a centered preview card (spring), with
 * the info text fading in once the flight is mostly done. Dismissing
 * (tap outside, back, or "Xem ngay") reverses the same animation back
 * into the card. Mirrors the desktop web hover card content.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnimePreviewOverlay(
  anime: AnimeCard,
  originRect: Rect,
  onDismiss: () -> Unit,
  onOpenDetail: (AnimeCard) -> Unit
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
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

  val progress = remember { Animatable(0f) }
  var cardSize by remember { mutableStateOf(IntSize.Zero) }
  var closing by remember { mutableStateOf(false) }

  fun dismiss(openDetail: Boolean) {
    if (closing) return
    closing = true
    scope.launch {
      progress.animateTo(0f, tween(240, easing = FastOutSlowInEasing))
      onDismiss()
      if (openDetail) onOpenDetail(anime)
    }
  }

  LaunchedEffect(Unit) {
    progress.animateTo(
      1f,
      spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    )
  }

  Popup(properties = PopupProperties(focusable = true), onDismissRequest = { dismiss(false) }) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val availableWidth = maxWidth
      val targetCardWidth = (availableWidth * 0.86f).let { w -> if (w < 360.dp) w else 360.dp }
      val t = progress.value
      val windowW = constraints.maxWidth.toFloat()
      val windowH = constraints.maxHeight.toFloat()
      val cardW = cardSize.width.toFloat()
      val cardH = cardSize.height.toFloat()
      val animatedScaleX = if (cardW > 0f) {
        lerpFloat((originRect.width / cardW).coerceIn(0.05f, 1f), 1f, t)
      } else {
        1f
      }
      val animatedScaleY = if (cardH > 0f) {
        lerpFloat((originRect.height / cardH).coerceIn(0.05f, 1f), 1f, t)
      } else {
        1f
      }
      val originCx = originRect.left + originRect.width / 2f
      val originCy = originRect.top + originRect.height / 2f
      val tx = (1f - t) * (originCx - windowW / 2f)
      val ty = (1f - t) * (originCy - windowH / 2f)
      // Text lags behind the poster flight, and fades first on the way back.
      val textAlpha = ((t - 0.45f) / 0.55f).coerceIn(0f, 1f)

      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.65f * t))
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
            dismiss(false)
          }
      )

      Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
      ) {
        Surface(
          shape = RoundedCornerShape(20.dp),
          color = MaterialTheme.colorScheme.surface,
          shadowElevation = 12.dp,
          modifier = Modifier
            .width(targetCardWidth)
            .onSizeChanged { cardSize = it }
            .graphicsLayer {
              translationX = tx
              translationY = ty
              scaleX = animatedScaleX
              scaleY = animatedScaleY
              alpha = if (t < 0.05f) 0f else 1f
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
        ) {
          Column {
            AsyncImage(
              model = imageRequest,
              contentDescription = anime.name,
              contentScale = ContentScale.Crop,
              modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            )

            Column(
              modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .graphicsLayer { alpha = textAlpha }
                .padding(18.dp)
            ) {
              Text(
                text = anime.name,
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 24.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
              )

              Spacer(modifier = Modifier.height(6.dp))

              val metaParts = mutableListOf<String>()
              anime.views?.let {
                metaParts.add(stringResource(R.string.views_count, formatNumber(it)))
              }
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

              Spacer(modifier = Modifier.height(12.dp))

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

              Spacer(modifier = Modifier.height(18.dp))

              Button(
                onClick = { dismiss(true) },
                modifier = Modifier
                  .fillMaxWidth()
                  .height(48.dp),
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

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction
