package git.shin.animevsub.ui.components.anime

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import git.shin.animevsub.data.repository.AnimeRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AnimePreviewFollowUiState(
  val animeId: String? = null,
  /** True until the initial `checkFollow` request settles. */
  val isLoading: Boolean = false,
  /** True while an add/remove request is in flight. */
  val isToggling: Boolean = false,
  val isFollowed: Boolean = false,
  val requiresLogin: Boolean = false
)

/**
 * Follow state for the long-press preview sheet. Kept separate from the
 * detail screen so the sheet can be opened from any list without
 * navigating and still report the exact server state.
 */
@HiltViewModel
class AnimePreviewFollowViewModel @Inject constructor(
  private val repository: AnimeRepository
) : ViewModel() {

  private val _uiState = MutableStateFlow(AnimePreviewFollowUiState())
  val uiState: StateFlow<AnimePreviewFollowUiState> = _uiState.asStateFlow()

  private var loggedIn: Boolean = false

  init {
    viewModelScope.launch {
      repository.isLoggedIn.collect { loggedIn = it }
    }
  }

  /** Loads the follow state of [animeId], resetting any previous anime. */
  fun bind(animeId: String) {
    if (_uiState.value.animeId == animeId && _uiState.value.isLoading) return
    _uiState.value = AnimePreviewFollowUiState(
      animeId = animeId,
      isLoading = true,
      isFollowed = false
    )
    if (!loggedIn) {
      _uiState.update { it.copy(isLoading = false, requiresLogin = true) }
      return
    }
    viewModelScope.launch {
      val followed = repository.checkFollow(animeId).getOrDefault(false)
      _uiState.update {
        if (it.animeId == animeId) {
          it.copy(isLoading = false, isFollowed = followed, requiresLogin = false)
        } else {
          it
        }
      }
    }
  }

  fun toggle() {
    val state = _uiState.value
    val animeId = state.animeId ?: return
    if (state.isLoading || state.isToggling) return
    if (!loggedIn) {
      _uiState.update { it.copy(requiresLogin = true) }
      return
    }
    val next = !state.isFollowed
    _uiState.update { it.copy(isToggling = true) }
    viewModelScope.launch {
      repository.toggleFollow(animeId, next)
        .onSuccess {
          _uiState.update {
            if (it.animeId == animeId) it.copy(isFollowed = next) else it
          }
        }
        .onFailure {
          _uiState.update {
            if (it.animeId == animeId) it.copy(requiresLogin = true) else it
          }
        }
      _uiState.update {
        if (it.animeId == animeId) it.copy(isToggling = false) else it
      }
    }
  }

  fun consumeLoginRequest() {
    _uiState.update { it.copy(requiresLogin = false) }
  }
}
