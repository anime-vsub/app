package git.shin.animevsub.ui.components.player.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import git.shin.animevsub.R
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun SettingsSubMenuContainer(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
  Column {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 4.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.tvFocusScale(scale = 1.08f)
      ) {
        Icon(
          Icons.AutoMirrored.Filled.ArrowBack,
          stringResource(R.string.back),
          tint = TextPrimary
        )
      }
      Text(
        text = title,
        color = TextPrimary,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(start = 8.dp)
      )
    }
    HorizontalDivider(color = CardBorder.copy(alpha = 0.7f))
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) { content() }
  }
}
