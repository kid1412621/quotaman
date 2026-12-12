package me.nanova.quotaman.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.nanova.quotaman.domain.ProgressBarStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun QuotaLinearProgress(
    progress: Float,
    style: ProgressBarStyle,
    color: Color,
    trackColor: Color,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val clamped = progress.coerceIn(0f, 1f)
    when (style) {
        ProgressBarStyle.STRAIGHT -> LinearProgressIndicator(
            progress = { clamped },
            modifier = modifier.fillMaxWidth().height(height),
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
            drawStopIndicator = {},
        )
        ProgressBarStyle.CURLY -> LinearWavyProgressIndicator(
            progress = { clamped },
            modifier = modifier.fillMaxWidth().height(height),
            color = color,
            trackColor = trackColor,
            // Material's default flattens the wave near empty and full.
            amplitude = { 1f },
            waveSpeed = 0.dp,
        )
        ProgressBarStyle.CIRCLE -> Unit
    }
}

@Composable
internal fun QuotaCircularProgress(
    progress: Float,
    color: Color,
    trackColor: Color,
    size: Dp,
    strokeWidth: Dp,
    modifier: Modifier = Modifier,
    showPercent: Boolean = true,
    labelStyle: TextStyle = MaterialTheme.typography.labelMedium,
    centerContent: (@Composable () -> Unit)? = null,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { clamped },
            modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
            color = color,
            trackColor = trackColor,
            strokeWidth = strokeWidth,
            strokeCap = StrokeCap.Round,
            gapSize = 3.dp,
        )
        when {
            centerContent != null -> centerContent()
            showPercent -> Text(
                "${(clamped * 100).roundToInt()}%",
                style = labelStyle.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}
