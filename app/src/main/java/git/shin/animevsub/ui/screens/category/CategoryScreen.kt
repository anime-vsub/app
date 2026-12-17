package git.shin.animevsub.ui.screens.category

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import git.shin.animevsub.R
import git.shin.animevsub.ui.components.filter.FilterActionRow
import git.shin.animevsub.ui.components.filter.FiltersBottomSheet
import git.shin.animevsub.ui.components.grid.GridLoadingSkeleton
import git.shin.animevsub.ui.components.grid.VerticalGridAnimeList
import git.shin.animevsub.ui.components.status.ErrorScreen
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.DarkBackground
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.utils.ResponsiveUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryScreen(
  onNavigateBack: () -> Unit,
  onNavigateToDetail: (String, String?) -> Unit,
  onNavigateToLogin: () -> Unit,
  windowSize: WindowSizeClass,
  viewModel: CategoryViewModel = hiltViewModel()
) {
  val uiState by viewModel.uiState.collectAsState()
  val gridState = rememberLazyGridState()
  var showFilterSheet by remember { mutableStateOf(false) }
  val gridColumns = ResponsiveUtils.calculateGridColumns(
    windowSizeClass = windowSize
  )

  Scaffold(
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    topBar = {
      Column(modifier = Modifier.background(DarkBackground)) {
        TopAppBar(
          title = {
            Text(
              text = uiState.title.ifEmpty { stringResource(R.string.category) },
              color = TextPrimary,
              fontSize = 18.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          },
          navigationIcon = {
            IconButton(onClick = onNavigateBack) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.back),
                tint = TextPrimary
              )
            }
          },
          actions = {
            if (uiState.filterGroups.isNotEmpty()) {
              IconButton(onClick = { showFilterSheet = true }) {
                Icon(
                  imageVector = Icons.Default.FilterList,
                  contentDescription = stringResource(R.string.filter),
                  tint = if (uiState.selectedFilters.isNotEmpty()) AccentMain else TextPrimary
                )
              }
            }
          },
          colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
        )

        if (uiState.filterGroups.isNotEmpty()) {
          FilterActionRow(
            groups = uiState.filterGroups,
            selectedFilters = uiState.selectedFilters,
            onGroupClick = { showFilterSheet = true }
          )
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    Box(modifier = Modifier.padding(padding)) {
      PullToRefreshBox(
        isRefreshing = uiState.isRefreshing,
        onRefresh = { viewModel.refresh() }
      ) {
        when {
          uiState.isLoading -> GridLoadingSkeleton(columns = gridColumns)
          uiState.error != null && uiState.items.isEmpty() -> {
            ErrorScreen(
              error = uiState.error ?: "Unknown error",
              onRetry = { viewModel.refresh() }
            )
          }

          else -> {
            VerticalGridAnimeList(
              items = uiState.items,
              onItemClick = { onNavigateToDetail(it.animeId, it.lastEpisode?.id) },
              state = gridState,
              isLoadingMore = uiState.isLoadingMore,
              onLoadMore = { viewModel.loadMore() },
              columns = gridColumns,
              onRequireLogin = onNavigateToLogin
            )
          }
        }
      }
    }
  }

  if (showFilterSheet) {
    FiltersBottomSheet(
      groups = uiState.filterGroups,
      selectedFilters = uiState.selectedFilters,
      onDismiss = { showFilterSheet = false },
      onUpdateFilter = { viewModel.updateFilter(it) }
    )
  }
}
