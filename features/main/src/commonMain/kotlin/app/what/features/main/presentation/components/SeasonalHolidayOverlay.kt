package app.what.schedule.features.main.presentation.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private data class SnowflakeParticle(
    val baseXRatio: Float,
    val startYRatio: Float,
    val radiusDp: Float,
    val fallSpeed: Float,
    val swayAmplitudeDp: Float,
    val swaySpeed: Float,
    val phaseOffset: Float,
    val baseAlpha: Float
)

private data class GarlandSpanSpec(
    val startXRatio: Float,
    val endXRatio: Float,
    val sagDp: Float
)

private data class GarlandBulbSpec(
    val spanIndex: Int,
    val tOnSpan: Float,
    val angleDeg: Float,
    val stemDp: Float,
    val scale: Float,
    val colorIndex: Int,
    val twinkleSpeed: Float,
    val twinklePhase: Float
)

private val GARLAND_BULB_COLORS = listOf(
    Color(0xFFFFC857), // тёплый золотой
    Color(0xFFFF6B6B), // ягодный красный
    Color(0xFF52D196), // хвойный изумруд
    Color(0xFF64B5F6), // ледяной голубой
    Color(0xFFFF9F68)  // мягкий мандариновый
)

private val GARLAND_SPANS = listOf(
    GarlandSpanSpec(0.00f, 0.19f, 6.0f),
    GarlandSpanSpec(0.19f, 0.41f, 9.0f),
    GarlandSpanSpec(0.41f, 0.60f, 5.5f),
    GarlandSpanSpec(0.60f, 0.82f, 8.5f),
    GarlandSpanSpec(0.82f, 1.00f, 6.5f)
)

private fun createGarlandBulbs(): List<GarlandBulbSpec> {
    val specs = mutableListOf<GarlandBulbSpec>()
    // Разнообразные углы и отступы, чтобы огоньки смотрели в разные стороны и выглядели живо
    val patterns = listOf(
        // (t, angleDeg, stemDp, scale)
        listOf(
            Triple(0.22f, -44f, 2.2f) to 0.92f,
            Triple(0.54f, 26f, 3.6f) to 1.12f,
            Triple(0.84f, 52f, 1.8f) to 0.86f
        ),
        listOf(
            Triple(0.18f, -58f, 3.2f) to 1.04f,
            Triple(0.47f, -16f, 2.0f) to 0.88f,
            Triple(0.76f, 38f, 3.8f) to 1.15f
        ),
        listOf(
            Triple(0.20f, 46f, 2.4f) to 0.94f,
            Triple(0.55f, -32f, 3.5f) to 1.08f,
            Triple(0.85f, 60f, 1.9f) to 0.84f
        ),
        listOf(
            Triple(0.17f, -52f, 2.8f) to 1.10f,
            Triple(0.49f, 22f, 1.7f) to 0.86f,
            Triple(0.80f, -38f, 3.6f) to 1.02f
        ),
        listOf(
            Triple(0.20f, 54f, 2.1f) to 0.90f,
            Triple(0.52f, -24f, 3.4f) to 1.14f,
            Triple(0.82f, 44f, 2.0f) to 0.92f
        )
    )
    var idx = 0
    for ((spanIdx, spanPattern) in patterns.withIndex()) {
        for ((triplet, scale) in spanPattern) {
            val (t, angle, stem) = triplet
            specs.add(
                GarlandBulbSpec(
                    spanIndex = spanIdx,
                    tOnSpan = t,
                    angleDeg = angle,
                    stemDp = stem,
                    scale = scale,
                    colorIndex = (idx + spanIdx) % GARLAND_BULB_COLORS.size,
                    twinkleSpeed = 1.6f + (idx % 4) * 0.45f,
                    twinklePhase = idx * 1.27f
                )
            )
            idx++
        }
    }
    return specs
}

private fun createSnowflakes(count: Int = 34): List<SnowflakeParticle> {
    val rng = Random(20261201)
    return List(count) {
        SnowflakeParticle(
            baseXRatio = rng.nextFloat(),
            startYRatio = rng.nextFloat(),
            radiusDp = 1.6f + rng.nextFloat() * 2.4f,
            fallSpeed = 0.016f + rng.nextFloat() * 0.028f,
            swayAmplitudeDp = 5f + rng.nextFloat() * 9f,
            swaySpeed = 0.35f + rng.nextFloat() * 0.55f,
            phaseOffset = rng.nextFloat() * (2f * PI.toFloat()),
            baseAlpha = 0.28f + rng.nextFloat() * 0.44f
        )
    }
}

/**
 * Ненавязчивый праздничный оверлей (верхняя гирлянда + лёгкий снегопад),
 * не перехватывает нажатия и учитывает светлую/тёмную тему и настройку анимаций.
 */
@Composable
fun SeasonalHolidayOverlay(
    animated: Boolean,
    modifier: Modifier = Modifier
) {
    val isDark = colorScheme.background.luminance() < 0.5f
    val snowflakes = remember { createSnowflakes() }
    val bulbs = remember { createGarlandBulbs() }
    val wirePath = remember { Path() }
    val bulbPath = remember { Path() }
    var elapsedSeconds by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(animated) {
        if (!animated) {
            elapsedSeconds = 0f
            return@LaunchedEffect
        }
        var startNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) startNanos = frameNanos
                elapsedSeconds = (frameNanos - startNanos) / 1_000_000_000f
            }
        }
    }

    Box(modifier = modifier) {
        if (animated) {
            SnowfallCanvas(
                snowflakes = snowflakes,
                isDarkTheme = isDark,
                elapsedSecondsProvider = { elapsedSeconds },
                modifier = Modifier.fillMaxSize()
            )
        }

        TopGarlandCanvas(
            bulbs = bulbs,
            isDarkTheme = isDark,
            animated = animated,
            wirePath = wirePath,
            bulbPath = bulbPath,
            elapsedSecondsProvider = { elapsedSeconds },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .displayCutoutPadding()
                .statusBarsPadding()
                .height(30.dp)
        )
    }
}

@Composable
private fun SnowfallCanvas(
    snowflakes: List<SnowflakeParticle>,
    isDarkTheme: Boolean,
    elapsedSecondsProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val flakeColor = if (isDarkTheme) Color.White else Color(0xFF7CB9E8)

    Canvas(modifier = modifier) {
        val t = elapsedSecondsProvider()
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        for (flake in snowflakes) {
            val yProgress = (flake.startYRatio + t * flake.fallSpeed) % 1.06f
            val y = (yProgress - 0.03f) * h
            val swayPx = sin((t * flake.swaySpeed + flake.phaseOffset).toDouble()).toFloat() *
                flake.swayAmplitudeDp.dp.toPx()
            val x = (flake.baseXRatio * w + swayPx).coerceIn(0f, w)
            val radius = flake.radiusDp.dp.toPx()

            val edgeFade = when {
                y < h * 0.06f -> (y / (h * 0.06f)).coerceIn(0f, 1f)
                y > h * 0.90f -> ((h - y) / (h * 0.10f)).coerceIn(0f, 1f)
                else -> 1f
            }
            val alpha = flake.baseAlpha * edgeFade * if (isDarkTheme) 1f else 0.80f
            if (alpha <= 0.02f) continue

            val center = Offset(x, y)
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to flakeColor.copy(alpha = alpha),
                    0.5f to flakeColor.copy(alpha = alpha * 0.55f),
                    1.0f to Color.Transparent,
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )
        }
    }
}

@Composable
private fun TopGarlandCanvas(
    bulbs: List<GarlandBulbSpec>,
    isDarkTheme: Boolean,
    animated: Boolean,
    wirePath: Path,
    bulbPath: Path,
    elapsedSecondsProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val wireColor = if (isDarkTheme) {
        Color.White.copy(alpha = 0.24f)
    } else {
        colorScheme.onSurface.copy(alpha = 0.20f)
    }
    val socketColor = if (isDarkTheme) {
        Color(0xFF2B303A)
    } else {
        colorScheme.onSurface.copy(alpha = 0.42f)
    }

    Canvas(modifier = modifier) {
        val t = if (animated) elapsedSecondsProvider() else 0f
        val w = size.width
        if (w <= 0f) return@Canvas

        val baseY = 1.dp.toPx()

        wirePath.reset()
        wirePath.moveTo(0f, baseY)
        for (span in GARLAND_SPANS) {
            val startX = span.startXRatio * w
            val endX = span.endXRatio * w
            val midX = (startX + endX) * 0.5f
            val sagPx = span.sagDp.dp.toPx()
            wirePath.quadraticTo(midX, baseY + sagPx * 2f, endX, baseY)
        }

        drawPath(
            path = wirePath,
            color = wireColor,
            style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round)
        )

        val baseBulbW = 4.6.dp.toPx()
        val baseBulbH = 6.8.dp.toPx()
        val baseCapW = 2.8.dp.toPx()
        val baseCapH = 2.0.dp.toPx()
        val baseGlowRadius = 10.5.dp.toPx()

        for (bulb in bulbs) {
            val span = GARLAND_SPANS[bulb.spanIndex]
            val startX = span.startXRatio * w
            val endX = span.endXRatio * w
            val sagPx = span.sagDp.dp.toPx()
            val u = bulb.tOnSpan
            val invU = 1f - u

            // Точка на квадратичной кривой Безье провода (P0 = baseY, P1 = baseY + 2*sag, P2 = baseY)
            val anchorX = startX + (endX - startX) * u
            val anchorY = (invU * invU * baseY) +
                (2f * invU * u * (baseY + sagPx * 2f)) +
                (u * u * baseY)

            val bulbColor = GARLAND_BULB_COLORS[bulb.colorIndex]
            val pulse = if (animated) {
                0.52f + 0.48f * sin((t * bulb.twinkleSpeed + bulb.twinklePhase).toDouble()).toFloat()
            } else {
                0.82f
            }

            val stemPx = bulb.stemDp.dp.toPx()
            val bulbW = baseBulbW * bulb.scale
            val bulbH = baseBulbH * bulb.scale
            val capW = baseCapW * bulb.scale
            val capH = baseCapH * bulb.scale
            val glowRadius = baseGlowRadius * bulb.scale

            // Небольшое живое покачивание кончика от движения воздуха
            val dynamicSwayDeg = if (animated) {
                sin((t * 1.15f + bulb.twinklePhase).toDouble()).toFloat() * 3.5f
            } else {
                0f
            }

            withTransform({
                translate(left = anchorX, top = anchorY)
                rotate(degrees = bulb.angleDeg + dynamicSwayDeg, pivot = Offset.Zero)
            }) {
                // Короткий отвод провода к лампочке
                drawLine(
                    color = wireColor,
                    start = Offset.Zero,
                    end = Offset(0f, stemPx),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round
                )

                val bulbTopY = stemPx + capH * 0.85f
                val bellyY = bulbTopY + bulbH * 0.42f
                val glowCenter = Offset(0f, bellyY)

                // Мягкий радиальный ореол
                val glowAlpha = (if (isDarkTheme) 0.46f else 0.30f) * pulse
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            bulbColor.copy(alpha = glowAlpha),
                            bulbColor.copy(alpha = 0f)
                        ),
                        center = glowCenter,
                        radius = glowRadius
                    ),
                    radius = glowRadius,
                    center = glowCenter
                )

                // Цоколь
                drawRoundRect(
                    color = socketColor,
                    topLeft = Offset(-capW * 0.5f, stemPx),
                    size = Size(capW, capH),
                    cornerRadius = CornerRadius(capW * 0.25f, capW * 0.25f)
                )

                // Каплевидная стеклянная колба лампочки
                bulbPath.reset()
                bulbPath.moveTo(-bulbW * 0.28f, bulbTopY)
                bulbPath.cubicTo(
                    -bulbW * 0.62f, bulbTopY + bulbH * 0.32f,
                    -bulbW * 0.44f, bulbTopY + bulbH * 0.78f,
                    0f, bulbTopY + bulbH
                )
                bulbPath.cubicTo(
                    bulbW * 0.44f, bulbTopY + bulbH * 0.78f,
                    bulbW * 0.62f, bulbTopY + bulbH * 0.32f,
                    bulbW * 0.28f, bulbTopY
                )
                bulbPath.close()

                drawPath(
                    path = bulbPath,
                    color = bulbColor.copy(alpha = 0.58f + 0.42f * pulse)
                )

                // Светлая нить накала / блик внутри лампочки
                drawOval(
                    color = Color.White.copy(alpha = 0.60f * pulse),
                    topLeft = Offset(-bulbW * 0.16f, bulbTopY + bulbH * 0.24f),
                    size = Size(bulbW * 0.32f, bulbH * 0.42f)
                )
            }
        }
    }
}
