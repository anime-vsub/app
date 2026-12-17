package git.shin.animevsub.ui.components.anime

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import git.shin.animevsub.R
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.StarColor
import git.shin.animevsub.ui.theme.TextPrimary

/**
 * Follow / unfollow toggle shown inside the long-press preview sheet.
 * While the toggle request is in flight the icon is replaced by a
 * spinner so the button never shows an optimistic state the server has
 * not confirmed yet.
 */
@Composable
fun AnimePreviewFollowButton(
  isFollowed: Boolean,
  isLoading: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = modifier
      .height(48.dp)
      .clip(RoundedCornerShape(12.dp))
      .background(Color.White.copy(alpha = 0.10f))
      .clickable(enabled = !isLoading) { onClick() }
      .padding(horizontal = 18.dp)
  ) {
    if (isLoading) {
      CircularProgressIndicator(
        modifier = Modifier.size(18.dp),
        strokeWidth = 2.dp,
        color = AccentMain
      )
    } else {
      Icon(
        imageVector = if (isFollowed) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
        contentDescription = null,
        tint = if (isFollowed) StarColor else TextPrimary,
        modifier = Modifier.size(20.dp)
      )
    }
    Spacer(modifier = Modifier.width(8.dp))
    Text(
      text = when {
        isLoading -> stringResource(R.string.follow_loading)
        isFollowed -> stringResource(R.string.followed)
        else -> stringResource(R.string.follow)
      },
      color = TextPrimary,
      fontSize = 14.sp,
      fontWeight = FontWeight.SemiBold
    )
  }
}
