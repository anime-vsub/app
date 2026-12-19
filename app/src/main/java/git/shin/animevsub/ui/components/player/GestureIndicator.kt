package git.shin.animevsub.ui.components.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import git.shin.animevsub.ui.theme.CardBorder
import git.shin.animevsub.ui.theme.DarkCard

@Composable
fun GestureIndicator(
  icon: ImageVector,
  text: String,
  modifier: Modifier = Modifier
) {
  val shape = MaterialTheme.shapes.medium
  Column(
    modifier = modifier
      .clip(shape)
      .background(DarkCard.copy(alpha = 0.92f))
      .border(1.dp, CardBorder, shape)
      .padding(horizontal = 16.dp, vertical = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = Color.White,
      modifier = Modifier.size(28.dp)
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
      text = text,
      color = Color.White,
      style = MaterialTheme.typography.labelMedium
    )
  }
}
