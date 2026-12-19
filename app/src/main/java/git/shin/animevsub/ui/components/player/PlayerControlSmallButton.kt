package git.shin.animevsub.ui.components.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun PlayerControlSmallButton(
  icon: ImageVector,
  modifier: Modifier = Modifier,
  text: String? = null,
  onClick: () -> Unit
) {
  val shape = MaterialTheme.shapes.small
  Row(
    modifier = modifier
      .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
      .tvFocusScale(scale = 1.06f)
      .clip(shape)
      .background(Color.Black.copy(alpha = 0.32f))
      .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
      .clickable(onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center
  ) {
    Icon(
      imageVector = icon,
      contentDescription = text,
      tint = Color.White,
      modifier = Modifier.size(20.dp)
    )
    if (text != null) {
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge
      )
    }
  }
}
