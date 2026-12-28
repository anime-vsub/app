package git.shin.animevsub.ui.components.player

// import androidx.compose.material.icons.filled.Cast
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessLow
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import git.shin.animevsub.R
import git.shin.animevsub.data.local.PreferencesManager
import git.shin.animevsub.data.model.ChapterInfo
import git.shin.animevsub.data.model.DisplaySeason
import git.shin.animevsub.data.model.DoubleRange
import git.shin.animevsub.data.model.PlayerConfig
import git.shin.animevsub.data.model.ServerInfo
import git.shin.animevsub.data.model.WatchProgress
import git.shin.animevsub.data.remote.TransformableDataSourceFactory
import git.shin.animevsub.ui.theme.TextSecondary
import git.shin.animevsub.ui.utils.rememberScreenState
import git.shin.animevsub.ui.utils.tvFocusScale
import git.shin.animevsub.utils.LiveMediaCapture
import git.shin.animevsub.utils.StreamStallDetector
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

private const val PLAYBACK_START_TIMEOUT_MS = 15_000L

/**
 * A capture stream has to wait for the hidden WebView to load the provider
 * player, fetch the playlist and deliver the first segment before ExoPlayer
 * can report a duration. That takes longer than a direct stream, so the
 * start timeout gets extra room for it.
 */
private const val CAPTURE_START_TIMEOUT_MS = 60_000L

private fun playbackStartTimeoutMs(playerData: git.shin.animevsub.data.model.PlayerData?): Long = if (playerData?.type?.lowercase() == "capture") {
  CAPTURE_START_TIMEOUT_MS
} else {
  PLAYBACK_START_TIMEOUT_MS
}

/** Buffering thresholds read once when the player is created. */
private data class BufferConfig(
  val minBufferMs: Int,
  val maxBufferMs: Int,
  val bufferForPlaybackMs: Int,
  val bufferForPlaybackAfterRebufferMs: Int,
  val prioritizeTimeOverSize: Boolean
)

// import androidx.mediarouter.media.MediaRouter
// import androidx.mediarouter.app.MediaRouteChooserDialog
// import androidx.mediarouter.app.MediaRouteControllerDialog

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPlayer(
  playerConfig: PlayerConfig?,
  poster: String?,
  modifier: Modifier = Modifier,
  title: String = "",
  subtitle: String = "",
  isLoading: Boolean = false,
  errorMessage: String? = null,
  introRange: DoubleRange? = null,
  outroRange: DoubleRange? = null,
  autoNextEnabled: Boolean = false,
  onAutoNextToggle: (Boolean) -> Unit,
  onBack: () -> Unit,
  onReload: (Long) -> Unit,
  onNextEpisode: () -> Unit,
  onVideoEnded: () -> Boolean,
  onPlaybackFailed: (String) -> Unit,
  onCorruptStream: (Long) -> Unit = {},
  servers: List<ServerInfo> = emptyList(),
  currentServer: ServerInfo? = null,
  onServerSelected: (ServerInfo) -> Unit,
  displaySeasons: List<DisplaySeason> = emptyList(),
  activeDisplaySeasonId: String = "",
  onSeasonSelected: (String) -> Unit,
  episodes: List<ChapterInfo> = emptyList(),
  currentEpisode: ChapterInfo? = null,
  onEpisodeSelected: (ChapterInfo, String) -> Unit,
  initialPosition: Long = 0L,
  onProgressUpdate: (Long, Long) -> Unit,
  chapterProgress: Map<String, WatchProgress>,
  isFullScreen: Boolean = false,
  onFullScreenChange: (Boolean) -> Unit,
  isInPipMode: Boolean = false,
  onPlayingStateChange: (Boolean) -> Unit,
  syncMode: Int = 0,
  onSyncModeChange: (Int) -> Unit,
  isLocalOnly: Boolean = false,
  sleepTimerMinutes: Int,
  onSleepTimerChange: (Int) -> Unit,
  pauseAfterCurrentEpisode: Boolean,
  onPauseAfterCurrentEpisodeChange: (Boolean) -> Unit,
  sleepTimerRemainingSeconds: Long,
  isEpisodesLoading: Boolean,
  onExoPlayerCreated: (ExoPlayer) -> Unit,
  onAiSummary: (Long) -> Unit
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val screenState = rememberScreenState()
  val isTV = screenState.isTV

  val focusRequester = remember(isTV) { if (isTV) FocusRequester() else null }

  val preferencesManager = remember { PreferencesManager(context) }
  // DataStore emits on a background dispatcher, so the initial value must not
  // be fetched with runBlocking: an argument expression is re-evaluated on every
  // recomposition, and this composable recomposes on every progress/gesture
  // update. Blocking the main thread there stalls the very first frame.
  val volumeGestureEnabled by preferencesManager.volumeGesture.collectAsState(
    initial = PreferencesManager.DEFAULT_VOLUME_GESTURE
  )
  val brightnessGestureEnabled by preferencesManager.brightnessGesture.collectAsState(
    initial = PreferencesManager.DEFAULT_BRIGHTNESS_GESTURE
  )
  val autoSkipEnabled by preferencesManager.autoSkip.collectAsState(
    initial = PreferencesManager.DEFAULT_AUTO_SKIP
  )
  val doubleTapSkipDuration by preferencesManager.doubleTapSkip.collectAsState(
    initial = PreferencesManager.DEFAULT_DOUBLE_TAP_SKIP
  )
  val longPressSpeedValue by preferencesManager.longPressSpeed.collectAsState(
    initial = PreferencesManager.DEFAULT_LONG_PRESS_SPEED
  )
  val flagSecureEnabled by preferencesManager.flagSecure.collectAsState(
    initial = PreferencesManager.DEFAULT_FLAG_SECURE
  )

  // The buffer values only feed the ExoPlayer that this composable creates once,
  // so they are read once as well instead of on every recomposition.
  val bufferConfig = remember(preferencesManager) {
    kotlinx.coroutines.runBlocking {
      BufferConfig(
        minBufferMs = preferencesManager.minBufferMs.first(),
        maxBufferMs = preferencesManager.maxBufferMs.first(),
        bufferForPlaybackMs = preferencesManager.bufferForPlaybackMs.first(),
        bufferForPlaybackAfterRebufferMs = preferencesManager.bufferForPlaybackAfterRebufferMs.first(),
        prioritizeTimeOverSize = preferencesManager.prioritizeTimeOverSize.first()
      )
    }
  }

  val playerData = playerConfig?.playerData
  val latestPlayerData = rememberUpdatedState(playerData)
  val captureSession = rememberCaptureSession(playerData)
  val currentOnPlaybackFailed by rememberUpdatedState(onPlaybackFailed)
  val currentOnCorruptStream by rememberUpdatedState(onCorruptStream)
  val currentOnReload by rememberUpdatedState(onReload)
  val stallDetector = remember { StreamStallDetector() }
  // Position to seek back to after a stream reload. Kept separate from
  // `initialPosition` so a reload restores the position even when progress
  // sync is set to upload-only or disabled.
  var recoveryResumePosition by remember { mutableStateOf<Long?>(null) }
  // Last position that ExoPlayer actually reported. It survives the moment
  // the player resets to zero after an error, which is exactly when the user
  // taps retry and expects to continue where playback stopped.
  var lastPlaybackPosition by remember { mutableLongStateOf(0L) }

  fun reloadStream(positionMs: Long, manual: Boolean) {
    if (manual) stallDetector.reset()
    // ExoPlayer can report 0 once the stream has errored even though the user
    // was minutes into the episode. Fall back to the last real position so
    // retry and reload resume playback instead of restarting it.
    val resumeAt = maxOf(positionMs, lastPlaybackPosition)
    if (resumeAt > 0L) recoveryResumePosition = resumeAt
    currentOnReload(resumeAt)
  }

  var isPlaying by remember { mutableStateOf(true) }
  var isBuffering by remember { mutableStateOf(false) }
//  var isFirstFrameRendered by remember(playerData) { mutableStateOf(false) }
  var playbackSpeed by remember { mutableFloatStateOf(1f) }
  var originalSpeedBeforeLongPress by remember { mutableFloatStateOf(1f) }
  var isLongPressing by remember { mutableStateOf(false) }

  var videoZoomScale by remember { mutableFloatStateOf(1f) }
  var videoOffset by remember { mutableStateOf(Offset.Zero) }
  var isInteractingWithZoom by remember { mutableStateOf(false) }
  var containerSize by remember { mutableStateOf(IntSize.Zero) }
  var snapJob by remember { mutableStateOf<Job?>(null) }

  var swipeScale by remember { mutableFloatStateOf(1f) }

  var showEpisodeSideMenu by remember { mutableStateOf(false) }
  var showServerSideMenu by remember { mutableStateOf(false) }
  var showSettingsBottomSheet by remember { mutableStateOf(false) }
  var showSettingsSideMenu by remember { mutableStateOf(false) }
  var settingsSubMenu by remember { mutableStateOf<String?>(null) }

  var showSpeedMenu by remember { mutableStateOf(false) }
  var showQualityMenu by remember { mutableStateOf(false) }

  val anyMenuVisible = showEpisodeSideMenu || showServerSideMenu || showSettingsSideMenu || showSettingsBottomSheet || showSpeedMenu || showQualityMenu

  var availableQualities by remember { mutableStateOf<List<PlayerQualityInfo>>(emptyList()) }
  var selectedQualityLabel by remember { mutableStateOf("Auto") }

  var notificationText by remember { mutableStateOf("") }
  val view = LocalView.current

  var isAutoNexting by remember(playerData) { mutableStateOf(false) }
  // (isLoading || isBuffering
  SideEffect {
    view.keepScreenOn = isPlaying || isBuffering || isAutoNexting || isLoading
  }

  DisposableEffect(Unit) {
    onDispose {
      view.keepScreenOn = false
    }
  }

  var showNotification by remember { mutableStateOf(false) }
  var notificationIcon by remember { mutableStateOf(Icons.Default.SkipNext) }
  var isNotificationClickable by remember { mutableStateOf(false) }

  var showSkipNotification by remember { mutableStateOf(false) }
  var skipNotificationText by remember { mutableStateOf("") }
  var skipTargetTime by remember { mutableDoubleStateOf(0.0) }
  var skipRemainingSeconds by remember { mutableIntStateOf(0) }

  var gestureIcon by remember { mutableStateOf(Icons.AutoMirrored.Filled.VolumeUp) }
  var gestureText by remember { mutableStateOf("") }
  var showGestureIndicator by remember { mutableStateOf(false) }

  var showDoubleTapIndicator by remember { mutableStateOf(false) }
  var doubleTapSide by remember { mutableStateOf("right") }
  var doubleTapText by remember { mutableStateOf("") }

  var currentTime by remember { mutableLongStateOf(0L) }
  var duration by remember { mutableLongStateOf(0L) }
  var bufferedPosition by remember { mutableLongStateOf(0L) }
  var pendingRestorePosition by remember { mutableStateOf<Long?>(null) }
  var isDragging by remember { mutableStateOf(false) }
  var isSeeking by remember { mutableStateOf(false) }
  var dragTime by remember { mutableLongStateOf(0L) }

  val exoPlayer = remember {
    val bufferForPlaybackMs = bufferConfig.bufferForPlaybackMs
    val bufferForPlaybackAfterRebufferMs = bufferConfig.bufferForPlaybackAfterRebufferMs
    val minBufferMsVal = maxOf(
      bufferConfig.minBufferMs,
      maxOf(bufferForPlaybackMs, bufferForPlaybackAfterRebufferMs)
    )

    val loadControl = DefaultLoadControl.Builder()
      .setBufferDurationsMs(
        minBufferMsVal,
        maxOf(bufferConfig.maxBufferMs, minBufferMsVal),
        bufferForPlaybackMs,
        bufferForPlaybackAfterRebufferMs
      )
      .setPrioritizeTimeOverSizeThresholds(bufferConfig.prioritizeTimeOverSize)
      .build()
    val audioAttributes = AudioAttributes.Builder()
      .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
      .setUsage(C.USAGE_MEDIA)
      .build()

    ExoPlayer.Builder(context)
      .setLoadControl(loadControl)
      .build().apply {
        playWhenReady = true
        setAudioAttributes(audioAttributes, true)

        onExoPlayerCreated(this)
        addListener(object : Player.Listener {
          override fun onPlaybackStateChanged(playbackState: Int) {
            isBuffering = playbackState == Player.STATE_BUFFERING
            isPlaying = (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING) && playWhenReady
            onPlayingStateChange(isPlaying)

            if (playbackState == Player.STATE_READY) PlaybackStartupClock.onStateReady()

            if (playbackState == Player.STATE_READY) {
              duration = this@apply.duration.coerceAtLeast(0L)
              pendingRestorePosition?.let { restorePosition ->
                if (duration > 0L) {
                  val safePosition = restorePosition.coerceIn(
                    0L,
                    (duration - 1000L).coerceAtLeast(0L)
                  )
                  seekTo(safePosition)
                  currentTime = safePosition
                  lastPlaybackPosition = safePosition
                  pendingRestorePosition = null

                  val minutes = (safePosition / 1000 / 60).toInt()
                  val seconds = ((safePosition / 1000) % 60).toInt()
                  notificationText = context.getString(R.string.restored_progress, minutes, seconds)
                  notificationIcon = Icons.Default.History
                  isNotificationClickable = false
                  showNotification = true
                  scope.launch {
                    delay(3000)
                    showNotification = false
                  }
                }
              }
            }

            if (playbackState == Player.STATE_ENDED) {
              val hasNext = onVideoEnded()
              if (autoNextEnabled && hasNext) {
                onNextEpisode()
                isAutoNexting = true
              }
            }
          }

          override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val state = this@apply.playbackState
            isPlaying = (state == Player.STATE_READY || state == Player.STATE_BUFFERING) && playWhenReady
            onPlayingStateChange(isPlaying)
          }

          override fun onPlayerError(error: PlaybackException) {
            isPlaying = false
            isBuffering = false
            onPlayingStateChange(false)
            PlaybackStartupClock.onError(error)

            val position = this@apply.currentPosition
            // The player drops to zero on error; keep showing (and resuming
            // from) the last position that really played.
            currentTime = maxOf(currentTime, lastPlaybackPosition)
            if (error.isCorruptStreamError()) {
              // The segment decrypted to something that is not a media
              // container: the cached seg-keys came from a session the
              // edge rejected. Rebuild the session once from scratch;
              // the view model reacts only when this id is still unknown.
              currentOnCorruptStream(maxOf(position, lastPlaybackPosition))
              return
            }
            if (error.isExpiredStreamError() && captureSession == null) {
              when (stallDetector.streamError(position, SystemClock.elapsedRealtime())) {
                StreamStallDetector.Action.RELOAD -> {
                  reloadStream(position, manual = false)
                  return
                }
                StreamStallDetector.Action.GIVE_UP -> {
                  currentOnPlaybackFailed(context.getString(R.string.stream_expired))
                  return
                }
                StreamStallDetector.Action.NONE -> Unit
              }
            }
            currentOnPlaybackFailed(error.message ?: "Playback failed")
          }

          override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (!timeline.isEmpty) {
              val window = androidx.media3.common.Timeline.Window()
              timeline.getWindow(0, window)
              if (window.durationMs != C.TIME_UNSET) {
                duration = window.durationMs.coerceAtLeast(0L)
              }
            }
          }

//        override fun onRenderedFirstFrame() {
//          isFirstFrameRendered = true
//        }

          override fun onRenderedFirstFrame() {
            PlaybackStartupClock.onFirstFrame()
          }

          override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            playbackSpeed = playbackParameters.speed
          }

          override fun onTracksChanged(tracks: Tracks) {
            val qualities = mutableListOf<PlayerQualityInfo>()
            tracks.groups.forEach { group ->
              if (group.type == C.TRACK_TYPE_VIDEO) {
                for (i in 0 until group.length) {
                  val format = group.getTrackFormat(i)
                  if (format.height > 0) {
                    qualities.add(PlayerQualityInfo("${format.height}p", group.mediaTrackGroup, i))
                  }
                }
              }
            }
            availableQualities = qualities.distinctBy { it.label }
              .sortedByDescending { it.label.replace("p", "").toIntOrNull() ?: 0 }
            val params = trackSelectionParameters
            val hasOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_VIDEO }
            if (!hasOverride) {
              selectedQualityLabel = "Auto"
            } else {
              var foundLabel = "Auto"
              availableQualities.forEach { q ->
                val override = params.overrides[q.mediaTrackGroup]
                if (override != null && override.trackIndices.contains(q.trackIndex)) {
                  foundLabel =
                    q.label
                }
              }
              selectedQualityLabel = foundLabel
            }
          }
        })
      }
  }

  LaunchedEffect(isDragging, showDoubleTapIndicator) {
    if (isDragging || showDoubleTapIndicator) {
      isSeeking = true
    } else {
      delay(1500)
      isSeeking = false
    }
  }
  var isControlsVisible by remember { mutableStateOf(true) }
  val showLoading = (isLoading || isBuffering || playerData == null) && !isDragging

  fun applyQuality(quality: PlayerQualityInfo?) {
    val builder = exoPlayer.trackSelectionParameters.buildUpon()
    if (quality == null) {
      builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
    } else {
      builder.setOverrideForType(
        TrackSelectionOverride(quality.mediaTrackGroup, quality.trackIndex)
      )
    }
    exoPlayer.trackSelectionParameters = builder.build()
  }

  val settingsState = PlayerSettingsState(
    servers = servers,
    currentServer = currentServer,
    qualities = availableQualities.map { it.label },
    currentQuality = selectedQualityLabel,
    playbackSpeed = playbackSpeed,
    volumeGestureEnabled = volumeGestureEnabled,
    brightnessGestureEnabled = brightnessGestureEnabled,
    autoSkipEnabled = autoSkipEnabled,
    autoNextEnabled = autoNextEnabled,
    doubleTapSkipDuration = doubleTapSkipDuration,
    longPressSpeed = longPressSpeedValue,
    syncMode = syncMode,
    sleepTimerMinutes = sleepTimerMinutes,
    pauseAfterCurrentEpisode = pauseAfterCurrentEpisode,
    sleepTimerRemainingSeconds = sleepTimerRemainingSeconds
  )

  val settingsActions = PlayerSettingsActions(
    onServerSelected = { onServerSelected(it); showSettingsSideMenu = false },
    onQualitySelected = { label ->
      applyQuality(availableQualities.find { it.label == label })
      showSettingsSideMenu = false
    },
    onSpeedSelected = { exoPlayer.setPlaybackSpeed(it); showSettingsSideMenu = false },
    onVolumeGestureToggle = { scope.launch { preferencesManager.setVolumeGesture(it) } },
    onBrightnessGestureToggle = { scope.launch { preferencesManager.setBrightnessGesture(it) } },
    onAutoSkipToggle = { scope.launch { preferencesManager.setAutoSkip(it) } },
    onAutoNextToggle = onAutoNextToggle,
    onDoubleTapSkipChange = { scope.launch { preferencesManager.setDoubleTapSkip(it) } },
    onLongPressSpeedChange = { scope.launch { preferencesManager.setLongPressSpeed(it) } },
    onSyncModeChange = onSyncModeChange,
    onSleepTimerChange = onSleepTimerChange,
    onPauseAfterCurrentEpisodeChange = onPauseAfterCurrentEpisodeChange,
    onAiSummary = {
      onAiSummary(exoPlayer.currentPosition)
      showSettingsSideMenu = false
      showSettingsBottomSheet = false
      settingsSubMenu = null
    },
    onDismiss = {
      showSettingsSideMenu = false
      showSettingsBottomSheet = false
      settingsSubMenu = null
    }
  )

  LaunchedEffect(isAutoNexting) {
    if (isAutoNexting) {
      notificationText = context.getString(R.string.auto_next_hint)
      notificationIcon = Icons.Default.SkipNext
      isNotificationClickable = true
      showNotification = true
      delay(3000)
      if (isAutoNexting) {
        isAutoNexting = false
      }
      showNotification = false
    }
  }
//
//  LaunchedEffect(playbackSpeed) {
//    if (isFirstFrameRendered) {
//      notificationText = context.getString(
//        R.string.playback_speed_changed,
//        if (playbackSpeed % 1.0f == 0.0f) playbackSpeed.toInt() else playbackSpeed
//      )
//      notificationIcon = Icons.Default.Speed
//      isNotificationClickable = false
//      showNotification = true
//      delay(2000)
//      showNotification = false
//    }
//  }

  LaunchedEffect(currentTime, introRange, outroRange, autoSkipEnabled) {
    val currentSeconds = currentTime / 1000.0
    if (introRange != null && currentSeconds in introRange) {
      if (autoSkipEnabled) {
        exoPlayer.seekTo((introRange.last * 1000).toLong())
      } else if (!showSkipNotification) {
        skipNotificationText = context.getString(R.string.skip_intro)
        skipTargetTime = introRange.last * 1000
        showSkipNotification = true
      }
      if (showSkipNotification) {
        skipRemainingSeconds =
          (introRange.last - currentSeconds).toInt().coerceAtLeast(0)
      }
    } else if (outroRange != null && currentSeconds in outroRange) {
      if (autoSkipEnabled) {
        exoPlayer.seekTo((outroRange.last * 1000).toLong())
      } else if (!showSkipNotification) {
        skipNotificationText = context.getString(R.string.skip_outro)
        skipTargetTime = outroRange.last * 1000
        showSkipNotification = true
      }
      if (showSkipNotification) {
        skipRemainingSeconds =
          (outroRange.last - currentSeconds).toInt().coerceAtLeast(0)
      }
    } else {
      showSkipNotification = false
    }
  }

  LaunchedEffect(exoPlayer) {
    var lastCaptureLog = 0L
    while (true) {
      if (!isDragging) {
        val position = exoPlayer.currentPosition
        val playbackState = exoPlayer.playbackState
        currentTime = position
        // Ignore the zero ExoPlayer reports after an error (STATE_IDLE), but
        // accept a real seek back to the start while playback is active.
        if (position > 0L || playbackState != Player.STATE_IDLE) {
          lastPlaybackPosition = position
        }
//        duration = exoPlayer.duration.coerceAtLeast(0L)
        bufferedPosition = exoPlayer.bufferedPosition
        if (latestPlayerData.value?.type?.lowercase() == "capture") {
          val now = SystemClock.uptimeMillis()
          if (now - lastCaptureLog >= 5_000L) {
            lastCaptureLog = now
            Log.w(
              "AvsCore",
              "live player pos=${position / 1000.0} dur=${exoPlayer.duration / 1000.0} " +
                "state=$playbackState buf=${exoPlayer.bufferedPosition / 1000.0} " +
                "ready=${exoPlayer.playWhenReady}"
            )
          }
        }
      }
      delay(500)
    }
  }

  // A different episode or server starts with a fresh recovery budget.
  LaunchedEffect(currentEpisode?.id, currentServer?.name) {
    stallDetector.reset()
    lastPlaybackPosition = 0L
  }

  // Sources hand out expiring signed URLs; when one dies ExoPlayer can stay in
  // STATE_BUFFERING forever. Reload the player link and keep the position.
  LaunchedEffect(exoPlayer, playerConfig) {
    while (true) {
      if (playerConfig != null &&
        playerConfig.playerData?.type?.lowercase() != "capture"
      ) {
        val position = exoPlayer.currentPosition
        val stalled = exoPlayer.playWhenReady &&
          exoPlayer.playbackState == Player.STATE_BUFFERING &&
          !isDragging
        when (stallDetector.sample(position, SystemClock.elapsedRealtime(), stalled)) {
          StreamStallDetector.Action.RELOAD -> reloadStream(position, manual = false)
          StreamStallDetector.Action.GIVE_UP -> currentOnPlaybackFailed(
            context.getString(R.string.stream_expired)
          )
          StreamStallDetector.Action.NONE -> Unit
        }
      }
      delay(1_000)
    }
  }

  LaunchedEffect(
    isControlsVisible,
    isDragging,
    isPlaying,
    isBuffering,
    showSpeedMenu,
    showQualityMenu,
    showEpisodeSideMenu,
    showServerSideMenu,
    showSettingsBottomSheet,
    showSettingsSideMenu,
    showSkipNotification
  ) {
    if (isControlsVisible && !isDragging && isPlaying && !isBuffering && !showSpeedMenu && !showQualityMenu && !showEpisodeSideMenu && !showServerSideMenu && !showSettingsBottomSheet && !showSettingsSideMenu && !showSkipNotification) {
      delay(5000)
      isControlsVisible = false
    }
  }

  LaunchedEffect(isFullScreen) {
    swipeScale = 1f
    val activity = findActivity(context) ?: return@LaunchedEffect
    val window = activity.window
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    if (isFullScreen) {
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
      controller.hide(WindowInsetsCompat.Type.systemBars())
      controller.systemBarsBehavior =
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    } else {
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
      controller.show(WindowInsetsCompat.Type.systemBars())
    }
  }

  // Track the current URI to avoid reloading the same content
  var loadedUri by remember { mutableStateOf<android.net.Uri?>(null) }
  var loadedEpisodeId by remember { mutableStateOf<String?>(null) }

  // A pending reload resume point belongs to the stream being replaced.
  LaunchedEffect(currentEpisode?.id) {
    recoveryResumePosition = null
  }

  LaunchedEffect(playerConfig, currentEpisode?.id) {
    if (playerData == null || playerData.link.isEmpty()) {
      exoPlayer.stop()
      exoPlayer.clearMediaItems()
      loadedUri = null
      loadedEpisodeId = null
      pendingRestorePosition = null
      return@LaunchedEffect
    }
    if (playerData.type.lowercase() == "capture") {
      exoPlayer.stop()
      exoPlayer.clearMediaItems()
      loadedUri = null
      loadedEpisodeId = null
      pendingRestorePosition = null
      return@LaunchedEffect
    }

    val captureSession: LiveMediaCapture? = null

    val dataSourceFactory: DataSource.Factory =
      buildPlayerDataSourceFactory(playerConfig, playerData, captureSession, context)

    val newUri = if (playerData.isContent && playerData.type.lowercase() == "hls") {
      val tempFile = File(context.cacheDir, "temp_playlist.m3u8")
      tempFile.writeText(playerData.link)
      tempFile.toUri()
    } else {
      playerData.link.toUri()
    }

    if (loadedUri != newUri || loadedEpisodeId != currentEpisode?.id || playerData.isContent) {
      currentTime = 0L
      duration = 0L
      bufferedPosition = 0L
      val resumeAt = recoveryResumePosition?.takeIf { it > 0L }
        ?: initialPosition.takeIf { it > 0L && (syncMode == 0 || isLocalOnly) }
      pendingRestorePosition = resumeAt
      recoveryResumePosition = null

      if (playerData.type.lowercase() == "hls" || captureSession != null) {
        exoPlayer.setMediaSource(
          buildHlsMediaSource(captureSession, dataSourceFactory, newUri)
        )
      } else {
        exoPlayer.setMediaItem(MediaItem.fromUri(newUri))
      }

      exoPlayer.prepare()
//      exoPlayer.play()
      PlaybackStartupClock.onPrepare(playerData.type, newUri.host, playerData.isContent)

      loadedUri = newUri
      loadedEpisodeId = currentEpisode?.id
    }
  }

  LaunchedEffect(playerConfig, currentEpisode?.id, errorMessage) {
    if (playerData == null || playerData.link.isEmpty() || errorMessage != null) return@LaunchedEffect
    if (playerData.type.lowercase() == "capture") return@LaunchedEffect

    val watchedConfig = playerConfig
    val watchedEpisodeId = currentEpisode?.id
    delay(playbackStartTimeoutMs(playerData))

    if (
      playerConfig == watchedConfig &&
      currentEpisode?.id == watchedEpisodeId &&
      errorMessage == null &&
      exoPlayer.playWhenReady &&
      exoPlayer.playbackState == Player.STATE_BUFFERING &&
      exoPlayer.currentPosition <= 0L &&
      duration <= 0L
    ) {
      currentOnPlaybackFailed("Playback timed out")
    }
  }

  LaunchedEffect(currentTime, duration) {
    if (duration > 0 && currentTime > 0) {
      onProgressUpdate(currentTime, duration)
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      exoPlayer.release()
      findActivity(context)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
  }

  LaunchedEffect(isTV || !isControlsVisible) {
    focusRequester?.requestFocus()
  }

  if (captureSession != null) {
    val watchUrl = captureSession.watchUrl
    LaunchedEffect(captureSession.sessionId) {
      openExternalWatch(context, watchUrl)
    }
    Box(
      modifier = (if (isFullScreen) Modifier.fillMaxSize() else modifier)
        .background(Color.Black),
      contentAlignment = Alignment.Center
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
          text = "Trình phát nhúng không hỗ trợ stream này. Đang mở bằng Chrome...",
          color = Color.White
        )
        Button(onClick = { openExternalWatch(context, watchUrl) }) {
          Text("Mở bằng Chrome")
        }
      }
    }
    return
  }

  Box(
    modifier = (if (isFullScreen) Modifier.fillMaxSize() else modifier)
      .background(Color.Black)
      .onGloballyPositioned { containerSize = it.size }
      .clipToBounds()
      .then(
        if (focusRequester != null) {
          Modifier
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { keyEvent ->
              if (keyEvent.type == KeyEventType.KeyDown) {
                when (keyEvent.nativeKeyEvent.keyCode) {
                  KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    isControlsVisible = !isControlsVisible
                    true
                  }

                  KeyEvent.KEYCODE_DPAD_LEFT -> {
                    val newPos = (exoPlayer.currentPosition - 10000).coerceAtLeast(0)
                    exoPlayer.seekTo(newPos)
                    currentTime = newPos
                    if (!isControlsVisible) {
                      doubleTapSide = "left"
                      doubleTapText = "-10s"
                      showDoubleTapIndicator = true
                      scope.launch { delay(800); showDoubleTapIndicator = false }
                    }
                    true
                  }

                  KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val newPos = (exoPlayer.currentPosition + 10000).coerceAtMost(exoPlayer.duration)
                    exoPlayer.seekTo(newPos)
                    currentTime = newPos
                    if (!isControlsVisible) {
                      doubleTapSide = "right"
                      doubleTapText = "+10s"
                      showDoubleTapIndicator = true
                      scope.launch { delay(800); showDoubleTapIndicator = false }
                    }
                    true
                  }

                  KeyEvent.KEYCODE_BACK -> {
                    if (isControlsVisible) {
                      isControlsVisible = false
                      true
                    } else {
                      false
                    }
                  }

                  else -> false
                }
              } else {
                false
              }
            }
        } else {
          Modifier
        }
      )
      .pointerInput(isFullScreen, anyMenuVisible) {
        awaitEachGesture {
          if (anyMenuVisible) {
            awaitFirstDown(requireUnconsumed = false)
            return@awaitEachGesture
          }
          if (!isFullScreen) {
            awaitFirstDown(requireUnconsumed = false)
            return@awaitEachGesture
          }
          var pastTouchSlop = false
          val touchSlop = viewConfiguration.touchSlop

          val down = awaitFirstDown(requireUnconsumed = false)
          snapJob?.cancel()
          // We don't set isInteractingWithZoom = true here to avoid hiding UI on simple tap
          try {
            do {
              val event = awaitPointerEvent()
              val canceled = event.changes.any { it.isConsumed }
              if (canceled) break

              if (event.changes.size > 1) {
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()

                if (!pastTouchSlop) {
                  val centroidSize = event.calculateCentroidSize(useCurrent = false)
                  val zoomMotion = abs(1 - zoomChange) * centroidSize
                  if (zoomMotion > touchSlop || panChange != Offset.Zero) {
                    pastTouchSlop = true
                    isInteractingWithZoom = true
                  }
                }

                if (pastTouchSlop) {
                  videoZoomScale = (videoZoomScale * zoomChange).coerceIn(0.75f, 3.0f)

                  if (videoZoomScale > 1f) {
                    val newOffset = videoOffset + panChange
                    var maxX = (containerSize.width * (videoZoomScale - 1f)) / 2f
                    var maxY = (containerSize.height * (videoZoomScale - 1f)) / 2f

                    val videoSize = exoPlayer.videoSize
                    if (videoSize.width > 0 && videoSize.height > 0) {
                      val videoAspect = videoSize.width.toFloat() / videoSize.height.toFloat()
                      val screenAspect = containerSize.width.toFloat() / containerSize.height.toFloat()
                      if (videoAspect > screenAspect) {
                        val actualVideoHeight = containerSize.width / videoAspect
                        if (actualVideoHeight * videoZoomScale <= containerSize.height) maxY = 0f
                      } else {
                        val actualVideoWidth = containerSize.height * videoAspect
                        if (actualVideoWidth * videoZoomScale <= containerSize.width) maxX = 0f
                      }
                    }

                    videoOffset = Offset(
                      newOffset.x.coerceIn(-maxX.coerceAtLeast(0f), maxX.coerceAtLeast(0f)),
                      newOffset.y.coerceIn(-maxY.coerceAtLeast(0f), maxY.coerceAtLeast(0f))
                    )
                  } else {
                    videoOffset = Offset.Zero
                  }
                  event.changes.forEach { it.consume() }
                }
              } else if (videoZoomScale > 1f) {
                val change = event.changes.first()
                val panChange = change.position - change.previousPosition
                val maxEdgeSize = 30.dp.toPx()
                val edgeSize = (size.width * 0.2f).coerceAtMost(maxEdgeSize)
                val isEdgeTouch = down.position.x < edgeSize || down.position.x > size.width - edgeSize

                if (!pastTouchSlop) {
                  if (isEdgeTouch && abs(panChange.y) > abs(panChange.x) * 1.5f) {
                    break
                  }
                  if (panChange.getDistance() > touchSlop) {
                    pastTouchSlop = true
                    isInteractingWithZoom = true
                  }
                }

                if (pastTouchSlop && panChange != Offset.Zero) {
                  val newOffset = videoOffset + panChange
                  var maxX = (containerSize.width * (videoZoomScale - 1f)) / 2f
                  var maxY = (containerSize.height * (videoZoomScale - 1f)) / 2f

                  val videoSize = exoPlayer.videoSize
                  if (videoSize.width > 0 && videoSize.height > 0) {
                    val videoAspect = videoSize.width.toFloat() / videoSize.height.toFloat()
                    val screenAspect = containerSize.width.toFloat() / containerSize.height.toFloat()
                    if (videoAspect > screenAspect) {
                      val actualVideoHeight = containerSize.width / videoAspect
                      if (actualVideoHeight * videoZoomScale <= containerSize.height) maxY = 0f
                    } else {
                      val actualVideoWidth = containerSize.height * videoAspect
                      if (actualVideoWidth * videoZoomScale <= containerSize.width) maxX = 0f
                    }
                  }

                  videoOffset = Offset(
                    newOffset.x.coerceIn(-maxX.coerceAtLeast(0f), maxX.coerceAtLeast(0f)),
                    newOffset.y.coerceIn(-maxY.coerceAtLeast(0f), maxY.coerceAtLeast(0f))
                  )
                  change.consume()
                }
              }
            } while (event.changes.any { it.pressed })

            // Snap logic on release with animation
            val videoSize = exoPlayer.videoSize
            if (videoSize.width > 0 && videoSize.height > 0) {
              val videoAspect = videoSize.width.toFloat() / videoSize.height.toFloat()
              val screenAspect = if (containerSize.width > 0) containerSize.width.toFloat() / containerSize.height.toFloat() else 1.777f
              val fitScale = if (videoAspect > screenAspect) {
                containerSize.height / (containerSize.width / videoAspect)
              } else {
                containerSize.width / (containerSize.height * videoAspect)
              }

              var targetScale = videoZoomScale
              var targetOffset = videoOffset

              val distToFit = abs(videoZoomScale - fitScale)
              val distToOriginal = abs(videoZoomScale - 1f)

              if (distToFit < 0.15f && (distToFit < distToOriginal || videoZoomScale > 1.03f)) {
                targetScale = fitScale
                val maxX = (containerSize.width * (targetScale - 1f)) / 2f
                val maxY = (containerSize.height * (targetScale - 1f)) / 2f
                targetOffset = Offset(
                  videoOffset.x.coerceIn(-maxX.coerceAtLeast(0f), maxX.coerceAtLeast(0f)),
                  videoOffset.y.coerceIn(-maxY.coerceAtLeast(0f), maxY.coerceAtLeast(0f))
                )
              } else if (videoZoomScale < 1.08f || videoZoomScale < 1.0f) {
                targetScale = 1.0f
                targetOffset = Offset.Zero
              }

              if (targetScale != videoZoomScale || targetOffset != videoOffset) {
                isInteractingWithZoom = true
                snapJob = scope.launch {
                  val startScale = videoZoomScale
                  val startOffset = videoOffset
                  animate(0f, 1f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { fraction, _ ->
                    videoZoomScale = startScale + (targetScale - startScale) * fraction
                    videoOffset = Offset(
                      startOffset.x + (targetOffset.x - startOffset.x) * fraction,
                      startOffset.y + (targetOffset.y - startOffset.y) * fraction
                    )
                  }
                  isInteractingWithZoom = false
                }
              } else {
                isInteractingWithZoom = false
              }
            } else {
              isInteractingWithZoom = false
            }
          } catch (e: Exception) {
            print(e)
            isInteractingWithZoom = false
          } finally {
            if (snapJob?.isActive != true) {
              isInteractingWithZoom = false
            }
          }
        }
      }
      .pointerInput(isFullScreen, isInPipMode, anyMenuVisible) {
        if (isInPipMode) return@pointerInput
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          if (anyMenuVisible || isFullScreen) return@awaitEachGesture

          val touchSlop = viewConfiguration.touchSlop
          var dragStarted = false
          var dragDeltaY = 0f

          do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            if (event.changes.size > 1) break
            if (isFullScreen) break

            val change = event.changes.first()
            if (change.pressed) {
              dragDeltaY = change.position.y - down.position.y

              if (!dragStarted && abs(dragDeltaY) > touchSlop) {
                if (dragDeltaY > 0) break
                dragStarted = true
              }

              if (dragStarted) {
                val progress = (-dragDeltaY / (size.height * 0.3f)).coerceIn(0f, 1f)
                swipeScale = 1f + progress * 0.3f
                gestureIcon = Icons.Default.Fullscreen
                gestureText = if (progress >= 1f) {
                  context.getString(R.string.release_to_fullscreen)
                } else {
                  context.getString(R.string.swipe_up_to_fullscreen)
                }
                showGestureIndicator = true

                change.consume()
              }
            }
          } while (event.changes.any { it.pressed })

          if (dragStarted) {
            showGestureIndicator = false

            if (-dragDeltaY >= size.height * 0.3f) {
              onFullScreenChange(true)
              swipeScale = 1f
            } else {
              scope.launch {
                val startScale = swipeScale
                animate(
                  0f, 1f,
                  animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                ) { fraction, _ ->
                  swipeScale = 1f + (startScale - 1f) * (1f - fraction)
                }
                swipeScale = 1f
              }
            }
          }
        }
      }
      .pointerInput(volumeGestureEnabled, brightnessGestureEnabled, isInPipMode, videoZoomScale, anyMenuVisible) {
        if (isInPipMode) return@pointerInput
        val activity = findActivity(context)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var volumeAccumulator = 0f
        var brightnessAccumulator = 0f

        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          if (anyMenuVisible || !isFullScreen) return@awaitEachGesture

          val yRatio = down.position.y / size.height
          if (yRatio !in 0.2f..0.8f) return@awaitEachGesture

          var dragStarted = false
          val touchSlop = viewConfiguration.touchSlop

          do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) {
              dragStarted = false
              showGestureIndicator = false
              break
            }
            val maxEdgeSize = 100.dp.toPx()
            val edgeSize = (size.width * 0.2f).coerceAtMost(maxEdgeSize)
            val isEdgeTouch = down.position.x < edgeSize || down.position.x > size.width - edgeSize

            if (event.changes.size > 1 || (videoZoomScale > 1.05f && !isEdgeTouch)) {
              dragStarted = false
              showGestureIndicator = false
              break
            }

            val change = event.changes.first()
            if (change.pressed) {
              val dragAmountY = change.position.y - down.position.y
              if (!dragStarted && abs(dragAmountY) > touchSlop) {
                dragStarted = true
                showGestureIndicator = true
                volumeAccumulator = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                val params = activity?.window?.attributes
                brightnessAccumulator = if (params != null && params.screenBrightness >= 0f) {
                  params.screenBrightness
                } else {
                  // If screenBrightness is -1 (default), try to get from system
                  try {
                    android.provider.Settings.System.getInt(
                      context.contentResolver,
                      android.provider.Settings.System.SCREEN_BRIGHTNESS
                    ) / 255f
                  } catch (e: Exception) {
                    print(e)
                    0.5f
                  }
                }
              }

              if (dragStarted) {
                val deltaY = change.position.y - change.previousPosition.y
                val isLeftSide = down.position.x < size.width / 2

                if (isLeftSide && brightnessGestureEnabled) {
                  activity?.let {
                    brightnessAccumulator -= deltaY / size.height
                    brightnessAccumulator = brightnessAccumulator.coerceIn(0f, 1f)
                    val params = it.window.attributes
                    params.screenBrightness = brightnessAccumulator
                    it.window.attributes = params
                    gestureIcon = Icons.Default.BrightnessLow
                    gestureText = "${(brightnessAccumulator * 100).roundToInt()}%"
                  }
                } else if (!isLeftSide && volumeGestureEnabled) {
                  val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                  val oldVolumeInt = volumeAccumulator.roundToInt().coerceIn(0, maxVolume)
                  // Increase sensitivity slightly: 0.7 of screen height for full volume range
                  volumeAccumulator -= (deltaY / (size.height * 0.7f) * maxVolume)
                  val newVolumeInt = volumeAccumulator.roundToInt().coerceIn(0, maxVolume)

                  if (newVolumeInt != oldVolumeInt) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVolumeInt, 0)
                  }
                  gestureIcon = Icons.AutoMirrored.Filled.VolumeUp
                  // Use volumeAccumulator for smooth percentage display
                  val smoothPercent = (volumeAccumulator.coerceIn(0f, maxVolume.toFloat()) / maxVolume * 100).roundToInt()
                  gestureText = "$smoothPercent%"
                }
                change.consume()
              }
            } else if (dragStarted) {
              // Consume the up event to prevent triggering tap
              change.consume()
            }
          } while (event.changes.any { it.pressed })
          showGestureIndicator = false
        }
      }
      .pointerInput(isInPipMode, isControlsVisible, doubleTapSkipDuration, longPressSpeedValue, videoZoomScale, anyMenuVisible) {
        if (isInPipMode) return@pointerInput
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          if (anyMenuVisible) return@awaitEachGesture
          val initialX = down.position.x
          val initialY = down.position.y
          var longPressTriggered = false
          val touchSlop = viewConfiguration.touchSlop

          val longPressJob = scope.launch {
            delay(500)
            longPressTriggered = true
            if (isControlsVisible) isControlsVisible = false
            originalSpeedBeforeLongPress = playbackSpeed
            exoPlayer.setPlaybackSpeed(longPressSpeedValue)
            isLongPressing = true
          }

          var seekingStarted = false
          var basePositionForSeeking = 0L

          do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) {
              longPressJob.cancel()
              if (isLongPressing) {
                exoPlayer.setPlaybackSpeed(originalSpeedBeforeLongPress)
                isLongPressing = false
              }
              break
            }
            if (event.changes.size > 1) {
              longPressJob.cancel()
              if (isLongPressing) {
                exoPlayer.setPlaybackSpeed(originalSpeedBeforeLongPress)
                isLongPressing = false
              }
            }
            val change = event.changes.first()

            if (!longPressTriggered) {
              val dragDistance = abs(change.position.x - initialX) + abs(change.position.y - initialY)
              if (dragDistance > touchSlop) {
                longPressJob.cancel()
              }
            }

            if (isLongPressing || longPressTriggered) {
              if (isLongPressing) {
                val dragAmountX = change.position.x - initialX
                if (!seekingStarted && abs(dragAmountX) > touchSlop) {
                  seekingStarted = true
                  isDragging = true
                  basePositionForSeeking = exoPlayer.currentPosition
                }

                if (seekingStarted) {
                  val screenWidth = size.width.toFloat()
                  // Swipe across full screen = 2 minutes seek
                  val seekDelta = (dragAmountX / screenWidth * 120000L).toLong()
                  dragTime = (basePositionForSeeking + seekDelta).coerceIn(0, exoPlayer.duration)
                }
              }
              change.consume()
            }
          } while (event.changes.any { it.pressed })

          longPressJob.cancel()
          if (isLongPressing || longPressTriggered) {
            if (isLongPressing) {
              exoPlayer.setPlaybackSpeed(originalSpeedBeforeLongPress)
              isLongPressing = false
              if (isDragging) {
                exoPlayer.seekTo(dragTime)
                currentTime = dragTime
                lastPlaybackPosition = dragTime
                isDragging = false
              }
            }
          }
        }
      }
      .pointerInput(isInPipMode, isControlsVisible, doubleTapSkipDuration, anyMenuVisible) {
        if (isInPipMode) return@pointerInput
        detectTapGestures(
          onTap = {
            if (anyMenuVisible) {
              showEpisodeSideMenu = false
              showServerSideMenu = false
              showSettingsSideMenu = false
              showSettingsBottomSheet = false
              showSpeedMenu = false
              showQualityMenu = false
            } else {
              isControlsVisible = !isControlsVisible
            }
          },
          onDoubleTap = { offset ->
            if (anyMenuVisible) return@detectTapGestures
            if (isControlsVisible) isControlsVisible = false
            val skipMs = doubleTapSkipDuration * 1000L
            if (offset.x < size.width / 2) {
              val newPos = (exoPlayer.currentPosition - skipMs).coerceAtLeast(0)
              exoPlayer.seekTo(newPos)
              currentTime = newPos
              lastPlaybackPosition = newPos
              doubleTapSide = "left"
              doubleTapText = "-${doubleTapSkipDuration}s"
            } else {
              val newPos = (exoPlayer.currentPosition + skipMs).coerceAtMost(exoPlayer.duration)
              exoPlayer.seekTo(newPos)
              currentTime = newPos
              lastPlaybackPosition = newPos
              doubleTapSide = "right"
              doubleTapText = "+${doubleTapSkipDuration}s"
            }
            showDoubleTapIndicator = true
            scope.launch {
              delay(800)
              showDoubleTapIndicator = false
            }
          }
        )
      }
  ) {
    key(screenState.isLandscape && isFullScreen, flagSecureEnabled) {
      AndroidView(
        factory = { ctx ->
          PlayerView(ctx).apply {
            player = exoPlayer
            useController = false
            (videoSurfaceView as? SurfaceView)?.setSecure(flagSecureEnabled)
          }
        },
        modifier = Modifier
          .fillMaxSize()
          .graphicsLayer(
            scaleX = videoZoomScale * swipeScale,
            scaleY = videoZoomScale * swipeScale,
            translationX = videoOffset.x,
            translationY = videoOffset.y
          )
      )
    }
    if (captureSession != null) {
      val captureDensity = LocalDensity.current
      key(captureSession.sessionId) {
        Box(
          modifier = Modifier
            .size(1.dp)
            .clipToBounds()
        ) {
          AndroidView(
            factory = {
              captureSession.detachView()
              captureSession.view
            },
            modifier = Modifier
              .requiredSize(
                with(captureDensity) { 1280f.toDp() },
                with(captureDensity) { 720f.toDp() }
              )
              .alpha(0f)
          )
        }
      }
    }
    if (playerData == null && !poster.isNullOrEmpty()) {
      AsyncImage(
        model = poster,
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop
      )
    }

    Box(modifier = Modifier.fillMaxSize()) {
      PlayerScrims(visible = isControlsVisible && errorMessage == null && !isInPipMode)

      AnimatedVisibility(
        visible = (isControlsVisible || isDragging) && !isInPipMode,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it }
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(
              WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .padding(top = if (isFullScreen) 8.dp else 4.dp)
            .padding(horizontal = 8.dp, vertical = 2.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          IconButton(
            onClick = { if (isFullScreen) onFullScreenChange(false) else onBack() },
            modifier = Modifier.tvFocusScale(scale = 1.08f)
          ) {
            Icon(
              Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(R.string.back),
              tint = Color.White
            )
          }
          Column(
            modifier = Modifier
              .weight(1f)
              .padding(horizontal = 4.dp)
          ) {
            Text(
              text = title,
              color = Color.White,
              style = if (isFullScreen) {
                MaterialTheme.typography.titleMedium
              } else {
                MaterialTheme.typography.bodyMedium
              },
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotEmpty()) {
              Text(
                text = stringResource(id = R.string.episode_label, subtitle),
                color = TextSecondary,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
          IconButton(
            onClick = {
              reloadStream(currentTime, manual = true)
            },
            modifier = Modifier.tvFocusScale(scale = 1.08f)
          ) { Icon(Icons.Default.Refresh, null, tint = Color.White) }
//          IconButton(
//            onClick = {
//              val router = MediaRouter.getInstance(context)
//              val route = router.selectedRoute
//
//              if (!route.isDefault) {
//                MediaRouteControllerDialog(context).show()
//              } else {
//                MediaRouteChooserDialog(context).show()
//              }
//            }
//          ) {
//            Icon(Icons.Default.Cast, "Cast", tint = Color.White)
//          }
          IconButton(
            onClick = {
              if (isFullScreen) {
                showSettingsSideMenu = true
              } else {
                showSettingsBottomSheet = true
              }
              isControlsVisible = false
            },
            modifier = Modifier.tvFocusScale(scale = 1.08f)
          ) {
            Icon(
              Icons.Default.Settings,
              contentDescription = stringResource(R.string.settings),
              tint = Color.White
            )
          }
        }
      }

      if (errorMessage != null && !isInPipMode) {
        PlayerErrorCard(
          message = errorMessage,
          onRetry = { reloadStream(currentTime, manual = true) },
          modifier = Modifier.align(Alignment.Center)
        )
      } else {
        if (showLoading && !isInPipMode) {
          PlayerLoadingIndicator(
            onPause = { exoPlayer.pause() },
            modifier = Modifier.align(Alignment.Center)
          )
        }
        PlayerCenterControls(
          visible = (isControlsVisible || isDragging) && !isInPipMode,
          isPlaying = isPlaying,
          showPlayButton = !showLoading,
          enabled = playerData != null,
          onRewind = {
            exoPlayer.seekTo((exoPlayer.currentPosition - 10000).coerceAtLeast(0))
          },
          onTogglePlay = { if (isPlaying) exoPlayer.pause() else exoPlayer.play() },
          onForward = {
            exoPlayer.seekTo(
              (exoPlayer.currentPosition + 10000).coerceAtMost(exoPlayer.duration)
            )
          },
          modifier = Modifier.align(Alignment.Center)
        )
      }

      if (isDragging) {
        PlayerDragTimeLabel(
          timeMs = dragTime,
          modifier = Modifier.align(Alignment.Center)
        )
      }

      if (showGestureIndicator) {
        GestureIndicator(
          icon = gestureIcon,
          text = gestureText,
          modifier = Modifier.align(Alignment.Center)
        )
      }

      if (showDoubleTapIndicator) {
        DoubleTapIndicator(
          side = doubleTapSide,
          text = doubleTapText,
          modifier = Modifier.align(
            if (doubleTapSide == "left") Alignment.CenterStart else Alignment.CenterEnd
          )
        )
      }

      if ((isLongPressing || (videoZoomScale > 1.01f && isInteractingWithZoom)) && !isDragging) {
        PlayerZoomBadge(
          isLongPressing = isLongPressing,
          longPressSpeed = longPressSpeedValue,
          zoomScale = videoZoomScale,
          videoWidth = exoPlayer.videoSize.width,
          videoHeight = exoPlayer.videoSize.height,
          containerSize = containerSize,
          isFullScreen = isFullScreen,
          modifier = Modifier.align(Alignment.TopCenter)
        )
      }

      if (showSkipNotification) {
        SkipNotification(
          text = skipNotificationText,
          secondsRemaining = skipRemainingSeconds,
          onSkip = {
            exoPlayer.seekTo(skipTargetTime.toLong())
            showSkipNotification = false
          },
          onClose = { showSkipNotification = false },
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(
              WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End)
            )
            .padding(
              end = if (isFullScreen) 24.dp else 16.dp,
              bottom = if (isFullScreen) 32.dp else 24.dp
            )
        )
      }

      if (showNotification) {
        PlayerNotificationPill(
          text = notificationText,
          icon = notificationIcon,
          clickable = isNotificationClickable,
          onClick = {
            showNotification = false
            isNotificationClickable = false
            isAutoNexting = false
            onNextEpisode()
          },
          modifier = Modifier
            .align(Alignment.TopCenter)
            .windowInsetsPadding(
              WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .padding(top = if (isFullScreen) 12.dp else 16.dp)
        )
      }

      PlayerBottomBar(
        visible = (isControlsVisible || isSeeking) && errorMessage == null && !isInPipMode,
        isFullScreen = isFullScreen,
        showPositionRow = isControlsVisible || isDragging,
        positionMs = if (isDragging) dragTime else currentTime,
        durationMs = duration,
        bufferedMs = bufferedPosition,
        introRange = introRange,
        outroRange = outroRange,
        isDragging = isDragging,
        onDrag = {
          isDragging = true
          dragTime = it
        },
        onDragFinished = {
          exoPlayer.seekTo(dragTime)
          // Keep the label on the seek target until the sampler catches up,
          // instead of flashing the old position.
          currentTime = dragTime
          lastPlaybackPosition = dragTime
          isDragging = false
        },
        onFullScreenToggle = { onFullScreenChange(!isFullScreen) },
        onAiSummary = { onAiSummary(exoPlayer.currentPosition) },
        onNextEpisode = onNextEpisode,
        onOpenEpisodes = {
          showEpisodeSideMenu = true
          isControlsVisible = false
        },
        onOpenServers = {
          showServerSideMenu = true
          isControlsVisible = false
        },
        playbackSpeed = playbackSpeed,
        onSpeedChange = { exoPlayer.setPlaybackSpeed(it) },
        qualities = availableQualities,
        selectedQuality = selectedQualityLabel,
        onQualitySelected = { quality -> applyQuality(quality) }
      )

      PlayerEpisodeSideMenu(
        visible = showEpisodeSideMenu,
        onDismiss = { showEpisodeSideMenu = false },
        displaySeasons = displaySeasons,
        activeDisplaySeasonId = activeDisplaySeasonId,
        episodes = episodes,
        currentEpisodeId = currentEpisode?.id,
        onSeasonSelected = onSeasonSelected,
        onEpisodeSelected = { chapter, seasonId ->
          onEpisodeSelected(chapter, seasonId)
          showEpisodeSideMenu = false
        },
        chapterProgress = chapterProgress,
        isLoading = isEpisodesLoading,
        isLocalProgress = isLocalOnly
      )
      PlayerServerSideMenu(
        visible = showServerSideMenu,
        onDismiss = { showServerSideMenu = false },
        servers = servers,
        currentServer = currentServer,
        onServerSelected = onServerSelected
      )
      PlayerSettingsSideMenu(
        visible = showSettingsSideMenu,
        state = settingsState,
        actions = settingsActions
      )
    }
    PlayerSettingsBottomSheet(
      visible = showSettingsBottomSheet,
      state = settingsState,
      actions = settingsActions,
      settingsSubMenu = settingsSubMenu,
      onSubMenuChange = { settingsSubMenu = it }
    )
  }
}

/** HTTP statuses produced when a signed media URL is no longer valid. */
private val EXPIRED_STREAM_HTTP_CODES = setOf(401, 403, 404, 410)

/**
 * True when the stream decrypted to bytes that are not a media
 * container, i.e. the AES seg-keys were rejected by the edge (a
 * degraded session) and segments came back as garbage. ExoPlayer
 * reports this as a parser failure, never as an HTTP error.
 */
private fun PlaybackException.isCorruptStreamError(): Boolean = errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED

/**
 * Remembers the live-capture session for a capture stream and keeps it
 * attached while the player is composed. Kept out of the entry composable
 * so the entry function stays under ART's bytecode-verifier size limit.
 */
private fun openExternalWatch(context: Context, url: String) {
  if (url.isBlank()) return
  val uri = android.net.Uri.parse(url)
  val chromeIntent = Intent(Intent.ACTION_VIEW, uri).apply {
    setPackage("com.android.chrome")
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
  val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
  val launchedChrome = runCatching { context.startActivity(chromeIntent) }.isSuccess
  if (!launchedChrome) runCatching { context.startActivity(fallbackIntent) }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun rememberCaptureSession(playerData: git.shin.animevsub.data.model.PlayerData?): LiveMediaCapture? {
  val session = remember(playerData?.link, playerData?.type) {
    if (playerData?.type?.lowercase() == "capture") {
      LiveMediaCapture.findFromUri(playerData.link)
    } else {
      null
    }
  }
  LaunchedEffect(session) {
    session?.onViewAttached()
  }
  DisposableEffect(session) {
    onDispose {
      session?.release()
    }
  }
  return session
}

/** Data source for the player: the capture session's local source or the
 *  regular HTTP stack. Extracted to keep the entry composable small. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildPlayerDataSourceFactory(
  playerConfig: PlayerConfig,
  playerData: git.shin.animevsub.data.model.PlayerData,
  captureSession: LiveMediaCapture?,
  context: android.content.Context
): DataSource.Factory {
  if (captureSession != null) return captureSession.dataSourceFactory()
  val httpDataSourceFactory =
    if (
      playerConfig.segmentUrlInterceptor != null ||
      playerConfig.segmentDataInterceptor != null ||
      playerConfig.callFactory != null
    ) {
      TransformableDataSourceFactory(
        server = playerConfig.server,
        playerData = playerConfig.playerData,
        urlInterceptor = playerConfig.segmentUrlInterceptor,
        dataInterceptor = playerConfig.segmentDataInterceptor,
        defaultRequestProperties = (playerData.headers ?: emptyMap()).toMutableMap(),
        callFactory = playerConfig.callFactory
      )
    } else {
      DefaultHttpDataSource.Factory().setDefaultRequestProperties(playerData.headers ?: emptyMap())
    }
  return DefaultDataSource.Factory(context, httpDataSourceFactory)
}

/**
 * Media source for an HLS stream, including the live-capture session's
 * locally rebuilt playlist. Kept out of the composable so the entry
 * function stays under ART's bytecode-verifier size limit.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildHlsMediaSource(
  captureSession: LiveMediaCapture?,
  dataSourceFactory: DataSource.Factory,
  uri: android.net.Uri
): HlsMediaSource = if (captureSession != null) {
  captureSession.hlsMediaSource(uri.toString())
} else {
  HlsMediaSource.Factory(dataSourceFactory).createMediaSource(MediaItem.fromUri(uri))
}

/**
 * True when the failure looks like an expired signed URL rather than a
 * decoding or connectivity problem.
 */
private fun PlaybackException.isExpiredStreamError(): Boolean {
  if (
    errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
    errorCode != PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
  ) {
    return false
  }

  var cause: Throwable? = cause
  while (cause != null) {
    if (cause is HttpDataSource.InvalidResponseCodeException) {
      return cause.responseCode in EXPIRED_STREAM_HTTP_CODES
    }
    cause = cause.cause
  }
  return errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
}
