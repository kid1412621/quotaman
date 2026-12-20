package me.nanova.quotaman.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.nanova.quotaman.domain.ModelBarDirection
import me.nanova.quotaman.domain.ModelBurn
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.modelBurn
import java.text.NumberFormat
import java.time.LocalDate
import kotlin.math.min

fun MonitorState.widgetModels(today: LocalDate = LocalDate.now()): List<ModelBurn> {
    val providers = widgetOrder.filter { it in widgetProviders && (demo || it in accounts) }
    return modelBurn(providers, today.minusDays(90), today)
}

@Composable
internal fun ModelWidgetPreview(state: MonitorState) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val direction = state.settings.modelBarDirection
    val today = LocalDate.now()
    val rows = remember(state, today) { state.widgetModels(today) }
    if (rows.isEmpty()) {
        Text("No model tokens from the selected providers yet.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(196.dp)) {
            val width = maxWidth.value
            val chart = remember(context, rows, direction, width, colors) {
                modelWidgetChart(context, rows, direction, width, 196f, colors.onSurface.toArgb(),
                    colors.surfaceVariant.toArgb(), colors.primaryContainer.toArgb(), colors.onPrimaryContainer.toArgb())
            }
            Image(chart.bitmap.asImageBitmap(), chart.description, Modifier.fillMaxWidth())
        }
    }
}

data class ModelWidgetChart(val bitmap: Bitmap, val description: String)

fun modelWidgetChart(
    context: Context, models: List<ModelBurn>, direction: ModelBarDirection,
    width: Float, height: Float, text: Int, track: Int, badge: Int, badgeText: Int,
): ModelWidgetChart {
    // Draw in dp and bound the bitmap sent to the launcher on large screens.
    val w = width.coerceAtLeast(144f)
    val h = height.coerceAtLeast(120f)
    val scale = min(3f, 1024f / maxOf(w, h))
    val bitmap = Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap).apply { scale(scale, scale) }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = text
    }
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    fun compact(tokens: Double): String = when {
        tokens >= 1e9 -> number.format(tokens / 1e9) + "B"
        tokens >= 1e6 -> number.format(tokens / 1e6) + "M"
        tokens >= 1e3 -> number.format(tokens / 1e3) + "K"
        else -> number.format(tokens)
    }
    fun pill(x: Float, y: Float, width: Float, height: Float, color: Int) {
        paint.color = color
        val radius = min(width, height) / 2
        canvas.drawRoundRect(x, y, x + width, y + height, radius, radius, paint)
    }

    val total = models.sumOf { it.tokens }
    val left = 14f
    val right = w - left
    val span = right - left
    val narrow = w < 220f
    label.textSize = if (narrow) 16f else 20f
    label.isFakeBoldText = true
    canvas.drawText("Models", left, 28f, label)
    label.isFakeBoldText = false
    label.textSize = 11f
    val period = if (w < 165f) "91d" else "91 days"
    val badgeWidth = label.measureText(period) + 16f
    pill(right - badgeWidth, 10f, badgeWidth, 23f, badge)
    label.color = badgeText
    canvas.drawText(period, right - badgeWidth + 8f, 25.5f, label)
    label.color = text
    val summary = compact(total) + " tokens"
    if (span >= 88f + label.measureText(summary) + badgeWidth) {
        canvas.drawText(summary, left + 80f, 27f, label)
    }

    val top = 41f
    val available = h - top - 10f
    val vertical = direction == ModelBarDirection.VERTICAL
    val count = if (vertical) (span / 60f).toInt() else (available / 29f).toInt()
    val rows = models.take(count.coerceIn(1, 5))
    val peak = rows.maxOf { it.tokens }.coerceAtLeast(1.0)
    val slot = (if (vertical) span else available) / rows.size
    rows.forEachIndexed { index, row ->
        val accent = context.getColor(row.provider.accentRes)
        val fraction = (row.tokens / peak).toFloat()
        val amount = (if (row.turnShare != null) "≈" else "") + compact(row.tokens)
        val name = if (row.model == "All models") row.provider.label else row.model
        if (vertical) {
            val center = left + slot * (index + .5f)
            val thickness = min(38f, slot * .56f)
            val x = center - thickness / 2
            val length = available - 46f
            val fill = (fraction * length).coerceAtLeast(3f)
            label.textAlign = Paint.Align.CENTER
            label.textSize = 11f
            canvas.drawText(amount, center, top + 10f, label)
            pill(x, top + 16f, thickness, length, track)
            pill(x, top + 16f + length - fill, thickness, fill, accent)
            label.textSize = 10f
            val maxWidth = slot - 4f
            val split = if (label.measureText(name) > maxWidth) {
                val end = label.breakText(name, true, maxWidth, null)
                name.take(end).lastIndexOfAny(charArrayOf('-', ' ')) + 1
            } else 0
            val first = if (split > 0) name.take(split) else name
            fun line(value: String, y: Float) {
                val title = TextUtils.ellipsize(value, label, maxWidth, TextUtils.TruncateAt.MIDDLE)
                canvas.drawText(title.toString(), center, y, label)
            }
            line(first, h - 24f)
            if (split > 0) line(name.drop(split), h - 12f)
        } else {
            val y = top + index * slot
            label.textSize = if (narrow) 11f else 12f
            val amountX = right - label.measureText(amount)
            val title = TextUtils.ellipsize(name, label, amountX - left - 6f, TextUtils.TruncateAt.MIDDLE)
            canvas.drawText(title.toString(), left, y + 11f, label)
            canvas.drawText(amount, amountX, y + 11f, label)
            val thickness = min(18f, slot - 21f)
            val fill = (span * fraction).coerceAtLeast(3f)
            pill(left, y + 16f, fill, thickness, accent)
            if (span - fill > 5f) pill(left + fill + 3f, y + 16f, span - fill - 3f, thickness, track)
        }
    }
    val description = rows.joinToString(prefix = "Models, last 91 days, ${number.format(total)} tokens. ") {
        val estimate = if (it.turnShare != null) "approximately " else ""
        "${it.provider.label} ${it.model}, $estimate${number.format(it.tokens)} tokens"
    }
    return ModelWidgetChart(bitmap, description)
}
