package git.shin.animevsub.ui.screens.detail

import androidx.lifecycle.SavedStateHandle
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import git.shin.animevsub.data.local.PreferencesManager
import git.shin.animevsub.data.model.AnimeDetail
import git.shin.animevsub.data.model.ChapterData
import git.shin.animevsub.data.model.ChapterInfo
import git.shin.animevsub.data.model.Comment
import git.shin.animevsub.data.model.DisplaySeason
import git.shin.animevsub.data.model.DoubleRange
import git.shin.animevsub.data.model.FilterOption
import git.shin.animevsub.data.model.PlayerConfig
import git.shin.animevsub.data.model.Season
import git.shin.animevsub.data.model.ServerInfo
import git.shin.animevsub.data.model.Trigger
import git.shin.animevsub.data.model.VoteType
import git.shin.animevsub.data.model.WatchProgress
import git.shin.animevsub.data.remote.api_hidden.DegradedEdgeException
import git.shin.animevsub.data.remote.api_hidden.ProfileBlockedException
import git.shin.animevsub.data.repository.AnimeRepository
import git.shin.animevsub.data.repository.PlaylistRepository
import git.shin.animevsub.utils.CloudflareManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

enum class ChatMode {
  RECAP,
  SUMMARY
}

data class DetailUiState(
  val isLoading: Boolean = true,
  val isRefreshing: Boolean = false,
  val detail: AnimeDetail? = null,
  val chapterData: ChapterData? = null,
  val isChaptersLoading: Boolean = false,
  val chaptersError: String? = null,
  val error: String? = null,
  val animeId: String = "",
  val initialChapterId: String? = null,
  // Player state
  val isPlayerLoading: Boolean = false,
  val playerConfig: PlayerConfig? = null,
  val playerError: String? = null,
  val currentChapter: ChapterInfo? = null,
  val servers: List<ServerInfo> = emptyList(),
  val currentServer: ServerInfo? = null,
  val isServersLoading: Boolean = false,
  val previousHadMultipleServers: Boolean = false,
  val autoNext: Boolean = PreferencesManager.DEFAULT_AUTO_NEXT,
  val autoSkip: Boolean = PreferencesManager.DEFAULT_AUTO_SKIP,
  val introRange: DoubleRange? = null,
  val outroRange: DoubleRange? = null,
  val episodeNameFromApi: String? = null,
  val lastProgress: Long = 0,
  val chapterProgress: Map<String, WatchProgress> = emptyMap(),

  /**
   * The actual season ID from the API (Real ID).
   * Used for: Fetching data from API, managing Cache (chapterCache).
   * This value is always the original ID from the server (e.g., "movie-123").
   */
  val currentSeasonId: String = "",

  val displaySeasons: List<DisplaySeason> = emptyList(),

  /**
   * The currently selected ID for display in the UI (UI ID).
   * Used for: Highlighting the selected tab, determining the displayed chapter range (max 30),
   * and acting as a key for maintaining separate scroll states for each group of chapters.
   * Can be a virtual ID (e.g., "movie-123_30").
   */
  val activeDisplaySeasonId: String = "",

  val chapterCounts: Map<String, Int> = emptyMap(),
  val isFollowed: Boolean = false,
  val isFollowLoading: Boolean = false,

  // User state
  val currentUser: git.shin.animevsub.data.model.User? = null,

  // Comments state
  val comments: List<Comment> = emptyList(),
  val totalComments: Int = 0,
  val isCommentsLoading: Boolean = false,
  val hasMoreComments: Boolean = false,
  val commentsOffset: Int = 0,
  val commentSort: FilterOption? = null,
  val commentSortOptions: List<FilterOption> = emptyList(),
  val replies: Map<String, List<Comment>> = emptyMap(),
  val repliesOffset: Map<String, Int> = emptyMap(),
  val repliesHasMore: Map<String, Boolean> = emptyMap(),
  val isPostingComment: Boolean = false,
  val commentError: String? = null,
  /** 0: Full, 1: Uploadcomment Only, 2: Disabled */
  val syncMode: Int = 0,
  /** Sleep timer in minutes, 0 means disabled */
  val sleepTimerMinutes: Int = 0,
  /** Remaining seconds until sleep timer triggers */
  val sleepTimerRemainingSeconds: Long = 0,
  /** Whether to pause after current episode */
  val pauseAfterCurrentEpisode: Boolean = false,
  // Reminders
  val showBreakReminder: Boolean = false,
  val showBedtimeReminder: Boolean = false,
  val wasPlayingBeforeReminder: Boolean = false,
  val aiRecap: String? = null,
  val isRecapLoading: Boolean = false,
  val recapError: String? = null,
  val aiEpisodeSummary: String? = null,
  val isAiSummaryLoading: Boolean = false,
  val aiSummaryError: String? = null,

  // AI Chat state
  val recapChatMessages: List<git.shin.animevsub.data.repository.ChatMessage> = emptyList(),
  val recapChatSuggestedQuestions: List<String> = emptyList(),
  val summaryChatMessages: List<git.shin.animevsub.data.repository.ChatMessage> = emptyList(),
  val summaryChatSuggestedQuestions: List<String> = emptyList(),
  val isAiChatLoading: Boolean = false,
  val aiChatError: String? = null,
  val aiChatMode: ChatMode = ChatMode.RECAP
) {
  val currentChapIndex: Int
    get() {
      if (currentChapter == null || chapterData == null) return -1
      return chapterData.chaps.indexOfFirst { it.id == currentChapter.id }
    }

  /** Local-only progress (magenta) applies only when logged in with sync disabled. */
  val isLocalProgress: Boolean
    get() = currentUser != null && syncMode == 2
}

@HiltViewModel
class DetailViewModel @Inject constructor(
  private val repository: AnimeRepository,
  private val playlistRepository: PlaylistRepository,
  private val geminiRepository: git.shin.animevsub.data.repository.GeminiRepository,
  private val preferencesManager: git.shin.animevsub.data.local.PreferencesManager,
  private val savedStateHandle: SavedStateHandle
) : ViewModel() {

  private val _uiState = MutableStateFlow(DetailUiState())
  val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

  private val chapterCache = mutableMapOf<String, ChapterData>()
  private val detailCache = mutableMapOf<String, AnimeDetail>()
  private var sleepTimerJob: Job? = null
  private var breakReminderJob: Job? = null

  companion object {
    private const val MAX_AI_CHAT_MESSAGES = 50
    private const val DETAIL_LOAD_TIMEOUT_MS = 45_000L
    private const val CHAPTER_LOAD_TIMEOUT_MS = 45_000L
    private const val INITIAL_CHAPTER_LOOKUP_TIMEOUT_MS = 5_000L
    private const val SERVER_LOAD_TIMEOUT_MS = 30_000L

    // Outer ceiling for the whole player-link flow. The inner
    // fallbacks (impersonated fetch -> OkHttp -> headless WebView
    // render harvest, up to ~45s for the render alone) can exceed
    // this on a cold Cloudflare challenge, so the inner network
    // calls run under a longer budget and the outer timeout only
    // guards against a truly wedged pipeline.
    private const val PLAYER_LINK_TIMEOUT_MS = 90_000L

    // Inner transports keep their own bounded slices inside
    // AnimeApiCore (impersonated fetch, OkHttp rotation, WebView
    // render harvest); the outer ceiling above only needs to
    // exceed their sum in the worst case so a slow-but-progressing
    // fallback is not cancelled mid-flight.
    private const val LOCAL_SYNC_INTERVAL_MS = 5_000L
    private const val PLAYBACK_TIMEOUT_MESSAGE = "Playback timed out"

    /**
     * True when [this] (or anything it wraps) says the edge only served
     * an embed-only degraded player page. The repository wraps API
     * failures in `Result`, so the cause has to be walked.
     */
    /** True when the mirror returned a player page without a session. */
    private fun Throwable.isUnusablePlayerPage(): Boolean {
      var current: Throwable? = this
      while (current != null) {
        val message = current.message.orEmpty()
        if (message.startsWith("Can't find id or sid")) return true
        current = current.cause
      }
      return false
    }

    private fun Throwable.isDegradedEdgeFailure(): Boolean {
      var current: Throwable? = this
      while (current != null) {
        if (current is DegradedEdgeException || current is ProfileBlockedException) return true
        current = current.cause
      }
      return false
    }
  }
  private var bedtimeReminderJob: Job? = null
  private var isPlayerPlaying = false
  private var breakReminderTargetTime: Long = 0

  init {
    val animeId = savedStateHandle.get<String>("animeId") ?: ""
    val chapterId = savedStateHandle.get<String>("chapterId")
    _uiState.update {
      it.copy(
        animeId = animeId,
        initialChapterId = chapterId,
        currentSeasonId = animeId,
        activeDisplaySeasonId = animeId
      )
    }
    loadDetail(animeId, chapterId)

    viewModelScope.launch {
      repository.user.collect { user ->
        _uiState.update { it.copy(currentUser = user) }
      }
    }

    viewModelScope.launch {
      val autoNext = repository.autoNext.first()
      val autoSkip = repository.autoSkip.first()
      _uiState.update {
        it.copy(
          autoNext = autoNext,
          autoSkip = autoSkip
        )
      }
    }

    loadCommentSortOptions()
    startReminders()
  }

  private fun startReminders() {
    viewModelScope.launch {
      repository.breakReminderEnabled.collect { enabled ->
        if (enabled) {
          startBreakReminder()
        } else {
          breakReminderJob?.cancel()
          breakReminderJob = null
        }
      }
    }
    viewModelScope.launch {
      repository.bedtimeReminderEnabled.collect { enabled ->
        if (enabled) {
          startBedtimeReminder()
        } else {
          bedtimeReminderJob?.cancel()
          bedtimeReminderJob = null
        }
      }
    }
  }

  private fun startBreakReminder() {
    breakReminderJob?.cancel()
    breakReminderJob = viewModelScope.launch {
      val interval = repository.breakReminderInterval.first()
      breakReminderTargetTime = System.currentTimeMillis() + interval * 60 * 1000L

      while (isActive) {
        val remaining = breakReminderTargetTime - System.currentTimeMillis()
        if (remaining <= 0) {
          val waitFinish = repository.bedtimeReminderWaitFinish.first()
          if (!waitFinish) {
            _uiState.update {
              it.copy(
                showBreakReminder = true,
                wasPlayingBeforeReminder = isPlayerPlaying
              )
            }
            _uiEffect.emit(DetailUiEffect.PausePlayer)
          }
          break
        }
        delay(60000) // Check every minute
      }
    }
  }

  private fun startBedtimeReminder() {
    bedtimeReminderJob?.cancel()
    bedtimeReminderJob = viewModelScope.launch {
      while (isActive) {
        val startTime = repository.bedtimeReminderStartTime.first()
        val endTime = repository.bedtimeReminderEndTime.first()
        val waitFinish = repository.bedtimeReminderWaitFinish.first()

        val now = java.util.Calendar.getInstance()
        val currentMinutes = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)

        val isBedtime = if (startTime < endTime) {
          currentMinutes in startTime until endTime
        } else {
          currentMinutes >= startTime || currentMinutes < endTime
        }

        if (isBedtime) {
          if (!waitFinish) {
            _uiState.update {
              it.copy(
                showBedtimeReminder = true,
                wasPlayingBeforeReminder = isPlayerPlaying
              )
            }
            _uiEffect.emit(DetailUiEffect.PausePlayer)
          }
        }
        delay(60000) // Check every minute is fine for bedtime
      }
    }
  }

  fun dismissBreakReminder() {
    val wasPlaying = _uiState.value.wasPlayingBeforeReminder
    _uiState.update { it.copy(showBreakReminder = false) }
    if (wasPlaying) {
      viewModelScope.launch { _uiEffect.emit(DetailUiEffect.ResumePlayer) }
    }
    startBreakReminder()
  }

  fun dismissBedtimeReminder() {
    val wasPlaying = _uiState.value.wasPlayingBeforeReminder
    _uiState.update { it.copy(showBedtimeReminder = false) }
    if (wasPlaying) {
      viewModelScope.launch { _uiEffect.emit(DetailUiEffect.ResumePlayer) }
    }
  }

  private fun loadCommentSortOptions() {
    viewModelScope.launch {
      repository.getCommentSortOptions().onSuccess { options ->
        _uiState.update {
          it.copy(
            commentSortOptions = options,
            commentSort = options.firstOrNull()
          )
        }
      }
    }
  }

  /**
   * Switches between Seasons (or Virtual Seasons).
   * Updates activeDisplaySeasonId for UI selection and chapter range.
   */
  fun setActiveDisplaySeason(id: String) {
    val displaySeason = _uiState.value.displaySeasons.find { it.id == id } ?: return
    _uiState.update {
      it.copy(
        activeDisplaySeasonId = id,
        currentSeasonId = displaySeason.realId // Always keep real ID for loading data
      )
    }
    loadChaptersOnly(displaySeason.realId)
  }

  private fun updateChapterCount(seasonId: String, count: Int) {
    _uiState.update {
      it.copy(chapterCounts = it.chapterCounts + (seasonId to count))
    }
    updateDisplaySeasons()
  }

  /**
   * Split seasons with > 30 chapters into "Virtual Seasons" for better UX.
   */
  private fun updateDisplaySeasons() {
    val detail = _uiState.value.detail ?: return
    val counts = _uiState.value.chapterCounts

    val newList = mutableListOf<DisplaySeason>()
    detail.season.forEach { realSeason: Season ->
      val count = counts[realSeason.id]
      if (count != null && count > 30) {
        // Split into 30-chapter segments
        for (i in 0 until count step 30) {
          val end = (i + 30).coerceAtMost(count)
          val id = "${realSeason.id}_$i" // Create virtual ID based on start offset
          newList.add(
            DisplaySeason(
              id = id,
              realId = realSeason.id,
              name = "${realSeason.name} (${i + 1}-$end)",
              range = i until end,
              isVirtual = true
            )
          )
        }
      } else {
        // Keep as is if few chapters
        newList.add(
          DisplaySeason(
            id = realSeason.id,
            realId = realSeason.id,
            name = realSeason.name,
            range = null,
            isVirtual = false
          )
        )
      }
    }

    _uiState.update { state ->
      var activeId = state.activeDisplaySeasonId
      // If current active ID is no longer valid, automatically select the best match
      if (activeId.isEmpty() || newList.none { it.id == activeId }) {
        activeId = newList.find { it.realId == state.currentSeasonId }?.id
          ?: newList.firstOrNull()?.id ?: ""
      }
      state.copy(displaySeasons = newList, activeDisplaySeasonId = activeId)
    }
  }

  fun loadChaptersOnly(seasonId: String) {
    _uiState.update {
      it.copy(
        currentSeasonId = seasonId,
        isChaptersLoading = !chapterCache.containsKey(seasonId),
        chaptersError = null
      )
    }

    chapterCache[seasonId]?.let { cachedChapters ->
      _uiState.update { it.copy(chapterData = cachedChapters, isChaptersLoading = false) }
      updateChapterCount(seasonId, cachedChapters.chaps.size)
      loadAllChapterProgress(seasonId)
    } ?: run {
      viewModelScope.launch {
        val result = withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) {
          repository.getChapters(seasonId)
        } ?: Result.failure(Exception("Chapter load timed out"))

        result
          .onSuccess { chapterData ->
            chapterCache[seasonId] = chapterData
            _uiState.update { it.copy(chapterData = chapterData, isChaptersLoading = false) }
            updateChapterCount(seasonId, chapterData.chaps.size)
            loadAllChapterProgress(seasonId)
          }
          .onFailure { e ->
            _uiState.update { it.copy(isChaptersLoading = false, chaptersError = e.message) }
          }
      }
    }
  }

  private fun canPlayNext(): Boolean {
    val state = _uiState.value
    val detail = state.detail ?: return false
    val currentAnimeId = state.animeId
    val data = chapterCache[currentAnimeId] ?: return false // yeah sure if current anime not exists cache then it function never called
    val currentChapterId = state.currentChapter?.id ?: return false
    val currentIndex = data.chaps.indexOfFirst { it.id == currentChapterId }

    if (currentIndex != -1 && currentIndex + 1 < data.chaps.size) {
      return true
    }

    val currentSeasonIdx = detail.season.indexOfFirst { it.id == currentAnimeId }
    return currentSeasonIdx != -1 && currentSeasonIdx + 1 < detail.season.size
  }

  fun loadDetail(
    animeId: String,
    targetChapterId: String? = null,
    isSwitchingSeason: Boolean = false
  ) {
    val memDetail = detailCache[animeId]
    val memChapters = chapterCache[animeId]
    _uiState.update {
      it.copy(
        animeId = animeId,
        currentSeasonId = animeId,
        isLoading = memDetail == null,
        isChaptersLoading = memChapters == null,
        error = null,
        chaptersError = null
      )
    }

    viewModelScope.launch {
      val mode = repository.getSyncMode(animeId)
      if (_uiState.value.animeId == animeId) {
        _uiState.update { it.copy(syncMode = mode) }
      }
    }

    // Detail: render cache immediately, then revalidate in background.
    if (memDetail != null) {
      applyDetail(memDetail)
    } else {
      viewModelScope.launch {
        val cached = repository.getCachedDetail(animeId) ?: return@launch
        detailCache[animeId] = cached
        if (_uiState.value.animeId == animeId) applyDetail(cached)
      }
    }

    viewModelScope.launch {
      val result = withTimeoutOrNull(DETAIL_LOAD_TIMEOUT_MS) {
        repository.getAnimeDetail(animeId)
      } ?: Result.failure(Exception("Detail load timed out"))

      result
        .onSuccess { detail ->
          detailCache[animeId] = detail
          repository.cacheDetail(animeId, detail)
          if (_uiState.value.animeId == animeId) applyDetail(detail)
        }
        .onFailure { e ->
          _uiState.update {
            if (it.animeId == animeId && it.detail == null) {
              it.copy(isLoading = false, error = e.message)
            } else {
              it.copy(isLoading = false)
            }
          }
        }
    }

    // Chapters: render cache immediately, then revalidate in background.
    if (memChapters != null) {
      seedChapters(animeId, memChapters, targetChapterId, isSwitchingSeason)
    } else {
      viewModelScope.launch {
        val cached = repository.getCachedChapters(animeId) ?: return@launch
        chapterCache[animeId] = cached
        if (_uiState.value.animeId == animeId) {
          seedChapters(animeId, cached, targetChapterId, isSwitchingSeason)
        }
      }
    }

    viewModelScope.launch {
      val result = withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) {
        repository.getChapters(animeId)
      } ?: Result.failure(Exception("Chapter load timed out"))

      result
        .onSuccess { chapterData ->
          chapterCache[animeId] = chapterData
          repository.cacheChapters(animeId, chapterData)
          if (_uiState.value.animeId == animeId) {
            seedChapters(animeId, chapterData, targetChapterId, isSwitchingSeason)
          }
        }
        .onFailure { e ->
          _uiState.update {
            if (it.animeId == animeId && it.chapterData == null) {
              it.copy(isChaptersLoading = false, chaptersError = e.message)
            } else {
              it.copy(isChaptersLoading = false)
            }
          }
        }
    }
  }

  private fun applyDetail(detail: AnimeDetail) {
    _uiState.update { it.copy(detail = detail, isLoading = false, error = null) }
    updateDisplaySeasons()
    checkFollow()
    loadComments(animeDetail = detail)
  }

  private fun seedChapters(
    seasonId: String,
    data: ChapterData,
    targetChapterId: String?,
    isSwitchingSeason: Boolean
  ) {
    _uiState.update {
      it.copy(chapterData = data, isChaptersLoading = false, chaptersError = null)
    }
    updateChapterCount(seasonId, data.chaps.size)
    if (data.chaps.isEmpty()) return

    // Never restart playback that is already running for this season.
    val state = _uiState.value
    if (state.currentChapter != null && state.currentSeasonId == seasonId) return

    if (isSwitchingSeason) {
      // Wait for the fresh list when the requested episode isn't in the stale cache.
      if (targetChapterId != null && data.chaps.none { it.id == targetChapterId }) return
      val selected = targetChapterId?.let { id -> data.chaps.find { it.id == id } } ?: data.chaps.first()
      playChapter(selected, seasonId)
    } else if (pendingChapterSeasonId != seasonId) {
      pendingChapterSeasonId = seasonId
      viewModelScope.launch {
        try {
          handleInitialChapter(data, targetChapterId)
        } finally {
          if (pendingChapterSeasonId == seasonId) pendingChapterSeasonId = null
        }
      }
    }
  }

  private suspend fun handleInitialChapter(chapterData: ChapterData, targetChapterId: String?) {
    if (chapterData.chaps.isNotEmpty()) {
      val foundChapter = if (targetChapterId != null) {
        chapterData.chaps.find { it.id == targetChapterId }
      } else {
        null
      }

      val chapterToPlay = if (foundChapter != null) {
        foundChapter
      } else {
        // ID doesn't exist or no target ID provided, check watch history for "Continue Watching"
        val lastChapId = withTimeoutOrNull(INITIAL_CHAPTER_LOOKUP_TIMEOUT_MS) {
          repository.getLastChapOfSeason(_uiState.value.animeId).getOrNull()
        }
        if (lastChapId != null) {
          chapterData.chaps.find { it.id == lastChapId } ?: chapterData.chaps.first()
        } else {
          chapterData.chaps.first()
        }
      }

      playChapter(chapterToPlay, _uiState.value.animeId)
    }
  }

  fun playChapter(chapter: ChapterInfo, seasonId: String) {
    val data = chapterCache[seasonId] ?: _uiState.value.chapterData ?: return
    val index = data.chaps.indexOfFirst { it.id == chapter.id }
    val isNewSeason = seasonId != _uiState.value.animeId

    // Determine appropriate display ID (could be virtual) based on chapter index
    val displayId = if (data.chaps.size > 30 && index >= 0) {
      "${seasonId}_${(index / 30) * 30}"
    } else {
      seasonId
    }

    val prevMultiple = _uiState.value.servers.size >= 2

    _uiState.update {
      it.copy(
        currentChapter = chapter,
        animeId = seasonId,
        isPlayerLoading = true,
        playerError = null,
        activeDisplaySeasonId = displayId,
        currentSeasonId = seasonId,
        introRange = null,
        outroRange = null,
        episodeNameFromApi = null,
        servers = emptyList(),
        currentServer = null,
        previousHadMultipleServers = prevMultiple,
        isServersLoading = true,
        playerConfig = null,
        lastProgress = 0L,
        aiRecap = null,
        isRecapLoading = false,
        recapError = null
      )
    }
    savedStateHandle["animeId"] = seasonId
    savedStateHandle["chapterId"] = chapter.id
    isInitialPlayback = true
    autoPlaybackRetryKey = null
    corruptStreamRetries.clear()
    triedServersChapter = null
    triedServerNames.clear()

    if (isNewSeason) {
      loadDetail(seasonId, chapter.id, isSwitchingSeason = true)
    }

    loadServers(chapter)
    loadSkipRange(chapter)
    loadHistory(chapter, seasonId)
    loadAllChapterProgress(seasonId)
  }

  private fun loadAllChapterProgress(seasonId: String) {
    viewModelScope.launch {
      repository.getWatchProgress(seasonId)
        .onSuccess { progressList ->
          val progressMap = progressList.associateBy { it.chapId ?: "" }
          _uiState.update {
            it.copy(chapterProgress = it.chapterProgress + progressMap)
          }
        }
    }
  }

  private fun loadHistory(chapter: ChapterInfo, seasonId: String) {
    viewModelScope.launch {
      repository.getSingleProgress(seasonId, chapter.id)
        .onSuccess { progress ->
          if (progress != null) {
            _uiState.update { it.copy(lastProgress = (progress.cur * 1000).toLong()) }
          }
        }
    }
  }

  private var lastUpdateJob: Job? = null
  private var isInitialPlayback = true
  private var autoPlaybackRetryKey: String? = null
  private val corruptStreamRetries = mutableMapOf<String, Int>()
  private var triedServersChapter: String? = null
  private val triedServerNames = mutableSetOf<String>()
  private var pendingChapterSeasonId: String? = null

  fun updateHistory(currentPosMs: Long, durationMs: Long) {
    val currentPos = currentPosMs / 1000.0
    val duration = durationMs / 1000.0
    val state = _uiState.value
    val chapter = state.currentChapter ?: return
    val localOnly = state.currentUser == null || state.syncMode == 2

    // Update local progress map for UI consistency (immediate)
    _uiState.update {
      val newMap = it.chapterProgress.toMutableMap()
      newMap[chapter.id] = WatchProgress(cur = currentPos, dur = duration, chapId = chapter.id)
      it.copy(chapterProgress = newMap)
    }

    // Throttle writes: local needs no cloud round-trip, so it can be more frequent.
    if (lastUpdateJob?.isActive == true) return
    lastUpdateJob = viewModelScope.launch {
      if (!localOnly && isInitialPlayback) {
        delay(8000) // Wait 8 seconds before first cloud sync after restore
      }
      isInitialPlayback = false

      // Re-fetch latest data from state to get the most recent position
      val latestState = _uiState.value
      val detail = latestState.detail ?: return@launch
      val currentChapter = latestState.currentChapter ?: return@launch
      val latestProgress = latestState.chapterProgress[currentChapter.id] ?: return@launch

      repository.setSingleProgress(
        name = detail.name,
        poster = detail.poster ?: detail.image ?: "",
        seasonId = latestState.currentSeasonId,
        seasonName = detail.season.find { it.id == latestState.currentSeasonId }?.name ?: "",
        chapId = currentChapter.id,
        chapName = currentChapter.name,
        cur = latestProgress.cur,
        dur = latestProgress.dur
      )

      val delayMs = if (localOnly) {
        LOCAL_SYNC_INTERVAL_MS
      } else {
        repository.historySyncInterval.first() * 1000L
      }
      delay(delayMs)
    }
  }

  private fun loadSkipRange(chapter: ChapterInfo) {
    val detail = _uiState.value.detail ?: return
    viewModelScope.launch {
      repository.getSkipRange(_uiState.value.animeId, detail, chapter)
        .onSuccess { result ->
          _uiState.update {
            it.copy(
              introRange = result?.intro,
              outroRange = result?.outro,
              episodeNameFromApi = result?.episodeName
            )
          }
        }
    }
  }

  fun generateRecap() {
    val detail = _uiState.value.detail ?: return
    val chapter = _uiState.value.currentChapter ?: return

    viewModelScope.launch {
      if (!preferencesManager.aiRecapEnabled.first()) {
        _uiState.update { it.copy(aiRecap = null, recapError = null) }
        return@launch
      }

      _uiState.update { it.copy(isRecapLoading = true, aiRecap = null, recapError = null) }
      try {
        val language = java.util.Locale.getDefault().displayLanguage
        val result = geminiRepository.getRecap(
          animeName = detail.name,
          otherName = detail.othername,
          episode = chapter.name,
          language = language,
          animeId = _uiState.value.animeId,
          chapterId = chapter.id
        )
        _uiState.update { it.copy(aiRecap = result.content, isRecapLoading = false) }
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            isRecapLoading = false,
            recapError = e.message ?: "Could not generate recap at this time."
          )
        }
      }
    }
  }

  fun generateEpisodeSummary(currentTimeMs: Long) {
    val detail = _uiState.value.detail ?: return
    val chapter = _uiState.value.currentChapter ?: return

    _uiState.update { it.copy(isAiSummaryLoading = true, aiSummaryError = null, aiEpisodeSummary = null) }
    viewModelScope.launch {
      try {
        val language = java.util.Locale.getDefault().displayLanguage
        val result = geminiRepository.getEpisodeSummary(
          animeName = detail.name,
          otherName = detail.othername,
          episodeName = chapter.name,
          timestampMs = currentTimeMs,
          language = language,
          animeId = _uiState.value.animeId,
          chapterId = chapter.id
        )
        _uiState.update { it.copy(aiEpisodeSummary = result.content, isAiSummaryLoading = false) }
      } catch (e: Exception) {
        _uiState.update { it.copy(isAiSummaryLoading = false, aiSummaryError = e.message) }
      }
    }
  }

  fun clearAiSummary() {
    _uiState.update { it.copy(aiEpisodeSummary = null, aiSummaryError = null) }
  }

  fun retryRecap() {
    generateRecap()
  }

  fun initAiChat(mode: ChatMode) {
    val detail = _uiState.value.detail ?: return
    val chapter = _uiState.value.currentChapter

    val hasMessages = if (mode == ChatMode.RECAP) {
      _uiState.value.recapChatMessages.isNotEmpty()
    } else {
      _uiState.value.summaryChatMessages.isNotEmpty()
    }

    if (hasMessages) {
      _uiState.update { it.copy(aiChatMode = mode, aiChatError = null) }
      return
    }

    _uiState.update {
      it.copy(
        aiChatMode = mode,
        aiChatError = null,
        isAiChatLoading = true
      )
    }

    viewModelScope.launch {
      try {
        val language = java.util.Locale.getDefault().displayLanguage

        if (mode == ChatMode.RECAP) {
          val result = geminiRepository.getRecap(
            animeName = detail.name,
            otherName = detail.othername,
            episode = chapter?.name ?: "1",
            language = language,
            animeId = _uiState.value.animeId,
            chapterId = chapter?.id,
            includeSuggestions = true
          )
          _uiState.update {
            it.copy(
              recapChatMessages = listOf(git.shin.animevsub.data.repository.ChatMessage(role = "model", content = result.content)),
              recapChatSuggestedQuestions = result.suggestions,
              isAiChatLoading = false
            )
          }
        } else {
          val result = geminiRepository.getEpisodeSummary(
            animeName = detail.name,
            otherName = detail.othername,
            episodeName = chapter?.name ?: "1",
            timestampMs = _uiState.value.lastProgress,
            language = language,
            animeId = _uiState.value.animeId,
            chapterId = chapter?.id,
            includeSuggestions = true
          )
          _uiState.update {
            it.copy(
              summaryChatMessages = listOf(git.shin.animevsub.data.repository.ChatMessage(role = "model", content = result.content)),
              summaryChatSuggestedQuestions = result.suggestions,
              isAiChatLoading = false
            )
          }
        }
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            isAiChatLoading = false,
            aiChatError = e.message
          )
        }
      }
    }
  }

  fun sendAiChatMessage(message: String) {
    val detail = _uiState.value.detail ?: return
    val chapter = _uiState.value.currentChapter
    val mode = _uiState.value.aiChatMode

    val currentMessages = if (mode == ChatMode.RECAP) {
      _uiState.value.recapChatMessages.toMutableList()
    } else {
      _uiState.value.summaryChatMessages.toMutableList()
    }
    currentMessages.add(git.shin.animevsub.data.repository.ChatMessage(role = "user", content = message))
    val limitedMessages = currentMessages.takeLast(MAX_AI_CHAT_MESSAGES)

    _uiState.update {
      if (mode == ChatMode.RECAP) {
        it.copy(
          recapChatMessages = limitedMessages,
          isAiChatLoading = true,
          aiChatError = null
        )
      } else {
        it.copy(
          summaryChatMessages = limitedMessages,
          isAiChatLoading = true,
          aiChatError = null
        )
      }
    }

    viewModelScope.launch {
      try {
        val language = java.util.Locale.getDefault().displayLanguage
        val context = git.shin.animevsub.data.repository.ChatContext(
          animeName = detail.name,
          otherName = detail.othername,
          episodeName = chapter?.name,
          currentTimestamp = _uiState.value.lastProgress,
          language = language
        )

        val result = geminiRepository.chatWithAI(
          messages = limitedMessages,
          context = context
        )

        _uiState.update { state ->
          if (mode == ChatMode.RECAP) {
            val updatedMessages = state.recapChatMessages.toMutableList()
            updatedMessages.add(git.shin.animevsub.data.repository.ChatMessage(role = "model", content = result.content))
            state.copy(
              recapChatMessages = updatedMessages.takeLast(MAX_AI_CHAT_MESSAGES),
              recapChatSuggestedQuestions = result.suggestions,
              isAiChatLoading = false
            )
          } else {
            val updatedMessages = state.summaryChatMessages.toMutableList()
            updatedMessages.add(git.shin.animevsub.data.repository.ChatMessage(role = "model", content = result.content))
            state.copy(
              summaryChatMessages = updatedMessages.takeLast(MAX_AI_CHAT_MESSAGES),
              summaryChatSuggestedQuestions = result.suggestions,
              isAiChatLoading = false
            )
          }
        }
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            isAiChatLoading = false,
            aiChatError = e.message
          )
        }
      }
    }
  }

  fun clearAiChat() {
    val mode = _uiState.value.aiChatMode
    _uiState.update {
      if (mode == ChatMode.RECAP) {
        it.copy(
          recapChatMessages = emptyList(),
          recapChatSuggestedQuestions = emptyList(),
          aiChatError = null
        )
      } else {
        it.copy(
          summaryChatMessages = emptyList(),
          summaryChatSuggestedQuestions = emptyList(),
          aiChatError = null
        )
      }
    }
  }

  private fun loadServers(chapter: ChapterInfo) {
    viewModelScope.launch {
      val result = withTimeoutOrNull(SERVER_LOAD_TIMEOUT_MS) {
        repository.getServers(chapter)
      } ?: Result.failure(Exception("Server load timed out"))

      result
        .onSuccess { servers ->
          _uiState.update { it.copy(servers = servers, isServersLoading = false) }
          if (servers.isNotEmpty()) {
            val preferredServerName = preferencesManager.preferredServer.first()
            val serverToPlay = servers.find { it.name == preferredServerName } ?: servers.first()
            _uiState.update { it.copy(currentServer = serverToPlay) }
            loadPlayer(chapter, serverToPlay)
          } else {
            _uiState.update {
              it.copy(
                isServersLoading = false,
                isPlayerLoading = false,
                playerError = "No servers found"
              )
            }
          }
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(
              isServersLoading = false,
              isPlayerLoading = false,
              playerError = e.message
            )
          }
        }
    }
  }

  fun selectServer(server: ServerInfo) {
    val chapter = _uiState.value.currentChapter ?: return
    autoPlaybackRetryKey = null
    corruptStreamRetries.clear()
    _uiState.update {
      it.copy(
        currentServer = server,
        isPlayerLoading = true,
        playerError = null,
        playerConfig = null
      )
    }
    viewModelScope.launch {
      preferencesManager.setPreferredServer(server.name)
    }
    loadPlayer(chapter, server)
  }

  fun handlePlaybackFailure(message: String) {
    val state = _uiState.value
    val chapter = state.currentChapter ?: return
    val server = state.currentServer ?: return

    if (message == PLAYBACK_TIMEOUT_MESSAGE) {
      val retryKey = "${chapter.id}:${server.name}"
      if (autoPlaybackRetryKey != retryKey) {
        autoPlaybackRetryKey = retryKey
        _uiState.update { it.copy(playerConfig = null, playerError = null, isPlayerLoading = true) }
        loadPlayer(chapter, server)
        return
      }
    }

    _uiState.update {
      it.copy(
        isPlayerLoading = false,
        playerError = message
      )
    }
  }

  private fun loadPlayer(chapter: ChapterInfo, server: ServerInfo) {
    viewModelScope.launch {
      val result = withTimeoutOrNull(PLAYER_LINK_TIMEOUT_MS) {
        repository.getPlayerLink(chapter, server)
      } ?: Result.failure(Exception(PLAYBACK_TIMEOUT_MESSAGE))

      result
        .onSuccess { data ->
          _uiState.update {
            it.copy(
              isPlayerLoading = false,
              playerConfig = data,
              playerError = null
            )
          }
        }
        .onFailure { e ->
          // A mirror can also answer with a page that has no player
          // session at all ("Can't find id or sid or token or avsSk").
          // Both cases mean this mirror is unusable, so keep hopping.
          val unusableMirror = e.isDegradedEdgeFailure() || e.isUnusablePlayerPage()
          if (unusableMirror && tryNextServer(chapter, server)) {
            return@onFailure
          }
          handlePlaybackFailure(e.message ?: "Playback failed")
        }
    }
  }

  /**
   * Some mirrors are unusable: the edge may answer with an embed-only
   * degraded page whose seg-key secrets are rejected (undecryptable
   * stream), or with a page that carries no player session at all.
   * Other mirrors usually are not throttled, so hop through the
   * remaining configured servers once per chapter instead of showing a
   * dead player.
   *
   * @return true when playback continues on another server.
   */
  private fun tryNextServer(chapter: ChapterInfo, failed: ServerInfo): Boolean {
    val chapterKey = chapter.id
    if (triedServersChapter != chapterKey) {
      triedServersChapter = chapterKey
      triedServerNames.clear()
    }
    triedServerNames.add(failed.name)
    val next = _uiState.value.servers.firstOrNull { it.name !in triedServerNames } ?: return false
    triedServerNames.add(next.name)
    Log.w("Playback", "mirror unusable, trying ${next.name} (tried=${triedServerNames.size})")
    _uiState.update { it.copy(currentServer = next, isPlayerLoading = true, playerError = null) }
    loadPlayer(chapter, next)
    return true
  }

  fun playNext(): Boolean {
    val currentAnimeId = _uiState.value.animeId
    val data = chapterCache[currentAnimeId] ?: return false
    val currentChapterId = _uiState.value.currentChapter?.id ?: return false
    val currentIndex = data.chaps.indexOfFirst { it.id == currentChapterId }
    if (currentIndex == -1) return false
    val nextIndex = currentIndex + 1

    if (nextIndex < data.chaps.size) {
      playChapter(data.chaps[nextIndex], currentAnimeId)
      return true
    } else {
      // Try to play next season
      val detail = _uiState.value.detail
      if (detail != null && detail.season.isNotEmpty()) {
        val currentSeasonIdx = detail.season.indexOfFirst { it.id == currentAnimeId }
        if (currentSeasonIdx != -1 && currentSeasonIdx + 1 < detail.season.size) {
          val nextSeason = detail.season[currentSeasonIdx + 1]
          loadDetail(nextSeason.id, isSwitchingSeason = true) // yes it

          return true
        }
      }
    }
    return false
  }

  /**
   * Handles a stream that decrypted to garbage (`Cannot find sync
   * byte`). The cached playlist/seg-keys were captured from a degraded
   * session the edge rejects, so drop them and rebuild the player link
   * once per chapter. A second failure on the same chapter is a real
   * error and is surfaced to the user.
   */
  fun recoverCorruptStream(resumeAtMs: Long = 0L) {
    val state = _uiState.value
    val chapter = state.currentChapter ?: return
    val server = state.currentServer ?: return
    val retryKey = "${chapter.id}:${server.name}"
    val retries = corruptStreamRetries[retryKey] ?: 0
    if (retries >= CloudflareManager.PROFILES.size) {
      handlePlaybackFailure("Source error")
      return
    }
    corruptStreamRetries[retryKey] = retries + 1
    viewModelScope.launch {
      withContext(Dispatchers.IO) {
        runCatching { repository.invalidatePlayerCache(server) }
        runCatching { repository.rotatePlaybackProfile("corrupt decrypted stream") }
      }
      retryPlayer(resumeAtMs)
    }
  }

  fun retryPlayer(resumeAtMs: Long = 0L) {
    val state = _uiState.value
    if (state.currentChapter != null) {
      autoPlaybackRetryKey = null
      _uiState.update {
        it.copy(
          playerConfig = null,
          playerError = null,
          isPlayerLoading = true,
          // Keep watching from where the expired stream stopped. The
          // player restores this once the new playlist reports its
          // duration.
          lastProgress = if (resumeAtMs > 0L) resumeAtMs else it.lastProgress
        )
      }
      if (state.currentServer != null) {
        loadPlayer(state.currentChapter, state.currentServer)
      } else {
        loadServers(state.currentChapter)
      }
      loadSkipRange(state.currentChapter)
    }
  }

  suspend fun addToPlaylist(playlistId: Int): Result<Unit> {
    if (!checkLogin()) return Result.failure(Exception("Login required"))
    val detail = _uiState.value.detail ?: return Result.failure(Exception("Detail not found"))
    val chapter =
      _uiState.value.currentChapter ?: return Result.failure(Exception("Chapter not found"))
    return playlistRepository.addAnimeToPlaylist(
      id = playlistId,
      seasonId = _uiState.value.currentSeasonId,
      seasonName = detail.season.find { it.id == _uiState.value.currentSeasonId }?.name
        ?: detail.name,
      name = detail.name,
      poster = detail.poster ?: detail.image ?: "",
      chapId = chapter.id,
      chapName = chapter.name
    ).map { }
  }

  suspend fun removeFromPlaylist(playlistId: Int): Result<Unit> {
    if (!checkLogin()) return Result.failure(Exception("Login required"))
    return playlistRepository.deleteAnimeFromPlaylist(playlistId, _uiState.value.currentSeasonId)
      .map { }
  }
//
//  fun createPlaylistAndAddAnime(name: String) {
//    val detail = _uiState.value.detail ?: return
//    val chapter = _uiState.value.currentChapter ?: return
//    viewModelScope.launch {
//      playlistRepository.createPlaylist(name, false).onSuccess { playlist ->
//        playlistRepository.addAnimeToPlaylist(
//          id = playlist.id,
//          seasonId = _uiState.value.currentSeasonId,
//          seasonName = detail.season.find { it.id == _uiState.value.currentSeasonId }?.name
//            ?: detail.name,
//          name = detail.name,
//          poster = detail.poster ?: detail.image ?: "",
//          chapId = chapter.id,
//          chapName = chapter.name
//        )
//      }
//    }
//  }

  fun refresh() {
    viewModelScope.launch {
      _uiState.update { it.copy(isRefreshing = true) }
      val animeId = _uiState.value.animeId
      val currentSeasonId = _uiState.value.currentSeasonId

      // Reload detail
      val detailResult = withTimeoutOrNull(DETAIL_LOAD_TIMEOUT_MS) {
        repository.getAnimeDetail(animeId)
      } ?: Result.failure(Exception("Detail load timed out"))

      detailResult
        .onSuccess { detail ->
          detailCache[animeId] = detail
          repository.cacheDetail(animeId, detail)
          if (_uiState.value.animeId == animeId) applyDetail(detail)
        }

      // Reload chapters for current season
      val chapterResult = withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) {
        repository.getChapters(currentSeasonId)
      } ?: Result.failure(Exception("Chapter load timed out"))

      chapterResult
        .onSuccess { chapterData ->
          chapterCache[currentSeasonId] = chapterData
          repository.cacheChapters(currentSeasonId, chapterData)
          _uiState.update {
            it.copy(chapterData = chapterData, isChaptersLoading = false, chaptersError = null)
          }
          updateChapterCount(currentSeasonId, chapterData.chaps.size)
          loadAllChapterProgress(currentSeasonId)
        }

      _uiState.update { it.copy(isRefreshing = false) }
    }
  }

  fun retry() {
    loadDetail(_uiState.value.animeId, _uiState.value.initialChapterId)
  }

  fun checkFollow() {
    val animeId = _uiState.value.animeId
    viewModelScope.launch {
      _uiState.update { it.copy(isFollowLoading = true) }
      repository.checkFollow(animeId).onSuccess { followed ->
        _uiState.update { it.copy(isFollowed = followed) }
      }
      _uiState.update { it.copy(isFollowLoading = false) }
    }
  }

  private val _uiEffect = MutableSharedFlow<DetailUiEffect>()
  val uiEffect: SharedFlow<DetailUiEffect> = _uiEffect.asSharedFlow()

  sealed class DetailUiEffect {
    data class ShowSnackbar(val message: String) : DetailUiEffect()
    data object RequireLogin : DetailUiEffect()
    data object OpenPlaylistSheet : DetailUiEffect()
    data object PausePlayer : DetailUiEffect()
    data object ResumePlayer : DetailUiEffect()
  }

  private fun checkLogin(): Boolean {
    if (_uiState.value.currentUser == null) {
      viewModelScope.launch {
        _uiEffect.emit(DetailUiEffect.RequireLogin)
      }
      return false
    }
    return true
  }

  fun onSaveClick() {
    if (checkLogin()) {
      viewModelScope.launch {
        _uiEffect.emit(DetailUiEffect.OpenPlaylistSheet)
      }
    }
  }

  fun toggleFollow() {
    if (_uiState.value.isFollowLoading) return
    if (!checkLogin()) return
    val animeId = _uiState.value.animeId
    val isFollowed = _uiState.value.isFollowed
    viewModelScope.launch {
      _uiState.update { it.copy(isFollowLoading = true) }
      repository.toggleFollow(animeId, !isFollowed).onSuccess {
        _uiState.update { it.copy(isFollowed = !isFollowed) }
        _uiEffect.emit(DetailUiEffect.ShowSnackbar(if (!isFollowed) "FOLLOW_SUCCESS" else "UNFOLLOW_SUCCESS"))
      }.onFailure {
        _uiEffect.emit(DetailUiEffect.ShowSnackbar("FOLLOW_ERROR"))
      }
      _uiState.update { it.copy(isFollowLoading = false) }
    }
  }

  // ======== Comment Logic ========

  fun loadComments(append: Boolean = false, animeDetail: AnimeDetail? = null) {
    val filmId = _uiState.value.animeId
    val anime = animeDetail ?: _uiState.value.detail ?: return
    val sort = _uiState.value.commentSort
    val offset = if (append) _uiState.value.commentsOffset else 0

    if (_uiState.value.isCommentsLoading) return

    _uiState.update { it.copy(isCommentsLoading = true, commentError = null) }

    viewModelScope.launch {
      repository.getComments(filmId, anime, sort, offset)
        .onSuccess { response ->
          _uiState.update { state ->
            val newList = if (append) state.comments + response.comments else response.comments
            state.copy(
              comments = newList,
              totalComments = response.total,
              commentsOffset = response.offset,
              hasMoreComments = response.hasMore,
              isCommentsLoading = false
            )
          }
        }
        .onFailure { e ->
          _uiState.update { it.copy(isCommentsLoading = false, commentError = e.message) }
        }
    }
  }

  fun loadMoreComments() {
    if (_uiState.value.hasMoreComments) {
      loadComments(append = true)
    }
  }

  fun loadReplies(commentId: String, append: Boolean = false) {
    val sort = _uiState.value.commentSort
    val offset = if (append) _uiState.value.repliesOffset[commentId] ?: 0 else 0

    viewModelScope.launch {
      repository.getReplies(commentId, sort, offset)
        .onSuccess { response ->
          _uiState.update { state ->
            val currentReplies = state.replies[commentId] ?: emptyList()
            val newList = if (append) currentReplies + response.replies else response.replies
            state.copy(
              replies = state.replies + (commentId to newList),
              repliesOffset = state.repliesOffset + (commentId to response.offset),
              repliesHasMore = state.repliesHasMore + (commentId to response.hasMore)
            )
          }
        }
    }
  }

  fun postComment(content: String, isSpoiler: Boolean = false, parentId: String = "0") {
    if (!checkLogin()) return
    if (content.isBlank()) return
    val filmId = _uiState.value.animeId
    val episodeId = _uiState.value.currentChapter?.id
    val threadKey = _uiState.value.currentChapter?.name ?: _uiState.value.animeId

    _uiState.update { it.copy(isPostingComment = true) }

    viewModelScope.launch {
      repository.postComment(filmId, content, isSpoiler, episodeId, parentId, threadKey)
        .onSuccess { response ->
          if (response.success && response.comment != null) {
            _uiState.update { state ->
              if (parentId == "0") {
                state.copy(
                  comments = listOf(response.comment) + state.comments,
                  totalComments = response.total ?: (state.totalComments + 1),
                  isPostingComment = false
                )
              } else {
                val currentReplies = state.replies[parentId] ?: emptyList()
                state.copy(
                  replies = state.replies + (parentId to (currentReplies + response.comment)),
                  isPostingComment = false
                )
              }
            }
          } else {
            _uiState.update { it.copy(isPostingComment = false, commentError = response.error) }
          }
        }
        .onFailure { e ->
          _uiState.update { it.copy(isPostingComment = false, commentError = e.message) }
        }
    }
  }

  fun voteComment(commentId: String, voteType: VoteType) {
    if (!checkLogin()) return
    viewModelScope.launch {
      repository.voteComment(commentId, voteType)
        .onSuccess { response ->
          if (response.success) {
            _uiState.update { state ->
              val updateComment: (Comment) -> Comment = { c ->
                if (c.id == commentId) {
                  c.copy(
                    votesUp = response.votesUp,
                    votesDown = response.votesDown,
                    userVote = voteType
                  )
                } else {
                  c
                }
              }
              state.copy(
                comments = state.comments.map(updateComment),
                replies = state.replies.mapValues { it.value.map(updateComment) }
              )
            }
          }
        }
    }
  }

  fun editComment(commentId: String, content: String, isSpoiler: Boolean = false) {
    if (!checkLogin()) return
    viewModelScope.launch {
      repository.editComment(commentId, content, isSpoiler)
        .onSuccess { response ->
          if (response.success) {
            _uiState.update { state ->
              val updateComment: (Comment) -> Comment = { c ->
                if (c.id == commentId) {
                  c.copy(
                    content = content,
                    isSpoiler = isSpoiler,
                    editedAt = System.currentTimeMillis() / 1000
                  )
                } else {
                  c
                }
              }
              state.copy(
                comments = state.comments.map(updateComment),
                replies = state.replies.mapValues { it.value.map(updateComment) }
              )
            }
          }
        }
    }
  }

  fun onCommentTrigger(trigger: Trigger, parentId: String = "0") {
    if (!checkLogin()) return
    viewModelScope.launch {
      repository.onTrigger(trigger)
        .onSuccess {
          when (trigger.id) {
            "delete_comment" -> {
              val commentId = trigger.extra["comment_id"] ?: return@onSuccess
              _uiState.update { state ->
                if (parentId == "0") {
                  state.copy(
                    comments = state.comments.filter { it.id != commentId },
                    totalComments = state.totalComments - 1
                  )
                } else {
                  val currentReplies = state.replies[parentId] ?: emptyList()
                  state.copy(
                    replies = state.replies + (parentId to currentReplies.filter { it.id != commentId })
                  )
                }
              }
            }

            "report_comment" -> {
              _uiEffect.emit(DetailUiEffect.ShowSnackbar("REPORT_SUCCESS"))
            }
          }
        }
        .onFailure { e ->
          _uiEffect.emit(DetailUiEffect.ShowSnackbar(e.message ?: "ACTION_ERROR"))
        }
    }
  }

  fun updateCommentSort(sort: FilterOption) {
    if (_uiState.value.commentSort?.id == sort.id) return
    _uiState.update { it.copy(commentSort = sort, comments = emptyList(), commentsOffset = 0) }
    loadComments()
  }

  fun toggleSyncMode() {
    setSyncMode((_uiState.value.syncMode + 1) % 3)
  }

  fun setSyncMode(mode: Int) {
    val state = _uiState.value
    if (state.syncMode == mode) return
    _uiState.update { it.copy(syncMode = mode) }
    viewModelScope.launch {
      repository.setSyncMode(state.animeId, mode)
      // The source of truth may have switched between local and cloud.
      val seasonId = _uiState.value.currentSeasonId
      loadAllChapterProgress(seasonId)
      _uiState.value.currentChapter?.let { loadHistory(it, seasonId) }
    }
  }

  fun setSleepTimer(minutes: Int) {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    _uiState.update {
      it.copy(
        sleepTimerMinutes = minutes,
        sleepTimerRemainingSeconds = minutes * 60L,
        pauseAfterCurrentEpisode = false
      )
    }

    if (minutes > 0) {
      sleepTimerJob = viewModelScope.launch {
        while (isActive && _uiState.value.sleepTimerRemainingSeconds > 0) {
          delay(1000)
          _uiState.update {
            it.copy(sleepTimerRemainingSeconds = it.sleepTimerRemainingSeconds - 1)
          }
        }
        if (isActive) {
          _uiEffect.emit(DetailUiEffect.PausePlayer)
          _uiState.update {
            it.copy(
              sleepTimerMinutes = 0,
              sleepTimerRemainingSeconds = 0
            )
          }
          sleepTimerJob = null
        }
      }
    }
  }

  fun setPauseAfterCurrentEpisode(enabled: Boolean) {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    _uiState.update {
      it.copy(
        pauseAfterCurrentEpisode = enabled,
        sleepTimerMinutes = 0,
        sleepTimerRemainingSeconds = 0
      )
    }
  }

  fun setAutoNext(enabled: Boolean) {
    _uiState.update { it.copy(autoNext = enabled) }
    viewModelScope.launch {
      repository.setAutoNext(enabled)
    }
  }

  fun onEpisodeEnded(): Boolean {
    if (!canPlayNext()) return false

    if (_uiState.value.pauseAfterCurrentEpisode) {
      _uiState.update { it.copy(pauseAfterCurrentEpisode = false) }
      return false
    }

    // Check if reminders are already shown (e.g. non-wait-finish reminders that triggered just before)
    if (_uiState.value.showBreakReminder || _uiState.value.showBedtimeReminder) {
      return false
    }

    // This is tricky because Flow is async.
    // We use runBlocking for these quick local DataStore reads to ensure we block the next episode if needed at boundary
    val shouldPlayNext = kotlinx.coroutines.runBlocking {
      val breakEnabled = repository.breakReminderEnabled.first()
      val bedtimeEnabled = repository.bedtimeReminderEnabled.first()
      val waitFinish = repository.bedtimeReminderWaitFinish.first()

      if (waitFinish) {
        if (breakEnabled && breakReminderTargetTime != 0L && System.currentTimeMillis() >= breakReminderTargetTime) {
          _uiState.update {
            it.copy(
              showBreakReminder = true,
              wasPlayingBeforeReminder = true // It was about to play next, so effectively "playing"
            )
          }
          _uiEffect.emit(DetailUiEffect.PausePlayer)
          return@runBlocking false
        }
        if (bedtimeEnabled) {
          val startTime = repository.bedtimeReminderStartTime.first()
          val endTime = repository.bedtimeReminderEndTime.first()
          val now = java.util.Calendar.getInstance()
          val currentMinutes = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)
          val isBedtime = if (startTime < endTime) currentMinutes in startTime until endTime else currentMinutes >= startTime || currentMinutes < endTime
          if (isBedtime) {
            _uiState.update {
              it.copy(
                showBedtimeReminder = true,
                wasPlayingBeforeReminder = true
              )
            }
            _uiEffect.emit(DetailUiEffect.PausePlayer)
            return@runBlocking false
          }
        }
      }
      true
    }

    if (!shouldPlayNext) return false

    return true
  }

  fun setPlayerPlaying(playing: Boolean) {
    isPlayerPlaying = playing
  }
}
