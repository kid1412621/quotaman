package me.nanova.quotaman

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import me.nanova.quotaman.domain.ModelBurn
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.latestModelBurnDate
import me.nanova.quotaman.domain.modelBurn
import me.nanova.quotaman.ui.accentRes
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class ModelBurnWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = ModelBurnWidget()
}

class ModelBurnWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val readings = (context.applicationContext as QuotaApplication).repository.state
        provideContent {
            val state by readings.collectAsState()
            GlanceTheme { ModelBurnContent(state) }
        }
    }
}

@Composable
private fun ModelBurnContent(state: MonitorState) {
    val context = LocalContext.current
    val colors = GlanceTheme.colors
    val size = LocalSize.current
    val today = LocalDate.now()
    val start = today.minusDays(90)
    val providers = state.widgetOrder.filter { it in state.widgetProviders && (state.demo || it in state.accounts) }
    val date = state.latestModelBurnDate(providers, start, today) ?: today
    val rows = state.modelBurn(providers, date).take(if (size.height.value < 180) 3 else 5)
    val open = actionStartActivity(Intent(context, MainActivity::class.java).apply {
        data = Uri.Builder().scheme("quotaman").authority("burn").appendPath(OVERALL_BURN).appendPath("models").build()
        putExtra(PROVIDER_EXTRA, OVERALL_BURN)
        putExtra(BURN_METRIC_EXTRA, "models")
    })
    val root = GlanceModifier.fillMaxSize().background(colors.surface).appWidgetBackground()
        .padding(12.dp).clickable(open)
    if (rows.isEmpty()) {
        Box(root, contentAlignment = Alignment.Center) {
            Text("No model token totals yet", style = TextStyle(color = colors.onSurface))
        }
        return
    }
    val total = rows.sumOf { it.tokens }
    val amount = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 0 }.format(total)
    val chart = drawModelBars(
        rows,
        width = (size.width.value * 3).toInt().coerceAtLeast(240),
        height = ((size.height.value - 52) * 3).toInt().coerceAtLeast(72),
        text = colors.onSurface.getColor(context).toArgb(),
        track = colors.surfaceVariant.getColor(context).toArgb(),
        accents = rows.map { Color(context.getColor(it.provider.accentRes)).toArgb() },
        dark = colors.surface.getColor(context).luminance() < .5f,
    )
    Column(root) {
        Text("Models", style = TextStyle(color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp))
        Text(
            "${date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))} · $amount tokens",
            style = TextStyle(color = colors.onSurface, fontSize = 12.sp),
            maxLines = 1,
        )
        Image(
            ImageProvider(chart),
            "Model tokens, ${rows.size} models, $amount",
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            contentScale = ContentScale.Fit,
        )
    }
}

private fun drawModelBars(
    rows: List<ModelBurn>,
    width: Int,
    height: Int,
    text: Int,
    track: Int,
    accents: List<Int>,
    dark: Boolean,
): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = text
        textSize = 28f
        typeface = Typeface.SANS_SERIF
    }
    val peak = rows.maxOf { it.tokens }.coerceAtLeast(1.0)
    val rowHeight = height / rows.size.coerceAtLeast(1)
    rows.forEachIndexed { index, row ->
        val top = index * rowHeight
        val name = row.model.take(22)
        canvas.drawText(name, 0f, top + 26f, label)
        val barTop = top + 34f
        val barHeight = (rowHeight - 42f).coerceAtLeast(10f)
        paint.color = if (dark) 0xFF343D47.toInt() else track
        canvas.drawRoundRect(0f, barTop, width.toFloat(), barTop + barHeight, 8f, 8f, paint)
        paint.color = accents[index]
        val filled = (width * (row.tokens / peak)).toFloat().coerceAtLeast(8f)
        canvas.drawRoundRect(0f, barTop, filled, barTop + barHeight, 8f, 8f, paint)
    }
    return bitmap
}
