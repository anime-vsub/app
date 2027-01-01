package git.shin.animevsub.ui.components.holiday

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import git.shin.animevsub.R
import git.shin.animevsub.ui.components.christmas.ChristmasCardWreath
import git.shin.animevsub.ui.components.christmas.ChristmasGreetingBanner
import git.shin.animevsub.ui.components.christmas.ChristmasIconDisc
import git.shin.animevsub.ui.components.christmas.ChristmasIconRing
import git.shin.animevsub.ui.components.christmas.ChristmasPillButton
import git.shin.animevsub.ui.components.christmas.ChristmasRibbon
import git.shin.animevsub.ui.components.christmas.ChristmasSticker
import git.shin.animevsub.ui.components.christmas.daysUntilChristmas
import git.shin.animevsub.ui.theme.AccentMain
import git.shin.animevsub.ui.theme.HolidayTheme
import git.shin.animevsub.ui.theme.HolidayAccentDeep
import git.shin.animevsub.ui.theme.LunarCream
import git.shin.animevsub.ui.theme.LunarGold
import git.shin.animevsub.ui.theme.LunarInk
import git.shin.animevsub.ui.theme.LunarPeach
import git.shin.animevsub.ui.theme.LunarRed
import git.shin.animevsub.ui.theme.LunarRedDeep
import git.shin.animevsub.ui.theme.NewYearCyan
import git.shin.animevsub.ui.theme.NewYearGold
import git.shin.animevsub.ui.theme.NewYearGoldDeep
import git.shin.animevsub.ui.theme.NewYearInk
import git.shin.animevsub.ui.theme.NewYearPink
import git.shin.animevsub.ui.theme.NewYearSilver
import git.shin.animevsub.ui.theme.TextSecondary
import git.shin.animevsub.ui.theme.currentHolidayTheme
import git.shin.animevsub.ui.theme.daysUntilLunarNewYear
import git.shin.animevsub.ui.theme.daysUntilNewYear

/** Ribbon strip matching the active seasonal palette. */
@Composable
fun HolidayRibbon(
  modifier: Modifier = Modifier,
  thickness: Dp = 2.dp,
  alpha: Float = 0.9f
) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> ChristmasRibbon(
      modifier = modifier,
      thickness = thickness,
      alpha = alpha
    )
    HolidayTheme.NEW_YEAR -> Box(
      modifier = modifier
        .fillMaxWidth()
        .height(thickness)
        .background(
          Brush.horizontalGradient(
            listOf(
              NewYearGold.copy(alpha = alpha),
              NewYearCyan.copy(alpha = alpha),
              NewYearPink.copy(alpha = alpha),
              NewYearGold.copy(alpha = alpha)
            )
          )
        )
    )
    HolidayTheme.LUNAR_NEW_YEAR -> Box(
      modifier = modifier
        .fillMaxWidth()
        .height(thickness)
        .background(
          Brush.horizontalGradient(
            listOf(
              LunarRed.copy(alpha = alpha),
              LunarGold.copy(alpha = alpha),
              LunarRed.copy(alpha = alpha),
              LunarGold.copy(alpha = alpha)
            )
          )
        )
    )
    HolidayTheme.NONE -> Unit
  }
}

/** Primary festive action button for the active seasonal theme. */
@Composable
fun HolidayPillButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  compact: Boolean = false
) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> ChristmasPillButton(
      text = text,
      onClick = onClick,
      modifier = modifier,
      compact = compact
    )
    else -> FestivePillButton(
      text = text,
      onClick = onClick,
      modifier = modifier,
      compact = compact,
      startColor = when (currentHolidayTheme()) {
        HolidayTheme.NEW_YEAR -> NewYearGold
        HolidayTheme.LUNAR_NEW_YEAR -> LunarRed
        else -> AccentMain
      },
      endColor = when (currentHolidayTheme()) {
        HolidayTheme.NEW_YEAR -> NewYearGoldDeep
        HolidayTheme.LUNAR_NEW_YEAR -> LunarRedDeep
        HolidayTheme.CHRISTMAS -> AccentMain
        else -> HolidayAccentDeep
      },
      shadowColor = when (currentHolidayTheme()) {
        HolidayTheme.NEW_YEAR -> NewYearGoldDeep
        HolidayTheme.LUNAR_NEW_YEAR -> LunarRedDeep
        else -> HolidayAccentDeep
      },
      borderColor = when (currentHolidayTheme()) {
        HolidayTheme.NEW_YEAR -> NewYearSilver.copy(alpha = 0.75f)
        HolidayTheme.LUNAR_NEW_YEAR -> LunarGold.copy(alpha = 0.75f)
        else -> Color.White.copy(alpha = 0.25f)
      },
      textColor = if (currentHolidayTheme() == HolidayTheme.NEW_YEAR) NewYearInk else Color.White
    )
  }
}

@Composable
private fun FestivePillButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier,
  compact: Boolean,
  startColor: Color,
  endColor: Color,
  shadowColor: Color,
  borderColor: Color,
  textColor: Color
) {
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val scale by animateFloatAsState(
    targetValue = if (pressed) 0.96f else 1f,
    label = "holiday-pill-scale"
  )
  val shape = RoundedCornerShape(50)
  Box(
    modifier = modifier.graphicsLayer {
      scaleX = scale
      scaleY = scale
    }
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .offset(y = 3.dp)
        .clip(shape)
        .background(shadowColor.copy(alpha = 0.32f))
    )
    Box(
      modifier = Modifier
        .clip(shape)
        .background(Brush.linearGradient(listOf(startColor, endColor)))
        .border(1.dp, borderColor, shape)
        .clickable(
          interactionSource = interaction,
          indication = null,
          onClick = onClick
        )
        .padding(
          horizontal = if (compact) 15.dp else 22.dp,
          vertical = if (compact) 7.dp else 12.dp
        ),
      contentAlignment = Alignment.Center
    ) {
      Box(
        modifier = Modifier
          .matchParentSize()
          .background(
            Brush.verticalGradient(
              listOf(Color.White.copy(alpha = 0.22f), Color.Transparent)
            )
          )
      )
      Text(
        text = text,
        color = textColor,
        fontSize = if (compact) 11.5.sp else 14.sp,
        fontWeight = FontWeight.Bold
      )
    }
  }
}

/** Circular shortcut disc framed in the active seasonal style. */
@Composable
fun HolidayIconDisc(
  painter: Painter,
  contentDescription: String?,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  size: Dp = 48.dp,
  tint: Color? = null
) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> ChristmasIconDisc(
      painter = painter,
      contentDescription = contentDescription,
      onClick = onClick,
      modifier = modifier,
      size = size,
      tint = tint
    )
    else -> {
      val theme = currentHolidayTheme()
      val gradient = when (theme) {
        HolidayTheme.NEW_YEAR -> listOf(Color(0xFF1A2A5E), Color(0xFF0B1530))
        HolidayTheme.LUNAR_NEW_YEAR -> listOf(Color(0xFF4A1418), Color(0xFF2A0E12))
        else -> listOf(Color(0xFF222A44), Color(0xFF121728))
      }
      val borderColor = when (theme) {
        HolidayTheme.NEW_YEAR -> NewYearGold.copy(alpha = 0.7f)
        HolidayTheme.LUNAR_NEW_YEAR -> LunarGold.copy(alpha = 0.7f)
        else -> Color.White.copy(alpha = 0.2f)
      }
      Box(
        modifier = modifier
          .size(size)
          .clip(CircleShape)
          .background(Brush.linearGradient(gradient))
          .border(1.2.dp, borderColor, CircleShape)
          .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
      ) {
        Box(
          modifier = Modifier
            .matchParentSize()
            .background(
              Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.14f), Color.Transparent)
              )
            )
        )
        Image(
          painter = painter,
          contentDescription = contentDescription,
          colorFilter = tint?.let { ColorFilter.tint(it) },
          modifier = Modifier.size(size * 0.42f)
        )
      }
    }
  }
}

/** Navigation icon ring for the active holiday theme. */
@Composable
fun HolidayIconRing(
  modifier: Modifier = Modifier,
  selected: Boolean = false,
  size: Dp = 40.dp
) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> ChristmasIconRing(
      modifier = modifier,
      selected = selected,
      size = size
    )
    else -> {
      val theme = currentHolidayTheme()
      val ringColor = when (theme) {
        HolidayTheme.NEW_YEAR -> NewYearGold
        HolidayTheme.LUNAR_NEW_YEAR -> LunarGold
        else -> Color.White
      }
      val dotA = when (theme) {
        HolidayTheme.NEW_YEAR -> NewYearCyan
        HolidayTheme.LUNAR_NEW_YEAR -> LunarRed
        else -> Color.White
      }
      val dotB = when (theme) {
        HolidayTheme.NEW_YEAR -> NewYearPink
        HolidayTheme.LUNAR_NEW_YEAR -> LunarPeach
        else -> Color.White
      }
      Canvas(modifier = modifier.size(size)) {
        val ringRadius = this.size.minDimension / 2f - 2.dp.toPx()
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        drawCircle(
          color = ringColor.copy(alpha = if (selected) 0.95f else 0.5f),
          radius = ringRadius,
          center = center,
          style = Stroke(width = 1.6.dp.toPx())
        )
        repeat(8) { index ->
          val angle = Math.toRadians((index * 45).toDouble())
          val dotRadius = if (index % 2 == 0) 2.1.dp.toPx() else 1.6.dp.toPx()
          drawCircle(
            color = (if (index % 2 == 0) dotA else dotB)
              .copy(alpha = if (selected) 1f else 0.65f),
            radius = dotRadius,
            center = Offset(
              center.x + (ringRadius * kotlin.math.cos(angle)).toFloat(),
              center.y + (ringRadius * kotlin.math.sin(angle)).toFloat()
            )
          )
        }
      }
    }
  }
}

/** Decorative frame drawn across the bottom of poster cards. */
@Composable
fun HolidayCardDecoration(modifier: Modifier = Modifier) {
  val theme = currentHolidayTheme()
  if (theme == HolidayTheme.NONE) return
  if (theme == HolidayTheme.CHRISTMAS) {
    ChristmasCardWreath(modifier = modifier)
    return
  }
  Canvas(modifier = modifier) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@Canvas
    if (theme == HolidayTheme.NEW_YEAR) {
      drawRect(
        brush = Brush.horizontalGradient(
          listOf(
            Color.Transparent,
            NewYearGold.copy(alpha = 0.75f),
            NewYearCyan.copy(alpha = 0.75f),
            NewYearGold.copy(alpha = 0.75f),
            Color.Transparent
          )
        ),
        topLeft = Offset(0f, h - 2.dp.toPx()),
        size = Size(w, 1.8.dp.toPx())
      )
      drawMiniSparkle(Offset(w * 0.10f, h * 0.42f), 6.dp.toPx(), NewYearGold)
      drawMiniSparkle(Offset(w * 0.90f, h * 0.42f), 5.dp.toPx(), NewYearPink)
      drawCircle(
        color = NewYearCyan.copy(alpha = 0.8f),
        radius = 1.8.dp.toPx(),
        center = Offset(w * 0.5f, h * 0.32f)
      )
    } else {
      // Lunar: red-gold corner arcs and peach blossom dots.
      val cornerRadius = h * 0.75f
      drawArc(
        color = LunarGold.copy(alpha = 0.85f),
        startAngle = 0f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(-cornerRadius * 0.35f, h - cornerRadius * 1.65f),
        size = Size(cornerRadius, cornerRadius),
        style = Stroke(width = 2.dp.toPx())
      )
      drawArc(
        color = LunarGold.copy(alpha = 0.85f),
        startAngle = 90f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(w - cornerRadius * 0.65f, h - cornerRadius * 1.65f),
        size = Size(cornerRadius, cornerRadius),
        style = Stroke(width = 2.dp.toPx())
      )
      drawBlossom(Offset(w * 0.14f, h * 0.36f), 3.6.dp.toPx(), LunarPeach)
      drawBlossom(Offset(w * 0.86f, h * 0.36f), 3.2.dp.toPx(), LunarPeach)
      drawRect(
        brush = Brush.horizontalGradient(
          listOf(Color.Transparent, LunarRed.copy(alpha = 0.8f), LunarGold.copy(alpha = 0.8f), Color.Transparent)
        ),
        topLeft = Offset(0f, h - 2.dp.toPx()),
        size = Size(w, 1.8.dp.toPx())
      )
    }
  }
}

private fun DrawScope.drawMiniSparkle(center: Offset, radius: Float, color: Color) {
  val vertical = Path().apply {
    moveTo(center.x, center.y - radius)
    lineTo(center.x + radius * 0.28f, center.y)
    lineTo(center.x, center.y + radius)
    lineTo(center.x - radius * 0.28f, center.y)
    close()
  }
  drawPath(vertical, color.copy(alpha = 0.9f))
  val horizontal = Path().apply {
    moveTo(center.x - radius, center.y)
    lineTo(center.x, center.y - radius * 0.28f)
    lineTo(center.x + radius, center.y)
    lineTo(center.x, center.y + radius * 0.28f)
    close()
  }
  drawPath(horizontal, color.copy(alpha = 0.9f))
}

private fun DrawScope.drawBlossom(center: Offset, radius: Float, color: Color) {
  repeat(5) { index ->
    val angle = Math.toRadians((index * 72.0 - 90.0))
    val offset = Offset(
      center.x + (radius * 0.9f * kotlin.math.cos(angle)).toFloat(),
      center.y + (radius * 0.9f * kotlin.math.sin(angle)).toFloat()
    )
    drawCircle(
      color = color.copy(alpha = 0.85f),
      radius = radius * 0.7f,
      center = offset
    )
  }
  drawCircle(
    color = LunarGold,
    radius = radius * 0.35f,
    center = center
  )
}

/** Narrow ribbon shown under the player on the detail screen. */
@Composable
fun HolidayDetailRibbon() {
  val theme = currentHolidayTheme()
  if (theme == HolidayTheme.NONE) return
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    when (theme) {
      HolidayTheme.CHRISTMAS -> {
        ChristmasSticker(imageRes = R.drawable.xm_christmas_present_box)
        Spacer(modifier = Modifier.width(10.dp))
        Text(
          text = stringResource(R.string.christmas_ribbon_message),
          color = TextSecondary,
          fontSize = 13.sp
        )
        Spacer(modifier = Modifier.weight(1f))
        ChristmasSticker(imageRes = R.drawable.xm_christmas_ornament_teardrop, size = 18.dp)
        Spacer(modifier = Modifier.width(6.dp))
        ChristmasSticker(imageRes = R.drawable.xm_candy_cane_classic, size = 18.dp)
      }
      HolidayTheme.NEW_YEAR -> {
        Text(text = "🎆", fontSize = 18.sp)
        Spacer(modifier = Modifier.width(10.dp))
        Text(
          text = stringResource(R.string.new_year_ribbon_message),
          color = TextSecondary,
          fontSize = 13.sp
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(text = "✨", fontSize = 15.sp)
      }
      HolidayTheme.LUNAR_NEW_YEAR -> {
        Text(text = "🧧", fontSize = 18.sp)
        Spacer(modifier = Modifier.width(10.dp))
        Text(
          text = stringResource(R.string.lunar_new_year_ribbon_message),
          color = TextSecondary,
          fontSize = 13.sp
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(text = "🌸", fontSize = 15.sp)
      }
      HolidayTheme.NONE -> Unit
    }
  }
}

/** Home screen greeting card/countdown for the active seasonal theme. */
@Composable
fun HolidayGreetingSection(
  onExplore: () -> Unit,
  modifier: Modifier = Modifier
) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> {
      val daysLeft = daysUntilChristmas()
      ChristmasGreetingBanner(
        modifier = modifier,
        title = if (daysLeft == 0) {
          stringResource(R.string.christmas_greeting_title)
        } else {
          stringResource(R.string.christmas_greeting_countdown_title)
        },
        subtitle = if (daysLeft == 0) {
          stringResource(R.string.christmas_greeting_subtitle)
        } else {
          stringResource(R.string.christmas_greeting_countdown, daysLeft)
        },
        badge = stringResource(R.string.christmas_banner_badge),
        action = stringResource(R.string.christmas_banner_cta),
        onClick = onExplore
      )
    }
    HolidayTheme.NEW_YEAR -> {
      val daysLeft = daysUntilNewYear()
      val title = stringResource(
        if (daysLeft == 0) R.string.new_year_greeting_title else R.string.new_year_greeting_countdown_title
      )
      val subtitle = if (daysLeft == 0) {
        stringResource(R.string.new_year_greeting_subtitle)
      } else {
        stringResource(R.string.new_year_greeting_countdown, daysLeft)
      }
      HolidayGreetingCard(
        modifier = modifier,
        title = title,
        subtitle = subtitle,
        badge = stringResource(R.string.new_year_banner_badge),
        action = stringResource(R.string.new_year_banner_cta),
        onClick = onExplore,
        background = Brush.linearGradient(
          listOf(Color(0xFF101B44), Color(0xFF0B1026), Color(0xFF221E52))
        ),
        borderColor = NewYearGold.copy(alpha = 0.42f),
        titleColor = Color(0xFFF7F9FF),
        subtitleColor = Color(0xFFC5D1EC),
        badgeColor = NewYearGold,
        badgeTextColor = NewYearInk,
        artwork = { NewYearBannerArtwork() }
      )
    }
    HolidayTheme.LUNAR_NEW_YEAR -> {
      val daysLeft = daysUntilLunarNewYear()
      val title = stringResource(
        if (daysLeft == 0) {
          R.string.lunar_new_year_greeting_title
        } else {
          R.string.lunar_new_year_greeting_countdown_title
        }
      )
      val subtitle = if (daysLeft == 0) {
        stringResource(R.string.lunar_new_year_greeting_subtitle)
      } else {
        stringResource(R.string.lunar_new_year_greeting_countdown, daysLeft)
      }
      HolidayGreetingCard(
        modifier = modifier,
        title = title,
        subtitle = subtitle,
        badge = stringResource(R.string.lunar_new_year_banner_badge),
        action = stringResource(R.string.lunar_new_year_banner_cta),
        onClick = onExplore,
        background = Brush.linearGradient(
          listOf(Color(0xFF7A1619), Color(0xFF4A0E12), Color(0xFF2A080C))
        ),
        borderColor = LunarGold.copy(alpha = 0.5f),
        titleColor = LunarCream,
        subtitleColor = Color(0xFFF1D5BC),
        badgeColor = LunarGold,
        badgeTextColor = LunarInk,
        artwork = { LunarBannerArtwork() }
      )
    }
    HolidayTheme.NONE -> Unit
  }
}

@Composable
private fun HolidayGreetingCard(
  title: String,
  subtitle: String,
  badge: String?,
  action: String?,
  onClick: (() -> Unit)?,
  background: Brush,
  borderColor: Color,
  titleColor: Color,
  subtitleColor: Color,
  badgeColor: Color,
  badgeTextColor: Color,
  artwork: @Composable () -> Unit,
  modifier: Modifier = Modifier
) {
  val shape = RoundedCornerShape(24.dp)
  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(172.dp)
      .padding(horizontal = 16.dp)
      .clip(shape)
      .background(background)
      .border(1.dp, borderColor, shape)
  ) {
    Row(
      modifier = Modifier
        .fillMaxSize()
        .padding(start = 18.dp, end = 8.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.Center
      ) {
        if (badge != null) {
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(50))
              .background(badgeColor)
              .padding(horizontal = 9.dp, vertical = 3.dp)
          ) {
            Text(
              text = badge,
              color = badgeTextColor,
              fontSize = 9.sp,
              fontWeight = FontWeight.SemiBold,
              letterSpacing = 0.4.sp
            )
          }
          Spacer(modifier = Modifier.height(7.dp))
        }
        Text(
          text = title,
          color = titleColor,
          fontSize = 17.sp,
          lineHeight = 21.sp,
          fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(5.dp))
        Text(
          text = subtitle,
          color = subtitleColor,
          fontSize = 11.5.sp,
          lineHeight = 16.sp,
          maxLines = 3
        )
        if (action != null && onClick != null) {
          Spacer(modifier = Modifier.height(10.dp))
          HolidayPillButton(
            text = action,
            onClick = onClick,
            compact = true
          )
        }
      }
      Box(
        modifier = Modifier
          .width(140.dp)
          .height(160.dp),
        contentAlignment = Alignment.Center
      ) {
        artwork()
      }
    }
  }
}

@Composable
private fun NewYearBannerArtwork() {
  val transition = rememberInfiniteTransition(label = "new-year-art")
  val burst by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(2200, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "banner-firework"
  )
  val twinkle by transition.animateFloat(
    initialValue = 0.4f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(1300, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse
    ),
    label = "banner-twinkle"
  )
  Canvas(modifier = Modifier.fillMaxSize()) {
    val w = size.width
    val h = size.height
    // Night-sky glow.
    drawCircle(
      brush = Brush.radialGradient(
        listOf(NewYearGold.copy(alpha = 0.18f), Color.Transparent),
        center = Offset(w * 0.55f, h * 0.46f),
        radius = w * 0.62f
      ),
      radius = w * 0.62f,
      center = Offset(w * 0.55f, h * 0.46f)
    )
    drawFirework(
      center = Offset(w * 0.52f, h * 0.38f),
      radius = w * 0.30f,
      progress = (burst * 1.15f) % 1f,
      color = NewYearGold,
      rays = 12
    )
    drawFirework(
      center = Offset(w * 0.78f, h * 0.60f),
      radius = w * 0.20f,
      progress = (burst * 1.15f + 0.45f) % 1f,
      color = NewYearCyan,
      rays = 10
    )
    drawFirework(
      center = Offset(w * 0.30f, h * 0.66f),
      radius = w * 0.16f,
      progress = (burst * 1.15f + 0.75f) % 1f,
      color = NewYearPink,
      rays = 8
    )
    val stars = listOf(
      0.20f to 0.18f,
      0.70f to 0.18f,
      0.88f to 0.34f,
      0.14f to 0.44f,
      0.58f to 0.78f
    )
    stars.forEachIndexed { index, (sx, sy) ->
      drawSparkle(
        center = Offset(w * sx, h * sy),
        radius = 5.dp.toPx() * (if (index % 2 == 0) 1f else 0.75f),
        color = listOf(NewYearGold, NewYearCyan, NewYearPink, NewYearSilver)[index % 4]
          .copy(alpha = 0.5f + 0.5f * twinkle)
      )
    }
  }
}

@Composable
private fun LunarBannerArtwork() {
  val transition = rememberInfiniteTransition(label = "lunar-art")
  val bob by transition.animateFloat(
    initialValue = -3f,
    targetValue = 3f,
    animationSpec = infiniteRepeatable(
      animation = tween(3000, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse
    ),
    label = "lunar-bob"
  )
  val twinkle by transition.animateFloat(
    initialValue = 0.45f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(1500, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse
    ),
    label = "lunar-glint"
  )
  Canvas(
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer { translationY = bob * 0.4f }
  ) {
    val w = size.width
    val h = size.height
    // Warm paper moon behind the scene.
    drawCircle(
      color = LunarGold.copy(alpha = 0.16f),
      radius = w * 0.42f,
      center = Offset(w * 0.58f, h * 0.48f)
    )
    drawCircle(
      color = LunarCream.copy(alpha = 0.20f),
      radius = w * 0.32f,
      center = Offset(w * 0.58f, h * 0.48f)
    )
    // Apricot branch rising from the bottom right.
    val branch = Path().apply {
      moveTo(w * 0.96f, h * 0.90f)
      quadraticBezierTo(w * 0.68f, h * 0.74f, w * 0.30f, h * 0.60f)
    }
    drawPath(
      path = branch,
      color = Color(0xFF6B3A24).copy(alpha = 0.9f),
      style = Stroke(width = 3.2.dp.toPx())
    )
    val blossomSpots = listOf(
      Triple(0.40f, 0.63f, 1f),
      Triple(0.56f, 0.70f, 0.85f),
      Triple(0.72f, 0.75f, 1f),
      Triple(0.30f, 0.56f, 0.75f),
      Triple(0.82f, 0.82f, 0.8f)
    )
    blossomSpots.forEach { (fx, fy, scale) ->
      drawBlossom(
        center = Offset(w * fx, h * fy),
        radius = 7.dp.toPx() * scale,
        color = LunarPeach.copy(alpha = 0.65f + 0.35f * twinkle)
      )
    }
    // Hanging Tết lantern.
    val cx = w * 0.50f
    drawLine(
      color = LunarGold.copy(alpha = 0.8f),
      start = Offset(cx, 0f),
      end = Offset(cx, h * 0.16f),
      strokeWidth = 1.6.dp.toPx()
    )
    drawRoundRect(
      color = LunarGold,
      topLeft = Offset(cx - w * 0.11f, h * 0.15f),
      size = Size(w * 0.22f, 4.dp.toPx()),
      cornerRadius = CornerRadius(2.dp.toPx())
    )
    drawRoundRect(
      brush = Brush.verticalGradient(listOf(LunarRed, LunarRedDeep)),
      topLeft = Offset(cx - w * 0.16f, h * 0.18f),
      size = Size(w * 0.32f, h * 0.24f),
      cornerRadius = CornerRadius(w * 0.14f)
    )
    drawLine(
      color = LunarGold.copy(alpha = 0.35f),
      start = Offset(cx, h * 0.20f),
      end = Offset(cx, h * 0.40f),
      strokeWidth = 1.2.dp.toPx()
    )
    drawRoundRect(
      color = LunarGold,
      topLeft = Offset(cx - w * 0.11f, h * 0.41f),
      size = Size(w * 0.22f, 4.dp.toPx()),
      cornerRadius = CornerRadius(2.dp.toPx())
    )
    drawLine(
      color = LunarGold,
      start = Offset(cx, h * 0.44f),
      end = Offset(cx, h * 0.54f),
      strokeWidth = 2.dp.toPx()
    )
    drawCircle(
      color = LunarGold,
      radius = 3.dp.toPx(),
      center = Offset(cx, h * 0.44f)
    )
    // Tiny glints.
    drawSparkle(
      center = Offset(w * 0.22f, h * 0.24f),
      radius = 5.dp.toPx(),
      color = LunarGold.copy(alpha = 0.45f + 0.45f * twinkle)
    )
    drawSparkle(
      center = Offset(w * 0.82f, h * 0.22f),
      radius = 4.dp.toPx(),
      color = LunarPeach.copy(alpha = 0.45f + 0.45f * twinkle)
    )
  }
}
