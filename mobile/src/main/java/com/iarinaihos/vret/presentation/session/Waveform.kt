package com.iarinaihos.vret.presentation.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.iarinaihos.vret.presentation.theme.LightBlueSoft
import com.iarinaihos.vret.presentation.theme.NavyDeep

/**
 * Renders a raw signal trace. Deliberately shows the signal itself rather than a summary
 * statistic - the point is to make visible what the numbers are derived from.
 *
 * Auto-scales to the window's own range, since PPG counts sit on a large DC offset that varies
 * between people and sessions.
 */
@Composable
fun Waveform(
    samples: List<Float>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    heightDp: Int = 96,
    emptyLabel: String = "Waiting for signal"
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .background(color = NavyDeep, shape = PlotShape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        if (samples.size < 2) {
            Text(
                text = emptyLabel,
                style = MaterialTheme.typography.bodySmall,
                color = LightBlueSoft
            )
            return@Box
        }

        val minimum = samples.min()
        val maximum = samples.max()
        val range = (maximum - minimum).takeIf { it > 0f } ?: 1f

        Canvas(modifier = Modifier.fillMaxSize()) {
            val stepX = size.width / (samples.size - 1)
            val path = Path()
            samples.forEachIndexed { index, value ->
                // Normalised into the box, inverted so larger values draw upward.
                val y = size.height * (1f - (value - minimum) / range)
                val x = index * stepX
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path = path, color = color, style = Stroke(width = 2f))
        }
    }
}

/**
 * A simple series plot for derived values over time, such as the RR interval tachogram the
 * therapist reviews after calibration.
 */
@Composable
fun SeriesPlot(
    values: List<Int>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.tertiary,
    heightDp: Int = 96
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .background(color = NavyDeep, shape = PlotShape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        if (values.size < 2) {
            Text(
                "Not enough beats",
                style = MaterialTheme.typography.bodySmall,
                color = LightBlueSoft
            )
            return@Box
        }

        val minimum = values.min().toFloat()
        val maximum = values.max().toFloat()
        val range = (maximum - minimum).takeIf { it > 0f } ?: 1f

        Canvas(modifier = Modifier.fillMaxSize()) {
            val stepX = size.width / (values.size - 1)
            values.forEachIndexed { index, value ->
                val y = size.height * (1f - (value - minimum) / range)
                drawCircle(
                    color = color,
                    radius = 3f,
                    center = Offset(index * stepX, y)
                )
            }
        }
    }
}

/** Plots sit in their own recessed panel so the trace reads against a darker ground. */
private val PlotShape = RoundedCornerShape(14.dp)
