package git.shin.animevsub.ui.components.player.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import git.shin.animevsub.ui.theme.AccentContainer
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.TextPrimary
import git.shin.animevsub.ui.utils.tvFocusScale

@Composable
fun SideMenuOptionChip(text: String, isSelected: Boolean, onClick: () -> Unit) {
  val shape = MaterialTheme.shapes.small
  TextButton(
    onClick = onClick,
    colors = ButtonDefaults.textButtonColors(
      contentColor = if (isSelected) AccentMain else TextPrimary
    ),
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    modifier = Modifier
      .height(48.dp)
      .tvFocusScale(scale = 1.05f)
      .clip(shape)
      .background(if (isSelected) AccentContainer else Color.Transparent)
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge,
      fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
    )
  }
}
