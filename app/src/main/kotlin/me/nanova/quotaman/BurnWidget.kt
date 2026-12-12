package me.nanova.quotaman

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.*
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import me.nanova.quotaman.domain.*
import me.nanova.quotaman.ui.displayLabel
import java.text.NumberFormat
import java.time.LocalDate

private val providerKey = stringPreferencesKey("burn_provider")
private val windowKey = stringPreferencesKey("burn_window")
private val nextProvider = ActionParameters.Key<String>("provider")
private val nextWindow = ActionParameters.Key<String>("window")

class ChangeBurnSelection : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        updateAppWidgetState(context, glanceId) { prefs ->
            parameters[nextProvider]?.let { prefs[providerKey] = it }
            parameters[nextWindow]?.let { prefs[windowKey] = it } ?: prefs.remove(windowKey)
        }
        BurnWidget().update(context, glanceId)
    }
}

class BurnWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = BurnWidget()
}

class BurnWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val readings = (context.applicationContext as QuotaApplication).repository.state
        provideContent {
            val state by readings.collectAsState()
            GlanceTheme { BurnContent(state, currentState<Preferences>()) }
        }
    }
}

@Composable
private fun BurnContent(state: MonitorState, prefs: Preferences) {
    val context = LocalContext.current
    val colors = GlanceTheme.colors
    val providers = state.widgetOrder.filter {
        it in state.widgetProviders && !state.reading(it)?.burnWindows.isNullOrEmpty()
    }
    val provider = providers.find { it.name == prefs[providerKey] } ?: providers.firstOrNull()
    val root = GlanceModifier.fillMaxSize().background(colors.widgetBackground).appWidgetBackground().padding(8.dp)
    if (provider == null) {
        Box(root.clickable(actionStartActivity(Intent(context, MainActivity::class.java))), contentAlignment = Alignment.Center) {
            Text("Enable a connected provider in Widget settings", style = TextStyle(color = colors.onSurface))
        }
        return
    }
    val windows = state.reading(provider)!!.burnWindows
    val window = windows.find { it.burnKey == prefs[windowKey] }
        ?: windows.find { it.unit == "tokens" } ?: windows.first()
    val today = LocalDate.now()
    val weeks = (LocalSize.current.width.value / 20).toInt().coerceIn(7, 13)
    val start = today.minusDays((weeks - 1) * 7L + today.dayOfWeek.value - 1)
    val values = state.burnValues(provider, window, start, today)
    val amount = values.last()?.let {
        val value = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(it)
        if (window.unit == "%") "$value pp" else "$value ${window.unit}"
    } ?: "No data"
    val label = if (state.demo) "Demo" else "Today"
    val detail = actionStartActivity(providerDetailIntent(context, provider))
    Column(root) {
        Row(GlanceModifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            val next = providers[(providers.indexOf(provider) + 1) % providers.size]
            val switch = actionRunCallback<ChangeBurnSelection>(actionParametersOf(nextProvider to next.name))
            Box(GlanceModifier.defaultWeight().fillMaxHeight().clickable(if (providers.size > 1) switch else detail),
                contentAlignment = Alignment.CenterStart) {
                Text(provider.label + if (providers.size > 1) " ›" else "",
                    style = TextStyle(color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp), maxLines = 2)
            }
            Text("$label · $amount", modifier = GlanceModifier.defaultWeight().clickable(detail),
                style = TextStyle(color = colors.onSurface, fontSize = 12.sp), maxLines = 2)
        }
        val chart = drawBurn(values, weeks, colors.primary.getColor(context),
            colors.surfaceVariant.getColor(context), colors.outline.getColor(context))
        Image(ImageProvider(chart), "$weeks weeks of daily burn, $label · $amount",
            modifier = GlanceModifier.fillMaxWidth().defaultWeight().clickable(detail), contentScale = ContentScale.FillBounds)
        val other = windows[(windows.indexOf(window) + 1) % windows.size]
        val switch = actionRunCallback<ChangeBurnSelection>(
            actionParametersOf(nextProvider to provider.name, nextWindow to other.burnKey))
        Box(GlanceModifier.fillMaxWidth().height(48.dp).clickable(if (windows.size > 1) switch else detail),
            contentAlignment = Alignment.CenterStart) {
            Text(window.displayLabel() + if (windows.size > 1) " ›" else "",
                style = TextStyle(color = colors.onSurface, fontSize = 13.sp), maxLines = 2)
        }
    }
}

private fun drawBurn(values: List<Double?>, weeks: Int, primary: Color, neutral: Color, outline: Color): Bitmap {
    val peak = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val bitmap = Bitmap.createBitmap(weeks * 40, 7 * 40, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    values.forEachIndexed { index, amount ->
        val left = index / 7 * 40f
        val top = index % 7 * 40f
        paint.style = if (amount == null) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = 2f
        paint.color = when (amount) {
            null -> outline
            0.0 -> neutral
            else -> lerp(neutral, primary, .25f + .75f * (amount / peak).toFloat())
        }.toArgb()
        canvas.drawRoundRect(left + 4, top + 4, left + 36, top + 36, 7f, 7f, paint)
        if (index == values.lastIndex) {
            paint.style = Paint.Style.STROKE
            paint.color = primary.toArgb()
            canvas.drawRoundRect(left + 1, top + 1, left + 39, top + 39, 9f, 9f, paint)
        }
    }
    return bitmap
}
