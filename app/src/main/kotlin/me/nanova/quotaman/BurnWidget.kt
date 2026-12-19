package me.nanova.quotaman

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
import me.nanova.quotaman.ui.accentRes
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
        it in state.widgetProviders && state.burnWindows(it).isNotEmpty()
    }
    val size = LocalSize.current
    val layout = burnLayout(size.width.value, size.height.value)
    val root = GlanceModifier.fillMaxSize().background(colors.surface).appWidgetBackground().padding(layout.padding.dp)
    if (providers.isEmpty()) {
        Box(root.clickable(actionStartActivity(Intent(context, MainActivity::class.java))), contentAlignment = Alignment.Center) {
            Text("Enable a connected provider in Widget settings", style = TextStyle(color = colors.onSurface))
        }
        return
    }

    val today = LocalDate.now()
    val start = layout.startDate(today)
    val overall = if (providers.size > 1) state.combinedBurn(providers, start, today) else emptyList()
    val choices = buildList {
        if (overall.isNotEmpty()) add(OVERALL_BURN)
        addAll(providers.map { it.name })
    }
    val selected = prefs[providerKey]?.takeIf { it in choices } ?: choices.first()
    val provider = providers.find { it.name == selected }
    val windows = if (provider == null) overall
        else state.calendarSeries(provider, start, today)
    if (windows.isEmpty()) {
        Box(root.clickable(actionStartActivity(Intent(context, MainActivity::class.java))), contentAlignment = Alignment.Center) {
            Text("No token totals to show", style = TextStyle(color = colors.onSurface))
        }
        return
    }
    val window = windows.selectedBurnSeries(prefs[windowKey])
    val amount = window.values.last()?.let {
        val value = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(it)
        when (window.unit) {
            "%" -> "$value pp"
            else -> "$value ${window.unit}"
        }
    } ?: when {
        window.unit == "tokens" -> "No token report"
        window.unit == "%" -> "No comparison"
        else -> "No reading"
    }
    val label = if (state.demo) "Demo" else "Today"
    val detail = actionStartActivity(Intent(context, MainActivity::class.java).apply {
        data = Uri.Builder().scheme("quotaman").authority("burn").appendPath(selected).appendPath(window.key).build()
        putExtra(PROVIDER_EXTRA, selected)
        putExtra(BURN_METRIC_EXTRA, window.key)
    })
    val next = choices[(choices.indexOf(selected) + 1) % choices.size]
    val switchProvider = actionRunCallback<ChangeBurnSelection>(actionParametersOf(nextProvider to next))
    val other = windows[(windows.indexOf(window) + 1) % windows.size]
    val switchWindow = actionRunCallback<ChangeBurnSelection>(
        actionParametersOf(nextProvider to selected, nextWindow to other.key))
    val title = (provider?.label ?: "Overall") + if (choices.size > 1) " ›" else ""
    val titleAction = if (choices.size > 1) switchProvider else detail
    val metric = window.label + if (windows.size > 1) " ›" else ""
    val accent = provider?.let { Color(context.getColor(it.accentRes)) } ?: colors.primary.getColor(context)
    val chart = drawBurn(window.values, layout, accent, dark = colors.surface.getColor(context).luminance() < .5f)
    val titleStyle = TextStyle(color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    val bodyStyle = TextStyle(color = colors.onSurface, fontSize = 12.sp)
    val windowAction = if (windows.size > 1) switchWindow else detail
    val calendar: @Composable (GlanceModifier) -> Unit = { modifier ->
        Box(modifier.clickable(detail), contentAlignment = Alignment.Center) {
            Image(ImageProvider(chart), "$title, $metric, ${window.values.size} days, $label · $amount",
                modifier = GlanceModifier.width(layout.chartWidth.dp).height(layout.chartHeight.dp),
                contentScale = ContentScale.Fit)
        }
    }
    if (layout.sidePanel) {
        Row(root, verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.width(layout.panelWidth.dp).padding(end = 6.dp)) {
                BurnControl(title, titleStyle, GlanceModifier.fillMaxWidth().clickable(titleAction))
                Text("$label · $amount", style = bodyStyle, maxLines = 2)
                BurnControl(metric, bodyStyle, GlanceModifier.fillMaxWidth().clickable(windowAction))
            }
            calendar(GlanceModifier.defaultWeight().fillMaxHeight())
        }
    } else {
        Column(root) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BurnControl(title, titleStyle, GlanceModifier.defaultWeight().clickable(titleAction))
                if (layout.compact) {
                    BurnControl(metric, bodyStyle, GlanceModifier.defaultWeight().clickable(windowAction))
                } else {
                    Text("$label · $amount", style = bodyStyle, modifier = GlanceModifier.defaultWeight(), maxLines = 2)
                }
            }
            calendar(GlanceModifier.fillMaxWidth().defaultWeight())
            if (layout.compact) {
                Text("$label · $amount", modifier = GlanceModifier.height(BURN_SUMMARY_DP.dp), style = bodyStyle, maxLines = 1)
            } else {
                BurnControl(metric, bodyStyle, GlanceModifier.fillMaxWidth().clickable(windowAction))
            }
        }
    }
}

@Composable
private fun BurnControl(text: String, style: TextStyle, modifier: GlanceModifier) {
    Box(modifier.height(BURN_CONTROL_DP.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = style, maxLines = 2)
    }
}

private fun drawBurn(values: List<Double?>, layout: BurnLayout, accent: Color, dark: Boolean): Bitmap {
    // Missing, measured zero, then four levels of activity.
    val empty = if (dark) Color(0xFF242B33) else Color(0xFFEEF0F4)
    val zero = if (dark) Color(0xFF343D47) else Color(0xFFDBE0E6)
    val palette = intArrayOf(empty.toArgb(), zero.toArgb(), lerp(empty, accent, .35f).toArgb(),
        lerp(empty, accent, .55f).toArgb(), lerp(empty, accent, .78f).toArgb(), accent.toArgb())
    val peak = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val bitmap = Bitmap.createBitmap(layout.columns * 40, layout.rows * 40, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    values.forEachIndexed { index, amount ->
        val left = layout.column(index) * 40f
        val top = layout.row(index) * 40f
        val level = when {
            amount == null -> 0
            amount <= 0 -> 1
            amount <= peak * .25 -> 2
            amount <= peak * .50 -> 3
            amount <= peak * .75 -> 4
            else -> 5
        }
        paint.color = palette[level]
        canvas.drawRoundRect(left + 4, top + 4, left + 36, top + 36, 3.5f, 3.5f, paint)
    }
    return bitmap
}
