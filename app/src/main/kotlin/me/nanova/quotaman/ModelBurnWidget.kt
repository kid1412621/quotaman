package me.nanova.quotaman

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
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
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.ui.modelWidgetChart
import me.nanova.quotaman.ui.widgetModels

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
    val rows = state.widgetModels()
    val open = actionStartActivity(Intent(context, MainActivity::class.java).apply {
        data = Uri.Builder().scheme("quotaman").authority("burn").appendPath(OVERALL_BURN).appendPath("models").build()
        putExtra(PROVIDER_EXTRA, OVERALL_BURN)
        putExtra(BURN_METRIC_EXTRA, "models")
    })
    val root = GlanceModifier.fillMaxSize().background(colors.surface).appWidgetBackground()
        .clickable(open)
    if (rows.isEmpty()) {
        Box(root, contentAlignment = Alignment.Center) {
            Text("No model token totals yet", style = TextStyle(color = colors.onSurface))
        }
        return
    }
    val chart = modelWidgetChart(
        context, rows, state.settings.modelBarDirection, size.width.value, size.height.value,
        colors.onSurface.getColor(context).toArgb(),
        colors.surfaceVariant.getColor(context).toArgb(),
        colors.primaryContainer.getColor(context).toArgb(),
        colors.onPrimaryContainer.getColor(context).toArgb(),
    )
    Box(root, contentAlignment = Alignment.Center) {
        Image(ImageProvider(chart.bitmap), chart.description, GlanceModifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}
