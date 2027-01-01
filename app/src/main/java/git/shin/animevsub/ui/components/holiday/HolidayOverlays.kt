package git.shin.animevsub.ui.components.holiday

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import git.shin.animevsub.ui.components.christmas.ChristmasTopGarland
import git.shin.animevsub.ui.components.christmas.SnowfallOverlay
import git.shin.animevsub.ui.theme.HolidayTheme
import git.shin.animevsub.ui.theme.LunarCream
import git.shin.animevsub.ui.theme.LunarGold
import git.shin.animevsub.ui.theme.LunarPeach
import git.shin.animevsub.ui.theme.LunarRed
import git.shin.animevsub.ui.theme.LunarRedDeep
import git.shin.animevsub.ui.theme.NewYearCyan
import git.shin.animevsub.ui.theme.NewYearGold
import git.shin.animevsub.ui.theme.NewYearMidnight
import git.shin.animevsub.ui.theme.NewYearPink
import git.shin.animevsub.ui.theme.NewYearSilver
import git.shin.animevsub.ui.theme.currentHolidayTheme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Full-screen seasonal particle overlay for every non-Christmas holiday. */
@Composable
fun HolidayOverlay(modifier: Modifier = Modifier) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> SnowfallOverlay(modifier = modifier)
    HolidayTheme.NEW_YEAR -> NewYearSparkleOverlay(modifier = modifier)
    HolidayTheme.LUNAR_NEW_YEAR -> BlossomFallOverlay(modifier = modifier)
    HolidayTheme.NONE -> Unit
  }
}

/** Top-of-screen seasonal decoration, drawn above every screen. */
@Composable
fun HolidayTopDecoration(modifier: Modifier = Modifier) {
  when (currentHolidayTheme()) {
    HolidayTheme.CHRISTMAS -> ChristmasTopGarland(modifier = modifier)
    HolidayTheme.NEW_YEAR -> NewYearTopDecoration(modifier = modifier)
    HolidayTheme.LUNAR_NEW_YEAR -> LunarTopDecoration(modifier = modifier)
    HolidayTheme.NONE -> Unit
  }
}

private data class SparkleParticle(
  val x: Float,
  val size: Float,
  val speed: Float,
  val phase: Float,
  val sway: Float,
  val colorIndex: Int,
  val star: Boolean
)

private fun buildSparkles(count: Int, seed: Int): List<SparkleParticle> {
  val random = Random(seed)
  return List(count) {
    SparkleParticle(
      x = random.nextFloat(),
      size = 1.6f + random.nextFloat() * 3.2f,
      speed = 0.22f + random.nextFloat() * 0.55f,
      phase = random.nextFloat(),
      sway = 0.012f + random.nextFloat() * 0.04f,
      colorIndex = random.nextInt(4),
      star = random.nextFloat() < 0.35f
    )
  }
}

private val newYearSparkleColors = listOf(
  NewYearGold,
  NewYearCyan,
  NewYearPink,
  NewYearSilver
)

/** Slow drifting confetti stars in gold, cyan, pink and silver. */
@Composable
private fun NewYearSparkleOverlay(
  modifier: Modifier = Modifier,
  count: Int = 28
) {
  val particles = remember(count) { buildSparkles(count, seed = 101) }
  val transition = rememberInfiniteTransition(label = "new-year-sparkles")
  val progress by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 11000, easing = LinearEasing)
    ),
    label = "new-year-progress"
  )

  Canvas(modifier = modifier) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@Canvas
    particles.forEach { particle ->
      val t = (progress + particle.phase) % 1f
      val y = (t * 1.2f - 0.1f) * h
      val x = (particle.x + sin(t * 6.283f + particle.phase * 9f) * particle.sway) * w
      val color = newYearSparkleColors[particle.colorIndex]
      val twinkle = 0.35f + 0.65f * kotlin.math.abs(sin(t * 18f + particle.phase * 5f))
      if (particle.star) {
        drawSparkle(
          center = Offset(x, y),
          radius = particle.size * 1.6f,
          color = color.copy(alpha = 0.75f * twinkle)
        )
      } else {
        drawCircle(
          color = color.copy(alpha = 0.55f * twinkle),
          radius = particle.size * 0.55f,
          center = Offset(x, y)
        )
      }
    }
  }
}

private data class LanternSpec(
  val x: Float,
  val size: Dp,
  val thread: Dp,
  val phase: Float
)

private data class Petal(
  val x: Float,
  val size: Float,
  val speed: Float,
  val phase: Float,
  val sway: Float,
  val rotation: Float,
  val colorIndex: Int
)

private fun buildPetals(count: Int, seed: Int): List<Petal> {
  val random = Random(seed)
  return List(count) {
    Petal(
      x = random.nextFloat(),
      size = 2.4f + random.nextFloat() * 3.4f,
      speed = 0.28f + random.nextFloat() * 0.42f,
      phase = random.nextFloat(),
      sway = 0.02f + random.nextFloat() * 0.05f,
      rotation = random.nextFloat() * 360f,
      colorIndex = random.nextInt(3)
    )
  }
}

private val blossomColors = listOf(
  LunarPeach,
  Color(0xFFFFD1DC),
  LunarCream
)

/** Falling apricot/peach blossom petals for Tết. */
@Composable
private fun BlossomFallOverlay(
  modifier: Modifier = Modifier,
  count: Int = 22
) {
  val petals = remember(count) { buildPetals(count, seed = 207) }
  val transition = rememberInfiniteTransition(label = "lunar-petals")
  val progress by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 13000, easing = LinearEasing)
    ),
    label = "lunar-petal-progress"
  )

  Canvas(modifier = modifier) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@Canvas
    petals.forEach { petal ->
      val t = (progress + petal.phase) % 1f
      val y = (t * 1.22f - 0.12f) * h
      val x = (petal.x + sin(t * 6.283f + petal.phase * 7f) * petal.sway) * w
      val center = Offset(x, y)
      rotate(degrees = petal.rotation + t * 240f, pivot = center) {
        drawOval(
          color = blossomColors[petal.colorIndex].copy(alpha = 0.55f),
          topLeft = Offset(center.x - petal.size, center.y - petal.size * 0.55f),
          size = Size(petal.size * 2f, petal.size * 1.1f)
        )
      }
    }
  }
}

/** Four-point sparkle drawn as two thin diamonds. */
internal fun DrawScope.drawSparkle(center: Offset, radius: Float, color: Color) {
  val path = Path().apply {
    moveTo(center.x, center.y - radius)
    lineTo(center.x + radius * 0.28f, center.y)
    lineTo(center.x, center.y + radius)
    lineTo(center.x - radius * 0.28f, center.y)
    close()
  }
  drawPath(path, color)
  val wide = Path().apply {
    moveTo(center.x - radius, center.y)
    lineTo(center.x, center.y - radius * 0.28f)
    lineTo(center.x + radius, center.y)
    lineTo(center.x, center.y + radius * 0.28f)
    close()
  }
  drawPath(wide, color)
}

/** Firework burst drawn with radial rays and trailing dots. */
internal fun DrawScope.drawFirework(
  center: Offset,
  radius: Float,
  progress: Float,
  color: Color,
  rays: Int = 12
) {
  val eased = progress.coerceIn(0f, 1f)
  val alpha = (1f - eased * 0.65f)
  drawCircle(
    color = color.copy(alpha = 0.14f * alpha),
    radius = radius * 1.25f,
    center = center
  )
  repeat(rays) { index ->
    val angle = Math.toRadians((index * (360.0 / rays) - 90.0))
    val dirX = cos(angle).toFloat()
    val dirY = sin(angle).toFloat()
    val inner = radius * (0.16f + eased * 0.28f)
    val outer = radius * (0.55f + eased * 0.45f)
    val start = Offset(center.x + dirX * inner, center.y + dirY * inner)
    val end = Offset(center.x + dirX * outer, center.y + dirY * outer)
    drawLine(
      color = color.copy(alpha = 0.85f * alpha),
      start = start,
      end = end,
      strokeWidth = 2.2f
    )
    drawCircle(
      color = color.copy(alpha = alpha),
      radius = radius * 0.055f,
      center = end
    )
  }
  drawCircle(
    color = Color.White.copy(alpha = 0.75f * alpha),
    radius = radius * 0.09f,
    center = center
  )
}

@Composable
private fun NewYearTopDecoration(modifier: Modifier = Modifier) {
  val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val bandHeight = statusBar + 76.dp
  val transition = rememberInfiniteTransition(label = "new-year-top")
  val burst by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 2600, easing = LinearEasing),
      repeatMode = RepeatMode.Restart
    ),
    label = "firework-burst"
  )
  val shimmer by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 3200, easing = LinearEasing)
    ),
    label = "top-shimmer"
  )

  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(bandHeight)
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(bandHeight)
        .background(
          Brush.verticalGradient(
            listOf(
              NewYearMidnight.copy(alpha = 0.66f),
              NewYearMidnight.copy(alpha = 0.22f),
              Color.Transparent
            )
          )
        )
    )
    Canvas(modifier = Modifier.fillMaxSize()) {
      val w = size.width
      val h = size.height
      if (w <= 0f || h <= 0f) return@Canvas
      val top = statusBar.toPx() + 12.dp.toPx()
      val bursts = listOf(
        Triple(0.16f, 0.00f, NewYearGold),
        Triple(0.48f, 0.35f, NewYearCyan),
        Triple(0.82f, 0.65f, NewYearPink)
      )
      bursts.forEach { (fx, offset, color) ->
        val phase = (burst + offset) % 1f
        drawFirework(
          center = Offset(w * fx, top + 12.dp.toPx()),
          radius = 28.dp.toPx(),
          progress = phase,
          color = color,
          rays = if (fx < 0.5f) 10 else 14
        )
      }
      // Small static stars scattered between bursts.
      val stars = listOf(
        0.30f to 0.22f,
        0.64f to 0.16f,
        0.92f to 0.32f,
        0.06f to 0.38f
      )
      stars.forEachIndexed { index, (sx, sy) ->
        val alpha = 0.35f + 0.55f * kotlin.math.abs(sin((shimmer + index * 0.23f) * 6.283f))
        drawSparkle(
          center = Offset(w * sx, top + h * sy * 0.55f),
          radius = 4.2.dp.toPx(),
          color = newYearSparkleColors[index % newYearSparkleColors.size].copy(alpha = alpha)
        )
      }
      // Thin festive hairline under the status bar.
      drawRect(
        brush = Brush.horizontalGradient(
          listOf(
            NewYearGold.copy(alpha = 0.0f),
            NewYearGold.copy(alpha = 0.85f),
            NewYearCyan.copy(alpha = 0.85f),
            NewYearPink.copy(alpha = 0.85f),
            NewYearGold.copy(alpha = 0.0f)
          )
        ),
        topLeft = Offset(0f, statusBar.toPx() + 2.dp.toPx()),
        size = Size(w, 1.6.dp.toPx())
      )
    }
  }
}

@Composable
private fun LunarTopDecoration(modifier: Modifier = Modifier) {
  val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val bandHeight = statusBar + 74.dp
  val transition = rememberInfiniteTransition(label = "lunar-top")
  val swing by transition.animateFloat(
    initialValue = -1f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 2800),
      repeatMode = RepeatMode.Reverse
    ),
    label = "lantern-swing"
  )
  val twinkle by transition.animateFloat(
    initialValue = 0.4f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1200),
      repeatMode = RepeatMode.Reverse
    ),
    label = "lunar-twinkle"
  )

  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(bandHeight)
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(bandHeight)
        .background(
          Brush.verticalGradient(
            listOf(
              Color(0xFF1A0508).copy(alpha = 0.62f),
              Color(0xFF1A0508).copy(alpha = 0.18f),
              Color.Transparent
            )
          )
        )
    )
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
      val width = maxWidth
      val specs = listOf(
        LanternSpec(0.12f, 24.dp, 10.dp, -1f),
        LanternSpec(0.31f, 18.dp, 16.dp, 0.6f),
        LanternSpec(0.50f, 28.dp, 5.dp, -0.3f),
        LanternSpec(0.69f, 18.dp, 15.dp, 0.9f),
        LanternSpec(0.88f, 24.dp, 10.dp, -0.8f)
      )
      specs.forEach { spec ->
        Box(
          modifier = Modifier
            .offset(x = width * spec.x - spec.size / 2, y = statusBar - 4.dp)
            .graphicsLayer {
              rotationZ = swing * 2.6f * spec.phase
              transformOrigin = TransformOrigin(0.5f, 0f)
            }
        ) {
          Canvas(
            modifier = Modifier.size(spec.size, spec.thread + spec.size * 1.6f)
          ) {
            val w = size.width
            val threadLen = spec.thread.toPx()
            val bodyTop = threadLen + 2.dp.toPx()
            val bodyHeight = spec.size.toPx() * 1.05f
            val bodyWidth = spec.size.toPx()
            // Glow + hanging cord.
            drawCircle(
              brush = Brush.radialGradient(
                listOf(
                  NewYearGold.copy(alpha = 0.20f * twinkle),
                  Color.Transparent
                ),
                center = Offset(w / 2f, bodyTop + bodyHeight / 2f),
                radius = bodyWidth * 1.4f
              ),
              radius = bodyWidth * 1.4f,
              center = Offset(w / 2f, bodyTop + bodyHeight / 2f)
            )
            drawLine(
              color = LunarGold.copy(alpha = 0.75f),
              start = Offset(w / 2f, 0f),
              end = Offset(w / 2f, bodyTop),
              strokeWidth = 1.6f
            )
            // Lantern body.
            drawRoundRect(
              brush = Brush.verticalGradient(listOf(LunarRed, LunarRedDeep)),
              topLeft = Offset(0f, bodyTop),
              size = Size(bodyWidth, bodyHeight),
              cornerRadius = androidx.compose.ui.geometry.CornerRadius(bodyWidth * 0.42f)
            )
            // Gold caps.
            drawRoundRect(
              color = LunarGold,
              topLeft = Offset(w * 0.18f, bodyTop - 1.5.dp.toPx()),
              size = Size(w * 0.64f, 4.dp.toPx()),
              cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
            )
            drawRoundRect(
              color = LunarGold,
              topLeft = Offset(w * 0.18f, bodyTop + bodyHeight - 2.5.dp.toPx()),
              size = Size(w * 0.64f, 4.dp.toPx()),
              cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
            )
            // Vertical rib and tassel.
            drawLine(
              color = LunarGold.copy(alpha = 0.30f),
              start = Offset(w / 2f, bodyTop + 3.dp.toPx()),
              end = Offset(w / 2f, bodyTop + bodyHeight - 3.dp.toPx()),
              strokeWidth = 1.2f
            )
            val tasselTop = bodyTop + bodyHeight + 2.dp.toPx()
            drawLine(
              color = LunarGold,
              start = Offset(w / 2f, tasselTop),
              end = Offset(w / 2f, tasselTop + spec.size.toPx() * 0.42f),
              strokeWidth = 1.8f
            )
            drawCircle(
              color = LunarGold,
              radius = spec.size.toPx() * 0.10f,
              center = Offset(w / 2f, tasselTop)
            )
          }
        }
      }
      // Blossom specks along the top edge.
      Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val top = statusBar.toPx() + 2.dp.toPx()
        listOf(0.06f, 0.22f, 0.41f, 0.60f, 0.78f, 0.95f).forEachIndexed { index, fx ->
          val center = Offset(w * fx, top + (index % 2) * 5.dp.toPx())
          drawCircle(
            color = LunarPeach.copy(alpha = 0.55f + 0.3f * twinkle),
            radius = 2.4.dp.toPx(),
            center = center
          )
          drawCircle(
            color = LunarCream.copy(alpha = 0.55f),
            radius = 1.1.dp.toPx(),
            center = center
          )
        }
      }
    }
  }
}
