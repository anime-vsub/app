package git.shin.animevsub.ui.components.anime

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
 * iOS-style long-press preview. The pressed card lifts out of place:
 * the poster grows from its pressed rect keeping its own aspect ratio
 * (re-laid-out at the new size, never stretched), the card widens a
 * little and the info block grows out underneath it, like a context
 * menu preview. Dismissing reverses the same motion back into the
 * card. Content mirrors the desktop web hover card.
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
  val density = LocalDensity.current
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
      progress.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
      onDismiss()
      if (openDetail) onOpenDetail(anime)
    }
  }

  LaunchedEffect(Unit) {
    progress.animateTo(
      1f,
      spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMedium)
    )
  }

  Popup(properties = PopupProperties(focusable = true), onDismissRequest = { dismiss(false) }) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val t = progress.value
      val screenW = constraints.maxWidth.toFloat()
      val screenH = constraints.maxHeight.toFloat()
      val margin = with(density) { 16.dp.toPx() }

      // Poster keeps the pressed poster's aspect at every size, so the
      // image is re-laid-out (sharp) instead of being stretched.
      val originAspect = if (originRect.width > 0f) originRect.height / originRect.width else 1.5f
      val maxCardW = minOf(screenW * 0.84f, with(density) { 320.dp.toPx() })
      val targetCardW = minOf(originRect.width * 1.45f, maxCardW).coerceAtLeast(originRect.width)
      val cardWidthPx = lerpFloat(originRect.width, targetCardW, t)
      val posterHeightPx = cardWidthPx * originAspect

      val originCx = originRect.left + originRect.width / 2f
      val cardLeft = (originCx - cardWidthPx / 2f).coerceIn(margin, (screenW - margin - cardWidthPx).coerceAtLeast(margin))
      val cardHeightPx = cardSize.height.toFloat()
      val growUpwards = originRect.top + originRect.height / 2f > screenH / 2f
      val cardTop = if (growUpwards && cardHeightPx > 0f) {
        (originRect.bottom - cardHeightPx).coerceIn(margin, (screenH - margin - cardHeightPx).coerceAtLeast(margin))
      } else {
        (originRect.top - with(density) { 4.dp.toPx() }).coerceIn(margin, (screenH - margin - posterHeightPx).coerceAtLeast(margin))
      }

      // Dim backdrop; tapping it dismisses.
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.6f * t))
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
            dismiss(false)
          }
      )

      Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = (18f * t).dp,
        modifier = Modifier
          .offset { IntOffset(cardLeft.toInt(), cardTop.toInt()) }
          .width(with(density) { cardWidthPx.toDp() })
          .onSizeChanged { cardSize = it }
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
      ) {
        Column {
          AsyncImage(
            model = imageRequest,
            contentDescription = anime.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
              .fillMaxWidth()
              .height(with(density) { posterHeightPx.toDp() })
              .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
          )

          AnimatedVisibility(
            visible = t > 0.35f,
            enter = expandVertically(
              expandFrom = Alignment.Top,
              animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMedium)
            ) + fadeIn(tween(220)),
            exit = shrinkVertically(
              shrinkTowards = Alignment.Top,
              animationSpec = tween(200, easing = FastOutSlowInEasing)
            ) + fadeOut(tween(160))
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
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
