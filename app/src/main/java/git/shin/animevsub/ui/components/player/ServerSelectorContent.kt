package git.shin.animevsub.ui.components.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import git.shin.animevsub.data.model.ServerInfo
import git.shin.animevsub.ui.theme.AccentContainer
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.DarkCard
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun ServerSelectorContent(
  servers: List<ServerInfo>,
  currentServer: ServerInfo?,
  onServerClick: (ServerInfo) -> Unit,
  modifier: Modifier = Modifier
) {
  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    items(servers) { server ->
      val isSelected = server == currentServer
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(52.dp)
          .tvFocusScale(scale = 1.04f)
          .clip(RoundedCornerShape(12.dp))
          .background(if (isSelected) AccentContainer else DarkCard)
          .border(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) AccentMain else CardBorder,
            shape = RoundedCornerShape(12.dp)
          )
          .clickable { onServerClick(server) },
        contentAlignment = Alignment.CenterStart
      ) {
        Text(
          text = server.name,
          modifier = Modifier.padding(horizontal = 16.dp),
          color = if (isSelected) AccentMain else TextPrimary,
          style = MaterialTheme.typography.bodyLarge,
          fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
        )
      }
    }
  }
}
