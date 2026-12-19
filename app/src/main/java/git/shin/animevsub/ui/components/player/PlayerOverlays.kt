package git.shin.animevsub.ui.components.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import git.shin.animevsub.R
import git.shin.animevsub.data.model.DoubleRange
import git.shin.animevsub.ui.theme.AccentGold
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.AccentTeal
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.DarkCard
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.utils.formatDuration
import git.shin.animevsub.ui.utils.tvFocusScale

/** A selectable video rendition, used by the quality menus in the player. */
internal data class PlayerQualityInfo(
  val label: String,
  val mediaTrackGroup: androidx.media3.common.TrackGroup,
  val trackIndex: Int
)

/** Speed options offered by the player menus. */
internal val playerSpeedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/**
 * Gradient scrims drawn behind the top and bottom control bars.
 *
 * Split out of `VideoPlayer` because that composable is already large enough
 * for the ART verifier to reject it on debug builds.
 */
@Composable
internal fun BoxScope.PlayerScrims(visible: Boolean) {
  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = Modifier.align(Alignment.TopCenter)
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(148.dp)
        .background(
          Brush.verticalGradient(
            listOf(Color.Black.copy(alpha = 0.76f), Color.Black.copy(alpha = 0.34f), Color.Transparent)
          )
        )
    )
  }

  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = Modifier.align(Alignment.BottomCenter)
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(220.dp)
        .background(
          Brush.verticalGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f), Color.Black.copy(alpha = 0.86f))
          )
        )
    )
  }
}

/** Centered buffering spinner that also acts as a tap-to-pause target. */
@Composable
internal fun PlayerLoadingIndicator(onPause: () -> Unit, modifier: Modifier = Modifier) {
  CircularProgressIndicator(
    modifier = modifier
      .size(42.dp)
      .clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = onPause
      ),
    color = AccentMain,
    strokeWidth = 3.dp
  )
}

/** Rewind / play-pause / forward row shown in the middle of the video. */
@Composable
internal fun PlayerCenterControls(
  visible: Boolean,
  isPlaying: Boolean,
  showPlayButton: Boolean,
  enabled: Boolean,
  onRewind: () -> Unit,
  onTogglePlay: () -> Unit,
  onForward: () -> Unit,
  modifier: Modifier = Modifier
) {
  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = modifier
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(32.dp)
    ) {
      IconButton(
        onClick = onRewind,
        modifier = Modifier
          .size(56.dp)
          .tvFocusScale(scale = 1.08f),
        enabled = enabled
      ) {
        Icon(
          Icons.Default.Replay10,
          "Rewind 10s",
          tint = if (enabled) Color.White else Color.White.copy(alpha = 0.5f),
          modifier = Modifier.size(32.dp)
        )
      }
      if (showPlayButton) {
        IconButton(
          onClick = onTogglePlay,
          modifier = Modifier
            .size(64.dp)
            .tvFocusScale(scale = 1.08f)
        ) {
          Icon(
            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
            if (isPlaying) "Pause" else "Play",
            tint = Color.White,
            modifier = Modifier.size(44.dp)
          )
        }
      } else {
        Spacer(modifier = Modifier.size(64.dp))
      }
      IconButton(
        onClick = onForward,
        modifier = Modifier
          .size(56.dp)
          .tvFocusScale(scale = 1.08f),
        enabled = enabled
      ) {
        Icon(
          Icons.Default.Forward10,
          "Forward 10s",
          tint = if (enabled) Color.White else Color.White.copy(alpha = 0.5f),
          modifier = Modifier.size(32.dp)
        )
      }
    }
  }
}

/** Error card with a retry action, shown instead of the controls on failure. */
@Composable
internal fun PlayerErrorCard(
  message: String,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier
) {
  val shape = RoundedCornerShape(20.dp)
  Column(
    modifier = modifier
      .padding(horizontal = 24.dp)
      .clip(shape)
      .background(DarkCard.copy(alpha = 0.94f))
      .border(1.dp, CardBorder, shape)
      .padding(24.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Icon(
      Icons.Default.ErrorOutline,
      null,
      tint = AccentMain,
      modifier = Modifier.size(40.dp)
    )
    Spacer(modifier = Modifier.height(12.dp))
    Text(
      text = message,
      color = TextPrimary,
      style = MaterialTheme.typography.bodyMedium,
      textAlign = TextAlign.Center
    )
    Spacer(modifier = Modifier.height(16.dp))
    Button(
      onClick = onRetry,
      colors = ButtonDefaults.buttonColors(
        containerColor = AccentMain,
        contentColor = MaterialTheme.colorScheme.onPrimary
      ),
      shape = MaterialTheme.shapes.small,
      modifier = Modifier.tvFocusScale(scale = 1.06f)
    ) {
      Text(
        stringResource(R.string.retry),
        style = MaterialTheme.typography.labelLarge
      )
    }
  }
}

/** Seek time bubble shown while the user scrubs. */
@Composable
internal fun PlayerDragTimeLabel(timeMs: Long, modifier: Modifier = Modifier) {
  val shape = RoundedCornerShape(14.dp)
  Box(
    modifier = modifier
      .clip(shape)
      .background(DarkCard.copy(alpha = 0.94f))
      .border(1.dp, CardBorder, shape)
      .padding(horizontal = 14.dp, vertical = 8.dp)
  ) {
    Text(
      text = formatDuration(timeMs),
      color = Color.White,
      style = MaterialTheme.typography.titleSmall
    )
  }
}

/**
 * Bottom control bar: position label, fullscreen toggle, timeline and the
 * secondary action chips (episodes, server, quality, speed).
 */
@Composable
internal fun BoxScope.PlayerBottomBar(
  visible: Boolean,
  isFullScreen: Boolean,
  showPositionRow: Boolean,
  positionMs: Long,
  durationMs: Long,
  bufferedMs: Long,
  introRange: DoubleRange?,
  outroRange: DoubleRange?,
  isDragging: Boolean,
  onDrag: (Long) -> Unit,
  onDragFinished: (Long) -> Unit,
  onFullScreenToggle: () -> Unit,
  onAiSummary: () -> Unit,
  onNextEpisode: () -> Unit,
  onOpenEpisodes: () -> Unit,
  onOpenServers: () -> Unit,
  playbackSpeed: Float,
  onSpeedChange: (Float) -> Unit,
  qualities: List<PlayerQualityInfo>,
  selectedQuality: String,
  onQualitySelected: (PlayerQualityInfo?) -> Unit,
  modifier: Modifier = Modifier
) {
  var showQualityMenu by remember { mutableStateOf(false) }
  var showSpeedMenu by remember { mutableStateOf(false) }

  AnimatedVisibility(
    visible = visible,
    enter = fadeIn() + slideInVertically { it },
    exit = fadeOut() + slideOutVertically { it },
    modifier = modifier.align(Alignment.BottomCenter)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .windowInsetsPadding(
          WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
        )
        .padding(
          horizontal = if (isFullScreen) 24.dp else 12.dp,
          vertical = if (isFullScreen) 12.dp else 4.dp
        )
    ) {
      if (showPositionRow) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "${formatDuration(positionMs)} / ${formatDuration(durationMs)}",
            color = Color.White,
            style = if (isFullScreen) {
              MaterialTheme.typography.titleSmall
            } else {
              MaterialTheme.typography.labelMedium
            }
          )
          Row(verticalAlignment = Alignment.CenterVertically) {
            if (!isFullScreen) {
              PlayerControlSmallButton(
                icon = Icons.Default.AutoAwesome,
                onClick = onAiSummary
              )
            }
            IconButton(
              onClick = onFullScreenToggle,
              modifier = Modifier
                .size(48.dp)
                .tvFocusScale(scale = 1.08f)
            ) {
              Icon(
                if (isFullScreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                "Toggle Full Screen",
                tint = Color.White,
                modifier = Modifier.size(24.dp)
              )
            }
          }
        }
      }

      PlayerTimelineSlider(
        positionMs = positionMs,
        durationMs = durationMs,
        bufferedMs = bufferedMs,
        introRange = introRange,
        outroRange = outroRange,
        isDragging = isDragging,
        onDrag = onDrag,
        onDragFinished = onDragFinished
      )

      if (showPositionRow && isFullScreen) {
        Spacer(modifier = Modifier.height(8.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayerControlSmallButton(
              icon = Icons.Default.SkipNext,
              text = "Forward 10s",
              onClick = onNextEpisode
            )
            PlayerControlSmallButton(
              icon = Icons.AutoMirrored.Filled.PlaylistPlay,
              onClick = onOpenEpisodes
            )
            PlayerControlSmallButton(
              icon = Icons.Default.AutoAwesome,
              onClick = onAiSummary
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayerControlSmallButton(
              icon = Icons.Default.Dns,
              onClick = onOpenServers
            )
            Box {
              PlayerControlSmallButton(
                icon = Icons.Default.HighQuality,
                text = selectedQuality,
                onClick = { showQualityMenu = true }
              )
              PlayerMenuSurface(
                expanded = showQualityMenu,
                onDismiss = { showQualityMenu = false }
              ) {
                PlayerMenuLabel(
                  text = "Auto",
                  selected = selectedQuality == "Auto"
                ) {
                  onQualitySelected(null)
                  showQualityMenu = false
                }
                qualities.forEach { quality ->
                  PlayerMenuLabel(
                    text = quality.label,
                    selected = selectedQuality == quality.label
                  ) {
                    onQualitySelected(quality)
                    showQualityMenu = false
                  }
                }
              }
            }
            Box {
              PlayerControlSmallButton(
                icon = Icons.Default.SlowMotionVideo,
                text = formatSpeed(playbackSpeed),
                onClick = { showSpeedMenu = true }
              )
              PlayerMenuSurface(
                expanded = showSpeedMenu,
                onDismiss = { showSpeedMenu = false }
              ) {
                playerSpeedOptions.forEach { speed ->
                  PlayerMenuLabel(
                    text = formatSpeed(speed),
                    selected = playbackSpeed == speed
                  ) {
                    onSpeedChange(speed)
                    showSpeedMenu = false
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

/** Timeline slider with buffered range and intro/outro markers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerTimelineSlider(
  positionMs: Long,
  durationMs: Long,
  bufferedMs: Long,
  introRange: DoubleRange?,
  outroRange: DoubleRange?,
  isDragging: Boolean,
  onDrag: (Long) -> Unit,
  onDragFinished: (Long) -> Unit,
  modifier: Modifier = Modifier
) {
  Slider(
    value = positionMs.toFloat(),
    onValueChange = { onDrag(it.toLong()) },
    onValueChangeFinished = { onDragFinished(positionMs) },
    valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
    colors = SliderDefaults.colors(
      activeTrackColor = AccentMain,
      inactiveTrackColor = Color.White.copy(alpha = 0.2f),
      thumbColor = Color.Transparent
    ),
    thumb = {
      Box(
        modifier = Modifier.size(28.dp),
        contentAlignment = Alignment.Center
      ) {
        Box(
          modifier = Modifier
            .size(14.dp)
            .background(AccentMain, CircleShape)
            .border(2.dp, Color.White, CircleShape)
        )
      }
    },
    track = { sliderState ->
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(28.dp),
        contentAlignment = Alignment.Center
      ) {
        Canvas(
          modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
        ) {
          val trackWidth = size.width
          val trackH = size.height
          val radius = trackH / 2
          drawRoundRect(
            color = Color.White.copy(alpha = 0.2f),
            cornerRadius = CornerRadius(radius, radius)
          )
          if (durationMs > 0) {
            val bufferedEnd = (bufferedMs.toFloat() / durationMs) * trackWidth
            drawRoundRect(
              color = Color.White.copy(alpha = 0.4f),
              size = Size(bufferedEnd.coerceIn(0f, trackWidth), trackH),
              cornerRadius = CornerRadius(radius, radius)
            )
          }
          drawRoundRect(
            color = AccentMain,
            size = Size(
              (sliderState.value / sliderState.valueRange.endInclusive) * trackWidth,
              trackH
            ),
            cornerRadius = CornerRadius(radius, radius)
          )
          drawRangeMarker(introRange, durationMs, trackWidth, trackH, AccentTeal)
          drawRangeMarker(outroRange, durationMs, trackWidth, trackH, AccentGold)
        }
      }
    },
    modifier = modifier.height(32.dp)
  )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRangeMarker(
  range: DoubleRange?,
  durationMs: Long,
  trackWidth: Float,
  trackH: Float,
  color: Color
) {
  if (range == null || durationMs <= 0) return
  val start = (range.first.toFloat() * 1000 / durationMs).coerceIn(0f, 1f) * trackWidth
  val end = (range.last.toFloat() * 1000 / durationMs).coerceIn(0f, 1f) * trackWidth
  drawRect(
    color = color,
    topLeft = Offset(start, 0f),
    size = Size((end - start).coerceAtLeast(0f), trackH)
  )
}

@Composable
private fun PlayerMenuSurface(
  expanded: Boolean,
  onDismiss: () -> Unit,
  content: @Composable () -> Unit
) {
  DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismiss,
    shape = MaterialTheme.shapes.medium,
    containerColor = DarkCard,
    tonalElevation = 0.dp,
    shadowElevation = 8.dp
  ) {
    content()
  }
}

@Composable
private fun PlayerMenuLabel(text: String, selected: Boolean, onClick: () -> Unit) {
  DropdownMenuItem(
    text = {
      Text(
        text,
        color = if (selected) AccentMain else TextPrimary,
        style = MaterialTheme.typography.bodyMedium
      )
    },
    onClick = onClick
  )
}

private fun formatSpeed(speed: Float): String = if (speed % 1.0f == 0.0f) "${speed.toInt()}x" else "${speed}x"

/** Transient pill shown for auto-next and similar notices. */
@Composable
internal fun PlayerNotificationPill(
  text: String,
  icon: ImageVector,
  clickable: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val shape = RoundedCornerShape(20.dp)
  Box(
    modifier = modifier
      .clip(shape)
      .background(DarkCard.copy(alpha = 0.94f))
      .border(1.dp, CardBorder, shape)
      .clickable(enabled = clickable, onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 8.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(icon, null, tint = AccentMain, modifier = Modifier.size(18.dp))
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium
      )
    }
  }
}

/** Long-press speed / pinch-zoom badge, including the computed zoom label. */
@Composable
internal fun PlayerZoomBadge(
  isLongPressing: Boolean,
  longPressSpeed: Float,
  zoomScale: Float,
  videoWidth: Int,
  videoHeight: Int,
  containerSize: IntSize,
  isFullScreen: Boolean,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  val labelText = when {
    isLongPressing -> longPressSpeed.toString() + "x"
    zoomScale >= 2.99f -> context.getString(R.string.video_aspect_zoom_format, zoomScale)
    zoomScale <= 1.01f -> context.getString(R.string.video_aspect_original)
    videoWidth > 0 && videoHeight > 0 -> {
      val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
      val screenWidth = containerSize.width.toFloat()
      val screenHeight = containerSize.height.toFloat()
      val screenAspect = if (screenWidth > 0) screenWidth / screenHeight else 1.777f
      val fitScale = if (videoAspect > screenAspect) {
        screenHeight / (screenWidth / videoAspect)
      } else {
        screenWidth / (screenHeight * videoAspect)
      }
      if (kotlin.math.abs(zoomScale - fitScale) < 0.02f) {
        context.getString(R.string.video_aspect_zoom_fill)
      } else {
        context.getString(R.string.video_aspect_zoom_format, zoomScale)
      }
    }
    else -> context.getString(R.string.video_aspect_zoom_format, zoomScale)
  }

  val shape = RoundedCornerShape(20.dp)
  Box(
    modifier = modifier
      .windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
      )
      .padding(top = if (isFullScreen) 12.dp else 16.dp)
      .clip(shape)
      .background(DarkCard.copy(alpha = 0.92f))
      .border(1.dp, CardBorder, shape)
      .padding(horizontal = 14.dp, vertical = 8.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        if (isLongPressing) Icons.Default.Speed else Icons.Default.Fullscreen,
        null,
        tint = AccentMain,
        modifier = Modifier.size(18.dp)
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = labelText,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge
      )
    }
  }
}
