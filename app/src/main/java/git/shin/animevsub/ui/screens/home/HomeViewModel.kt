package git.shin.animevsub.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import git.shin.animevsub.data.model.HistoryItem
import git.shin.animevsub.data.model.HomeData
import git.shin.animevsub.data.repository.AnimeRepository
import git.shin.animevsub.data.repository.HistoryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
  val isLoading: Boolean = true,
  val data: HomeData? = null,
  val error: String? = null,
  val isRefreshing: Boolean = false,
  val histories: List<HistoryItem> = emptyList()
)

@HiltViewModel
class HomeViewModel @Inject constructor(
  private val repository: AnimeRepository,
  private val historyRepository: HistoryRepository
) : ViewModel() {

  private val _uiState = MutableStateFlow(HomeUiState())
  val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

  companion object {
    private const val HISTORY_SIZE = 20
  }

  init {
    loadHomePage()
  }

  fun loadHomePage() {
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true, error = null) }
      repository.getHomePage()
        .onSuccess { data ->
          _uiState.update {
            it.copy(
              isLoading = false,
              data = data,
              error = null
            )
          }
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(
              isLoading = false,
              error = e.message ?: "Unknown error"
            )
          }
        }
    }
  }

  /**
   * Tải "xem tiếp" cho home. Chạy lại mỗi lần màn hình resume để phản ánh
   * tiến độ vừa xem, nhưng chỉ giữ 1 trang đầu cho gọn.
   */
  fun loadHistory() {
    viewModelScope.launch {
      historyRepository.getHistory(page = 1, size = HISTORY_SIZE)
        .onSuccess { items ->
          _uiState.update { it.copy(histories = items) }
        }
        .onFailure {
          // Không có lịch sử (hoặc lỗi mạng) thì ẩn section, không chặn trang chủ.
        }
    }
  }

  fun refresh() {
    viewModelScope.launch {
      _uiState.update { it.copy(isRefreshing = true) }
      repository.getHomePage()
        .onSuccess { data ->
          _uiState.update {
            it.copy(
              isRefreshing = false,
              data = data,
              error = null
            )
          }
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(
              isRefreshing = false,
              error = e.message
            )
          }
        }
    }
    loadHistory()
  }
}
