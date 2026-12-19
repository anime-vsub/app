package git.shin.animevsub.ui.components.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncDisabled
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import git.shin.animevsub.R
import git.shin.animevsub.data.model.ChapterInfo
import git.shin.animevsub.data.model.DisplaySeason
import git.shin.animevsub.data.model.WatchProgress
import git.shin.animevsub.ui.theme.AccentContainer
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.DarkCard
import git.shin.animevsub.ui.theme.ErrorColor
import git.shin.animevsub.ui.theme.SuccessColor
import git.shin.animevsub.ui.theme.TextGrey
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.theme.TextSecondary
import git.shin.animevsub.ui.utils.shimmerEffect
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun EpisodeSelectorContent(
  displaySeasons: List<DisplaySeason>,
  activeDisplaySeasonId: String,
  episodes: List<ChapterInfo>,
  currentEpisodeId: String?,
  onSeasonClick: (String) -> Unit,
  onChapterClick: (ChapterInfo, String) -> Unit,
  modifier: Modifier = Modifier,
  chapterProgress: Map<String, WatchProgress>,
  isSideMenu: Boolean = false,
  onClose: (() -> Unit)? = null,
  syncMode: Int = 0,
  onSyncModeToggle: (() -> Unit)? = null,
  isLoading: Boolean = false,
  isLocalProgress: Boolean = false
) {
  var searchQuery by remember { mutableStateOf("") }
  var showVerticalSeasons by remember { mutableStateOf(false) }
  val seasonListState = rememberLazyListState()
  val verticalSeasonListState = rememberLazyListState()
  val episodeGridState = rememberLazyGridState()

  val currentSeasonIndex = displaySeasons.indexOfFirst { it.id == activeDisplaySeasonId }

  // Scroll to current season
  LaunchedEffect(currentSeasonIndex, showVerticalSeasons) {
    if (currentSeasonIndex >= 0) {
      if (showVerticalSeasons) {
        verticalSeasonListState.animateScrollToItem(currentSeasonIndex)
      } else {
        seasonListState.animateScrollToItem(currentSeasonIndex)
      }
    }
  }

  val activeSeason = displaySeasons.find { it.id == activeDisplaySeasonId }
  val filteredChaps = remember(episodes, activeDisplaySeasonId, searchQuery) {
    if (searchQuery.isEmpty()) {
      if (activeSeason?.range != null) {
        episodes.slice(activeSeason.range.filter { it < episodes.size })
      } else {
        episodes
      }
    } else {
      episodes.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }
  }

  // Scroll to current episode
  val currentEpisodeIndex = remember(filteredChaps, currentEpisodeId) {
    filteredChaps.indexOfFirst { it.id == currentEpisodeId }
  }
  LaunchedEffect(currentEpisodeIndex, isLoading) {
    if (!isLoading && currentEpisodeIndex >= 0) {
      episodeGridState.animateScrollToItem(currentEpisodeIndex)
    }
  }

  Column(modifier = modifier.fillMaxSize()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = stringResource(if (showVerticalSeasons) R.string.season_list else R.string.select_episode),
        color = TextPrimary,
        style = if (isSideMenu) {
          MaterialTheme.typography.titleMedium
        } else {
          MaterialTheme.typography.titleLarge
        },
        modifier = Modifier.weight(1f)
      )

      if (onSyncModeToggle != null && !showVerticalSeasons) {
        IconButton(onClick = onSyncModeToggle) {
          Icon(
            imageVector = when (syncMode) {
              1 -> Icons.Default.Upload
              2 -> Icons.Default.SyncDisabled
              else -> Icons.Default.Sync
            },
            contentDescription = stringResource(R.string.sync_mode),
            tint = when (syncMode) {
              1 -> SuccessColor
              2 -> ErrorColor
              else -> AccentMain
            },
            modifier = Modifier.size(20.dp)
          )
        }
      }

      IconButton(onClick = {
        showVerticalSeasons = !showVerticalSeasons
        if (showVerticalSeasons) searchQuery = ""
      }) {
        Icon(
          imageVector = if (showVerticalSeasons) Icons.Default.GridView else Icons.AutoMirrored.Filled.List,
          contentDescription = null,
          tint = if (showVerticalSeasons) AccentMain else TextPrimary,
          modifier = Modifier.size(20.dp)
        )
      }

      if (onClose != null) {
        IconButton(onClick = onClose) {
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = stringResource(R.string.close),
            tint = TextPrimary,
            modifier = Modifier.size(20.dp)
          )
        }
      }
    }

    AnimatedVisibility(
      visible = !showVerticalSeasons,
      enter = fadeIn() + expandVertically(),
      exit = fadeOut() + shrinkVertically()
    ) {
      OutlinedTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 6.dp),
        placeholder = {
          Text(
            stringResource(R.string.search_episode_hint),
            color = TextGrey,
            style = MaterialTheme.typography.bodyMedium
          )
        },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextGrey) },
        trailingIcon = {
          if (searchQuery.isNotEmpty()) {
            IconButton(onClick = { searchQuery = "" }) {
              Icon(Icons.Default.Close, contentDescription = null, tint = TextGrey)
            }
          }
        },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = AccentMain,
          unfocusedBorderColor = CardBorder,
          unfocusedContainerColor = DarkCard,
          focusedContainerColor = DarkCard,
          cursorColor = AccentMain,
          focusedTextColor = TextPrimary,
          unfocusedTextColor = TextPrimary
        )
      )
    }

    if (showVerticalSeasons) {
      LazyColumn(
        state = verticalSeasonListState,
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        items(displaySeasons) { season ->
          val isCurrent = season.id == activeDisplaySeasonId
          SeasonItem(
            season = season,
            isSelected = isCurrent,
            onClick = {
              onSeasonClick(season.id)
              showVerticalSeasons = false
            },
            isFullWidth = true
          )
        }
      }
    } else {
      if (searchQuery.isEmpty() && displaySeasons.isNotEmpty()) {
        LazyRow(
          state = seasonListState,
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          contentPadding = PaddingValues(horizontal = 16.dp)
        ) {
          items(displaySeasons) { season ->
            SeasonItem(
              season = season,
              isSelected = season.id == activeDisplaySeasonId,
              onClick = { onSeasonClick(season.id) }
            )
          }
        }
      }

      AnimatedContent(
        targetState = Pair(isLoading, activeDisplaySeasonId),
        transitionSpec = {
          fadeIn() togetherWith fadeOut()
        },
        modifier = Modifier.weight(1f),
        label = "EpisodeListTransition"
      ) { (loading, _) ->
        if (loading) {
          LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 65.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            userScrollEnabled = false
          ) {
            items(12) {
              Box(
                modifier = Modifier
                  .height(38.dp)
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .shimmerEffect()
              )
            }
          }
        } else if (filteredChaps.isEmpty()) {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.no_episodes_found), color = TextGrey, style = MaterialTheme.typography.bodyMedium)
          }
        } else {
          LazyVerticalGrid(
            state = episodeGridState,
            columns = GridCells.Adaptive(minSize = 65.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            items(filteredChaps) { chap ->
              EpisodeItem(
                chap = chap,
                isSelected = chap.id == currentEpisodeId,
                progress = chapterProgress[chap.id],
                isLarge = true,
                isLocalProgress = isLocalProgress,
                onClick = {
                  onChapterClick(chap, activeSeason?.realId ?: activeDisplaySeasonId)
                }
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SeasonItem(
  season: DisplaySeason,
  isSelected: Boolean,
  onClick: () -> Unit,
  isFullWidth: Boolean = false
) {
  Box(
    modifier = Modifier
      .then(
        if (isFullWidth) {
          Modifier
            .fillMaxWidth()
            .height(52.dp)
        } else {
          Modifier
            .widthIn(min = 90.dp)
            .height(34.dp)
        }
      )
      .tvFocusScale(scale = 1.04f)
      .clip(RoundedCornerShape(if (isFullWidth) 12.dp else 10.dp))
      .background(if (isSelected) AccentContainer else DarkCard)
      .border(
        width = if (isSelected) 1.5.dp else 1.dp,
        color = if (isSelected) AccentMain else CardBorder,
        shape = RoundedCornerShape(if (isFullWidth) 12.dp else 10.dp)
      )
      .clickable(onClick = onClick),
    contentAlignment = if (isFullWidth) Alignment.CenterStart else Alignment.Center
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = season.name,
        color = if (isSelected) {
          AccentMain
        } else if (isFullWidth) {
          TextPrimary
        } else {
          TextSecondary
        },
        style = if (isFullWidth) {
          MaterialTheme.typography.bodyMedium
        } else {
          MaterialTheme.typography.labelMedium
        },
        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = if (isFullWidth) Modifier.weight(1f) else Modifier
      )
      if (isFullWidth && isSelected) {
        Icon(Icons.Default.GridView, null, tint = AccentMain, modifier = Modifier.size(16.dp))
      }
    }
  }
}
