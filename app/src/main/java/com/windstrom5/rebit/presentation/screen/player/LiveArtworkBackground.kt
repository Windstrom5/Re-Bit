package com.windstrom5.rebit.presentation.screen.player

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import kotlin.math.cos
import kotlin.math.sin

/**
 * YT Music style "living" background: soft blobs in the artwork's colours drift slowly while
 * music plays. Time only advances on frames while playing, and only the draw phase reads it,
 * so the screen never recomposes for it. Stays still when the system has animations turned off.
 */
@Composable
internal fun Modifier.liveArtworkBackground(colors: PlayerColors, playing: Boolean): Modifier {
    val context = LocalContext.current
    val motionOff = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing, motionOff) {
        if (!playing || motionOff) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                time.floatValue += (now - last) / 1_000_000_000f
                last = now
            }
        }
    }
    return drawBehind {
        val t = time.floatValue
        val w = size.width
        val h = size.height
        drawRect(
            Brush.verticalGradient(
                0f to colors.glow.copy(alpha = 0.45f),
                0.55f to colors.deep.copy(alpha = 0.30f),
                1f to Color.Transparent
            )
        )
        // Incommensurate periods (~30-60 s) so the pattern never visibly repeats.
        blob(colors.glow, 0.40f, Offset(w * (0.30f + 0.25f * sin(t * 0.21f)), h * (0.18f + 0.10f * cos(t * 0.17f))), w * 0.90f)
        blob(colors.deep, 0.38f, Offset(w * (0.75f + 0.20f * cos(t * 0.13f)), h * (0.42f + 0.12f * sin(t * 0.19f))), w * 1.00f)
        blob(colors.accent, 0.20f, Offset(w * (0.50f + 0.30f * sin(t * 0.11f + 2f)), h * (0.28f + 0.14f * sin(t * 0.23f + 1f))), w * 0.75f)
    }
}

private fun DrawScope.blob(color: Color, alpha: Float, center: Offset, radius: Float) {
    drawCircle(
        Brush.radialGradient(listOf(color.copy(alpha = alpha), Color.Transparent), center = center, radius = radius),
        radius = radius,
        center = center
    )
}
