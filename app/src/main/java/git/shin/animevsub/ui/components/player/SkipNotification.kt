package git.shin.animevsub.ui.components.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import git.shin.animevsub.R
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.DarkCard
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.theme.TextSecondary

@Composable
fun SkipNotification(
  text: String,
  secondsRemaining: Int,
  onSkip: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier
) {
  val shape = MaterialTheme.shapes.medium
  Box(
    modifier = modifier
      .clip(shape)
      .background(DarkCard.copy(alpha = 0.94f))
      .border(1.dp, CardBorder, shape)
      .padding(start = 4.dp, end = 4.dp)
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
      Column(
        modifier = Modifier
          .clickable(onClick = onSkip)
          .padding(horizontal = 10.dp, vertical = 9.dp)
      ) {
        Text(
          text = text,
          color = TextPrimary,
          style = MaterialTheme.typography.labelLarge
        )
        Text(
          text = pluralStringResource(
            R.plurals.seconds_remaining,
            secondsRemaining,
            secondsRemaining
          ),
          color = TextSecondary,
          style = MaterialTheme.typography.labelSmall
        )
      }
      Box(
        modifier = Modifier
          .width(1.dp)
          .height(24.dp)
          .background(Color.White.copy(alpha = 0.12f))
      )
      IconButton(
        onClick = onClose,
        modifier = Modifier.size(48.dp)
      ) {
        Icon(
          imageVector = Icons.Default.Close,
          contentDescription = stringResource(R.string.close),
          tint = AccentMain,
          modifier = Modifier.size(18.dp)
        )
      }
    }
  }
}
