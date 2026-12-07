package net.tazhome.roccast.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Slider track: a sine wave for the filled part, a flat line with one dot per step
 * for the rest. The wave scrolls left while [moving] (audio is flowing) and holds still
 * otherwise.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WavySliderTrack(state: SliderState, moving: Boolean) {
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.secondaryContainer
    val tick = MaterialTheme.colorScheme.primary

    // Phase runs forever; it only shows when moving, since the wave freezes otherwise
    val phaseAnim = rememberInfiniteTransition(label = "wave")
    val phase by phaseAnim.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "phase",
    )
    // Ease the wave height between casting and idle
    val amp by animateFloatAsState(if (moving) 1f else 0.6f, tween(400), label = "amp")
    val frozenPhase = remember { 0f }

    Canvas(Modifier.fillMaxWidth().height(24.dp)) {
        val range = state.valueRange
        val fraction = ((state.value - range.start) / (range.endInclusive - range.start))
            .coerceIn(0f, 1f)
        val cy = size.height / 2
        val stroke = 5.dp.toPx()
        val gap = 8.dp.toPx() // room around the thumb
        val thumbX = size.width * fraction
        val waveEnd = thumbX - gap
        val lineStart = thumbX + gap

        // Filled part: sine wave
        if (waveEnd > stroke) {
            val amplitude = 4.dp.toPx() * amp
            val wavelength = 28.dp.toPx()
            val p = if (moving) phase else frozenPhase
            val path = Path()
            var x = stroke / 2
            path.moveTo(x, cy + amplitude * sin(2 * PI * x / wavelength + p).toFloat())
            while (x < waveEnd) {
                x = (x + 2f).coerceAtMost(waveEnd)
                path.lineTo(x, cy + amplitude * sin(2 * PI * x / wavelength + p).toFloat())
            }
            drawPath(path, active, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }

        // Empty part: flat line with step dots
        val end = size.width - stroke / 2
        if (lineStart < end) {
            drawLine(inactive, Offset(lineStart, cy), Offset(end, cy), stroke, StrokeCap.Round)
            val steps = state.steps + 1
            for (i in 1..steps) {
                val tx = size.width * i / steps
                if (tx > lineStart + stroke / 2 && tx <= size.width) {
                    drawCircle(tick, radius = 1.5.dp.toPx(), center = Offset(tx.coerceAtMost(end), cy))
                }
            }
        }
    }
}
