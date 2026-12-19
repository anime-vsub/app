package git.shin.animevsub.ui.components.player

import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import git.shin.animevsub.R
import git.shin.animevsub.data.model.ChapterInfo
import git.shin.animevsub.data.model.DisplaySeason
import git.shin.animevsub.data.model.ServerInfo
import git.shin.animevsub.data.model.WatchProgress
import git.shin.animevsub.ui.components.player.settings.SettingsBottomSheetContent
import git.shin.animevsub.ui.components.player.settings.SettingsSideMenuContent
import git.shin.animevsub.ui.theme.DarkSurface
import git.shin.animevsub.ui.theme.TextPrimary

/**
 * Side-menu and bottom-sheet scaffolding for the player.
 *
 * Kept out of `VideoPlayer` because that composable already sits close to the
 * size limit where ART's verifier rejects the method on debug builds.
 */
@Composable
internal fun PlayerEpisodeSideMenu(
  visible: Boolean,
  onDismiss: () -> Unit,
  displaySeasons: List<DisplaySeason>,
  activeDisplaySeasonId: String,
  episodes: List<ChapterInfo>,
  currentEpisodeId: String?,
  onSeasonSelected: (String) -> Unit,
  onEpisodeSelected: (ChapterInfo, String) -> Unit,
  chapterProgress: Map<String, WatchProgress>,
  isLoading: Boolean,
  isLocalProgress: Boolean
) {
  PlayerSideMenu(visible = visible, onDismiss = onDismiss) {
    EpisodeSelectorContent(
      displaySeasons = displaySeasons,
      activeDisplaySeasonId = activeDisplaySeasonId,
      episodes = episodes,
      currentEpisodeId = currentEpisodeId,
      onSeasonClick = onSeasonSelected,
      onChapterClick = { chapter, seasonId -> onEpisodeSelected(chapter, seasonId) },
      chapterProgress = chapterProgress,
      isSideMenu = true,
      onClose = onDismiss,
      isLoading = isLoading,
      isLocalProgress = isLocalProgress
    )
  }
}

@Composable
internal fun PlayerServerSideMenu(
  visible: Boolean,
  onDismiss: () -> Unit,
  servers: List<ServerInfo>,
  currentServer: ServerInfo?,
  onServerSelected: (ServerInfo) -> Unit
) {
  PlayerSideMenu(
    visible = visible,
    onDismiss = onDismiss,
    title = stringResource(R.string.server_label)
  ) {
    ServerSelectorContent(
      servers = servers,
      currentServer = currentServer,
      onServerClick = { onServerSelected(it); onDismiss() }
    )
  }
}

/** Shared settings values so both the side menu and sheet stay in sync. */
internal data class PlayerSettingsState(
  val servers: List<ServerInfo>,
  val currentServer: ServerInfo?,
  val qualities: List<String>,
  val currentQuality: String,
  val playbackSpeed: Float,
  val volumeGestureEnabled: Boolean,
  val brightnessGestureEnabled: Boolean,
  val autoSkipEnabled: Boolean,
  val autoNextEnabled: Boolean,
  val doubleTapSkipDuration: Int,
  val longPressSpeed: Float,
  val syncMode: Int,
  val sleepTimerMinutes: Int,
  val pauseAfterCurrentEpisode: Boolean,
  val sleepTimerRemainingSeconds: Long
)

/** Callbacks for [PlayerSettingsState]; kept together to avoid long signatures. */
internal class PlayerSettingsActions(
  val onServerSelected: (ServerInfo) -> Unit = {},
  val onQualitySelected: (String) -> Unit = {},
  val onSpeedSelected: (Float) -> Unit = {},
  val onVolumeGestureToggle: (Boolean) -> Unit = {},
  val onBrightnessGestureToggle: (Boolean) -> Unit = {},
  val onAutoSkipToggle: (Boolean) -> Unit = {},
  val onAutoNextToggle: (Boolean) -> Unit = {},
  val onDoubleTapSkipChange: (Int) -> Unit = {},
  val onLongPressSpeedChange: (Float) -> Unit = {},
  val onSyncModeChange: (Int) -> Unit = {},
  val onSleepTimerChange: (Int) -> Unit = {},
  val onPauseAfterCurrentEpisodeChange: (Boolean) -> Unit = {},
  val onAiSummary: () -> Unit = {},
  val onDismiss: () -> Unit = {}
)

@Composable
internal fun PlayerSettingsSideMenu(
  visible: Boolean,
  state: PlayerSettingsState,
  actions: PlayerSettingsActions
) {
  PlayerSideMenu(
    visible = visible,
    onDismiss = actions.onDismiss,
    title = stringResource(R.string.settings)
  ) {
    SettingsSideMenuContent(
      servers = state.servers,
      currentServer = state.currentServer,
      onServerSelected = actions.onServerSelected,
      qualities = state.qualities,
      currentQuality = state.currentQuality,
      onQualitySelected = actions.onQualitySelected,
      speeds = playerSpeedOptions,
      currentSpeed = state.playbackSpeed,
      onSpeedSelected = actions.onSpeedSelected,
      volumeGestureEnabled = state.volumeGestureEnabled,
      onVolumeGestureToggle = actions.onVolumeGestureToggle,
      brightnessGestureEnabled = state.brightnessGestureEnabled,
      onBrightnessGestureToggle = actions.onBrightnessGestureToggle,
      autoSkipEnabled = state.autoSkipEnabled,
      onAutoSkipToggle = actions.onAutoSkipToggle,
      autoNextEnabled = state.autoNextEnabled,
      onAutoNextToggle = actions.onAutoNextToggle,
      doubleTapSkipDuration = state.doubleTapSkipDuration,
      onDoubleTapSkipDurationChange = actions.onDoubleTapSkipChange,
      longPressSpeed = state.longPressSpeed,
      onLongPressSpeedChange = actions.onLongPressSpeedChange,
      syncMode = state.syncMode,
      onSyncModeChange = actions.onSyncModeChange,
      sleepTimerMinutes = state.sleepTimerMinutes,
      onSleepTimerChange = actions.onSleepTimerChange,
      pauseAfterCurrentEpisode = state.pauseAfterCurrentEpisode,
      onPauseAfterCurrentEpisodeChange = actions.onPauseAfterCurrentEpisodeChange,
      sleepTimerRemainingSeconds = state.sleepTimerRemainingSeconds,
      onAiSummary = actions.onAiSummary
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerSettingsBottomSheet(
  visible: Boolean,
  state: PlayerSettingsState,
  actions: PlayerSettingsActions,
  settingsSubMenu: String?,
  onSubMenuChange: (String?) -> Unit
) {
  if (!visible) return
  ModalBottomSheet(
    onDismissRequest = actions.onDismiss,
    sheetState = rememberModalBottomSheetState(),
    containerColor = DarkSurface,
    contentColor = TextPrimary,
    dragHandle = {
      BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.35f))
    }
  ) {
    SettingsBottomSheetContent(
      settingsSubMenu = settingsSubMenu,
      onSubMenuChange = onSubMenuChange,
      servers = state.servers,
      currentServer = state.currentServer,
      onServerSelected = actions.onServerSelected,
      availableQualities = state.qualities,
      selectedQualityLabel = state.currentQuality,
      onQualitySelected = actions.onQualitySelected,
      speeds = playerSpeedOptions,
      playbackSpeed = state.playbackSpeed,
      onSpeedSelected = actions.onSpeedSelected,
      volumeGestureEnabled = state.volumeGestureEnabled,
      onVolumeGestureToggle = actions.onVolumeGestureToggle,
      brightnessGestureEnabled = state.brightnessGestureEnabled,
      onBrightnessGestureToggle = actions.onBrightnessGestureToggle,
      autoSkipEnabled = state.autoSkipEnabled,
      onAutoSkipToggle = actions.onAutoSkipToggle,
      autoNextEnabled = state.autoNextEnabled,
      onAutoNextToggle = actions.onAutoNextToggle,
      doubleTapSkipDuration = state.doubleTapSkipDuration,
      onDoubleTapSkipDurationChange = actions.onDoubleTapSkipChange,
      longPressSpeed = state.longPressSpeed,
      onLongPressSpeedChange = actions.onLongPressSpeedChange,
      syncMode = state.syncMode,
      onSyncModeChange = actions.onSyncModeChange,
      sleepTimerMinutes = state.sleepTimerMinutes,
      onSleepTimerChange = actions.onSleepTimerChange,
      pauseAfterCurrentEpisode = state.pauseAfterCurrentEpisode,
      onPauseAfterCurrentEpisodeChange = actions.onPauseAfterCurrentEpisodeChange,
      sleepTimerRemainingSeconds = state.sleepTimerRemainingSeconds,
      onAiSummary = actions.onAiSummary,
      onDismiss = actions.onDismiss
    )
  }
}
