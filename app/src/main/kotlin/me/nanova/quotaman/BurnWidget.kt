package me.nanova.quotaman

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.icu.text.CompactDecimalFormat
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.*
import androidx.glance.action.ActionParameters
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import me.nanova.quotaman.domain.*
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
    val root = GlanceModifier.fillMaxSize()
        .background(colors.surface)
        .appWidgetBackground()
        .let {
            if (Build.VERSION.SDK_INT >= 31) it.cornerRadius(android.R.dimen.system_app_widget_background_radius)
            else it
        }
        .padding(layout.padding.dp)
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
    val todayAmount = window.values.last()
    val unit = if (window.unit == "%") "pp" else window.unit
    val unavailable = when (window.unit) {
        "tokens" -> "No token report"
        "%" -> "No comparison"
        else -> "No reading"
    }
    val locale = context.resources.configuration.locales[0]
    val exactValue = todayAmount?.let {
        NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }.format(it)
    }
    val exactAmount = exactValue?.let { "$it $unit" } ?: unavailable
    val value = if (todayAmount != null && todayAmount >= 1_000) {
        CompactDecimalFormat.getInstance(
            locale,
            CompactDecimalFormat.CompactStyle.SHORT,
        ).apply { maximumSignificantDigits = 3 }.format(todayAmount)
    } else exactValue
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
    val title = provider?.label ?: "Overall"
    // The launcher can retheme the RemoteViews before Glance redraws its bitmap.
    // Use a wallpaper-derived midtone with transparent cells so either surface works.
    val (lightPrimary, darkPrimary) = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)
        .map { night ->
            val config = Configuration(context.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            colors.primary.getColor(context.createConfigurationContext(config))
        }
    val chart = drawBurn(window.values, layout, lerp(lightPrimary, darkPrimary, .5f))
    val providerControl: @Composable (GlanceModifier) -> Unit = { modifier ->
        BurnControl(
            title, modifier, choices.size > 1, switchProvider, detail,
            colors.primaryContainer, colors.onPrimaryContainer,
        )
    }
    val metricControl: @Composable (GlanceModifier) -> Unit = { modifier ->
        BurnControl(
            window.label, modifier, windows.size > 1, switchWindow, detail,
            colors.secondaryContainer, colors.onSecondaryContainer,
        )
    }
    val summaryValue: @Composable (GlanceModifier) -> Unit = { modifier ->
        Text(
            when {
                value == null -> unavailable
                layout.stackedSummary -> value
                else -> "$value $unit"
            },
            modifier = modifier,
            style = TextStyle(
                color = colors.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = when {
                    todayAmount == null -> 13.sp
                    layout.stackedSummary -> 18.sp
                    else -> 24.sp
                },
            ),
            maxLines = 1,
        )
    }
    val summaryLabel: @Composable () -> Unit = {
        val caption = if (layout.stackedSummary && value != null) "$unit · $label" else label
        Text(caption, style = TextStyle(color = colors.onSurfaceVariant, fontSize = 11.sp), maxLines = 1)
    }
    val summary: @Composable () -> Unit = {
        val modifier = GlanceModifier.fillMaxWidth().height(layout.summaryHeight.dp).clickable(detail)
        if (layout.stackedSummary) {
            Column(modifier, verticalAlignment = Alignment.CenterVertically) {
                summaryValue(GlanceModifier)
                summaryLabel()
            }
        } else {
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                summaryValue(GlanceModifier.defaultWeight().padding(end = 4.dp))
                summaryLabel()
            }
        }
    }
    val calendar: @Composable (GlanceModifier) -> Unit = { modifier ->
        Box(modifier.clickable(detail), contentAlignment = Alignment.Center) {
            Image(ImageProvider(chart), "$title, ${window.label}, ${window.values.size} days, $label: $exactAmount",
                modifier = GlanceModifier.width(layout.chartWidth.dp).height(layout.chartHeight.dp),
                contentScale = ContentScale.Fit)
        }
    }
    if (layout.sidePanel) {
        Row(root, verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.width(layout.panelWidth.dp).padding(end = 8.dp)) {
                providerControl(GlanceModifier.fillMaxWidth())
                summary()
                metricControl(GlanceModifier.fillMaxWidth())
            }
            calendar(GlanceModifier.defaultWeight().fillMaxHeight())
        }
    } else {
        Column(root) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                providerControl(GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(4.dp))
                metricControl(GlanceModifier.defaultWeight())
            }
            summary()
            calendar(GlanceModifier.fillMaxWidth().defaultWeight())
        }
    }
}

@Composable
private fun BurnControl(
    text: String,
    modifier: GlanceModifier,
    selectable: Boolean,
    cycle: Action,
    detail: Action,
    container: ColorProvider,
    content: ColorProvider,
) {
    Box(
        modifier.height(BURN_CONTROL_DP.dp).clickable(if (selectable) cycle else detail),
        contentAlignment = Alignment.CenterStart,
    ) {
        val style = TextStyle(
            color = if (selectable) content else GlanceTheme.colors.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
        )
        if (selectable) {
            Row(
                GlanceModifier.fillMaxWidth().height(38.dp).background(container).cornerRadius(18.dp)
                    .padding(horizontal = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text, modifier = GlanceModifier.defaultWeight(), style = style, maxLines = 2)
                Text("›", style = style, maxLines = 1)
            }
        } else {
            Text(text, style = style, maxLines = 2)
        }
    }
}

private fun drawBurn(
    values: List<Double?>,
    layout: BurnLayout,
    accent: Color,
): Bitmap {
    // Missing, measured zero, then four levels of activity.
    val alphas = floatArrayOf(.12f, .26f, .42f, .60f, .80f, 1f)
    val palette = IntArray(alphas.size) { accent.copy(alpha = alphas[it]).toArgb() }
    val peak = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val bitmap = createBitmap(layout.columns * 40, layout.rows * 40)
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
        canvas.drawRoundRect(left + 6, top + 6, left + 34, top + 34, 8f, 8f, paint)
        if (index == values.lastIndex) {
            paint.color = accent.toArgb()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            canvas.drawRoundRect(left + 2, top + 2, left + 38, top + 38, 10f, 10f, paint)
        }
    }
    return bitmap
}
