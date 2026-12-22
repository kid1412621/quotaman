package me.nanova.quotaman

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.GlanceId
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.BatteryWidgetLayout
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.ProgressBarStyle
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.WidgetStyle
import me.nanova.quotaman.ui.accentRes
import me.nanova.quotaman.ui.displayLabel
import me.nanova.quotaman.ui.displayedFraction
import me.nanova.quotaman.ui.iconRes
import me.nanova.quotaman.ui.resetText
import me.nanova.quotaman.ui.refreshSummary
import me.nanova.quotaman.ui.widgetTrailingValue
import me.nanova.quotaman.ui.updatedText
import me.nanova.quotaman.ui.valueText
import me.nanova.quotaman.ui.widgetSummary
import me.nanova.quotaman.ui.R as UiResources
import java.time.Instant
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val WIDGET_REFRESH_WORK = "widget-refresh"
private val WidgetRefreshTargetSize = 48.dp
private val BatteryHeaderGap = 4.dp
private val BatteryBarGap = 4.dp

class RefreshQuotaWidget : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WIDGET_REFRESH_WORK,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<QuotaRefreshWorker>().setInputData(workDataOf("manual" to true)).build(),
        )
    }
}

class QuotaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = QuotaWidget()
}

class QuotaBatteryWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = QuotaBatteryWidget()
}

open class QuotaWidget(private val forcedStyle: WidgetStyle? = null) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val readings = (context.applicationContext as QuotaApplication).repository.state
        val refreshWork = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WIDGET_REFRESH_WORK)
        provideContent {
            val state by readings.collectAsState()
            val jobs by refreshWork.collectAsState(initial = emptyList())
            val now by produceState(Instant.now()) {
                while (true) {
                    delay(30_000)
                    value = Instant.now()
                }
            }
            GlanceTheme {
                WidgetContent(
                    state = state,
                    now = now,
                    refreshing = jobs.any { !it.state.isFinished },
                    forcedStyle = forcedStyle,
                )
            }
        }
    }

}

class QuotaBatteryWidget : QuotaWidget(forcedStyle = WidgetStyle.BATTERY)

@Composable
private fun WidgetContent(
    state: MonitorState,
    now: Instant,
    refreshing: Boolean,
    forcedStyle: WidgetStyle? = null,
) {
    when (forcedStyle ?: state.settings.widgetStyle) {
        WidgetStyle.STANDARD -> StandardWidgetContent(state, now, refreshing)
        WidgetStyle.BATTERY -> BatteryWidgetContent(state, now, refreshing)
    }
}

@Composable
private fun StandardWidgetContent(state: MonitorState, now: Instant, refreshing: Boolean) {
    val colors = GlanceTheme.colors
    val context = LocalContext.current
    val density = context.resources.displayMetrics.density
    val settings = state.settings
    val quotaScale = settings.quotaTextSize.scale
    val widgetSize = LocalSize.current
    val compact = widgetSize.width < 280.dp || widgetSize.height < 160.dp
    val inset = if (compact) 8.dp else 12.dp
    val barWidthDp = (widgetSize.width.value - (inset.value * 4f)).coerceAtLeast(120f)
    val lines = state.widgetOrder.filter {
        it in state.widgetProviders && (state.demo || it in state.accounts)
    }
    LazyColumn(
        modifier = GlanceModifier.fillMaxSize().background(colors.widgetBackground)
            .appWidgetBackground().padding(inset),
    ) {
        if (lines.isEmpty()) {
            item {
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "No provider readings",
                        modifier = GlanceModifier.defaultWeight()
                            .clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
                        style = TextStyle(color = colors.onSurface),
                    )
                    WidgetRefreshButton(refreshing)
                }
            }
        }
        items(lines, itemId = { it.ordinal.toLong() }) { provider ->
            val showRefresh = provider == lines.first()
            val accent = ColorProvider(Color(context.getColor(provider.accentRes)))
            val reading = state.reading(provider)
            val allowances = state.previews(provider, widget = true)
            val account = state.accounts[provider].takeUnless { state.demo }
            val detail = providerDetailIntent(context, provider)
            Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Column(
                    modifier = GlanceModifier.fillMaxWidth().background(colors.surface)
                        .cornerRadius(if (compact) 12.dp else 18.dp)
                        .clickable(actionStartActivity(detail)).padding(inset),
                ) {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            provider = ImageProvider(provider.iconRes),
                            contentDescription = null,
                            modifier = GlanceModifier.padding(end = 6.dp).size(16.dp),
                            colorFilter = ColorFilter.tint(accent),
                        )
                        Text(
                            provider.label,
                            modifier = GlanceModifier.defaultWeight(),
                            style = TextStyle(
                                color = accent, fontSize = if (compact) 13.sp else 15.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        if (!compact) reading?.subscriptionPlan?.let { plan ->
                            Text(
                                plan,
                                modifier = GlanceModifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    .background(colors.secondaryContainer).cornerRadius(6.dp),
                                style = TextStyle(color = colors.onSecondaryContainer, fontSize = 11.sp),
                                maxLines = 1,
                            )
                        }
                        if (showRefresh) WidgetRefreshButton(refreshing)
                    }
                    allowances.forEach { allowance ->
                        val fraction = allowance.displayedFraction(settings.quotaValueMode)
                        val stale = state.allowanceIsStale(provider, now)
                        val usageColor = when {
                            stale -> colors.onSurfaceVariant
                            allowance.quotaStatus(settings.lowQuotaThresholdPercent) == QuotaStatus.LOW ||
                                allowance.quotaStatus(settings.lowQuotaThresholdPercent) == QuotaStatus.EXHAUSTED -> colors.error
                            else -> colors.primary
                        }
                        val activeArgb = usageColor.getColor(context).toArgb()
                        val trackArgb = colors.surfaceVariant.getColor(context).toArgb()
                        val onSurfaceArgb = colors.onSurface.getColor(context).toArgb()

                        if (settings.widgetProgressStyle == ProgressBarStyle.CIRCLE && fraction != null) {
                            val ringSize = (if (compact) 36.dp else 44.dp) * quotaScale.coerceAtMost(1.25f)
                            val ringBitmap = renderCircularProgressBitmap(
                                context = context,
                                progress = fraction.toFloat(),
                                activeColor = activeArgb,
                                trackColor = trackArgb,
                                textColor = onSurfaceArgb,
                                sizeDp = ringSize.value,
                                strokeDp = if (compact) 3.5f else 4.2f,
                                density = density,
                                label = "${(fraction * 100).roundToInt()}%",
                            )
                            Row(
                                modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Image(
                                    provider = ImageProvider(ringBitmap),
                                    contentDescription = "${(fraction * 100).roundToInt()}%",
                                    modifier = GlanceModifier.size(ringSize),
                                )
                                Spacer(GlanceModifier.width(8.dp))
                                Column(GlanceModifier.defaultWeight()) {
                                    Text(
                                        allowance.displayLabel(),
                                        style = TextStyle(color = colors.onSurface, fontSize = 12.sp * quotaScale, fontWeight = FontWeight.Bold),
                                    )
                                    Text(
                                        allowance.widgetSummary(now, settings),
                                        style = TextStyle(color = colors.onSurface, fontSize = 12.sp * quotaScale),
                                    )
                                }
                            }
                        } else {
                            Text(allowance.displayLabel(), style = TextStyle(color = colors.onSurface, fontSize = 12.sp * quotaScale, fontWeight = FontWeight.Bold))
                            fraction?.let {
                                val barHeight = (if (compact) 5.dp else 8.dp) * quotaScale
                                Box(GlanceModifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    if (settings.widgetProgressStyle == ProgressBarStyle.CURLY) {
                                        val waveHeightDp = (barHeight.value + 4f).coerceAtLeast(10f)
                                        val bitmap = renderWavyProgressBitmap(
                                            progress = it.toFloat(),
                                            activeColor = activeArgb,
                                            trackColor = trackArgb,
                                            widthDp = barWidthDp,
                                            heightDp = waveHeightDp,
                                            density = density,
                                        )
                                        Image(
                                            provider = ImageProvider(bitmap),
                                            contentDescription = null,
                                            modifier = GlanceModifier.fillMaxWidth().height(waveHeightDp.dp),
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            progress = it.toFloat(),
                                            modifier = GlanceModifier.fillMaxWidth().height(barHeight),
                                            color = usageColor,
                                            backgroundColor = colors.surfaceVariant,
                                        )
                                    }
                                }
                            }
                            Text(
                                allowance.widgetSummary(now, settings),
                                style = TextStyle(color = colors.onSurface, fontSize = 12.sp * quotaScale),
                            )
                        }
                    }
                    Spacer(GlanceModifier.height(2.dp))
                    Text(
                        listOfNotNull(
                            "Demo".takeIf { state.demo },
                            account?.refreshSummary(now, settings.refreshIntervalMinutes)
                                ?: reading?.updatedText(now, settings.refreshIntervalMinutes),
                        ).joinToString(" · ").ifEmpty { "Usage unavailable" },
                        style = TextStyle(color = colors.onSurfaceVariant, fontSize = 11.sp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BatteryWidgetContent(state: MonitorState, now: Instant, refreshing: Boolean) {
    val colors = GlanceTheme.colors
    val context = LocalContext.current
    val density = context.resources.displayMetrics.density
    val settings = state.settings
    val quotaScale = settings.quotaTextSize.scale
    val widgetSize = LocalSize.current
    val compact = widgetSize.height < 160.dp
    val inset = if (compact) 8.dp else 12.dp
    val columns = when {
        widgetSize.width < 180.dp -> 1
        widgetSize.width >= 340.dp -> 3
        else -> 2
    }
    val lines = state.widgetOrder.filter {
        it in state.widgetProviders && (state.demo || it in state.accounts)
    }
    LazyColumn(
        modifier = GlanceModifier.fillMaxSize().background(colors.widgetBackground)
            .appWidgetBackground().padding(inset),
    ) {
        item {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(bottom = BatteryHeaderGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (state.demo) "Quotaman · Demo" else "Quotaman",
                    modifier = GlanceModifier.defaultWeight().padding(start = 4.dp)
                        .clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
                    style = TextStyle(
                        color = colors.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
                WidgetRefreshButton(refreshing)
            }
        }
        if (lines.isEmpty()) {
            item {
                Text(
                    "No provider readings",
                    modifier = GlanceModifier.padding(8.dp)
                        .clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
                    style = TextStyle(color = colors.onSurface),
                )
            }
        } else if (settings.batteryWidgetLayout == BatteryWidgetLayout.BAR) {
            val contentHeight = widgetSize.height - inset * 2 - WidgetRefreshTargetSize - BatteryHeaderGap
            val gapHeight = BatteryBarGap * (lines.size - 1)
            val rowHeight = ((contentHeight - gapHeight) / lines.size).coerceAtLeast(44.dp)
            items(lines, itemId = { it.ordinal.toLong() }) { provider ->
                BatteryBarWidgetRow(
                    provider = provider,
                    state = state,
                    now = now,
                    widthDp = widgetSize.width.value - 2f * inset.value,
                    rowHeight = rowHeight,
                    compact = compact,
                    first = provider == lines.first(),
                    bottomGap = if (provider == lines.last()) 0.dp else BatteryBarGap,
                )
            }
        } else {
            val rows = lines.chunked(columns)
            items(rows.size) { rowIndex ->
                val rowProviders = rows[rowIndex]
                Row(
                    modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp),
                ) {
                    rowProviders.forEachIndexed { colIndex, provider ->
                        val allowance = state.previews(provider, widget = true).firstOrNull()
                        val fraction = allowance?.displayedFraction(settings.quotaValueMode)?.toFloat()
                        val account = state.accounts[provider]
                        val stale = state.allowanceIsStale(provider, now)
                        val disconnected = !state.demo && account != null && !account.showingCache && account.status != AccountStatus.CONNECTED
                        val status = allowance?.quotaStatus(settings.lowQuotaThresholdPercent)
                        val accentInt = context.getColor(provider.accentRes)
                        val ringArgb = when {
                            stale -> colors.onSurfaceVariant.getColor(context).toArgb()
                            status == QuotaStatus.LOW || status == QuotaStatus.EXHAUSTED -> colors.error.getColor(context).toArgb()
                            else -> accentInt
                        }
                        val trackArgb = colors.surfaceVariant.getColor(context).toArgb()
                        val ringSizeDp = if (compact) 44f else 52f
                        val ringBitmap = renderCircularProgressBitmap(
                            context = context,
                            progress = if (disconnected) 0f else fraction ?: 0f,
                            activeColor = ringArgb,
                            trackColor = trackArgb,
                            textColor = colors.onSurface.getColor(context).toArgb(),
                            sizeDp = ringSizeDp,
                            strokeDp = if (compact) 4.2f else 5f,
                            density = density,
                            iconRes = provider.iconRes,
                            iconTint = accentInt,
                            label = if (disconnected || fraction == null) "—" else "${(fraction * 100).roundToInt()}%",
                        )
                        val detail = providerDetailIntent(context, provider)
                        Column(
                            modifier = GlanceModifier.defaultWeight()
                                .background(colors.surface)
                                .cornerRadius(if (compact) 16.dp else 20.dp)
                                .clickable(actionStartActivity(detail))
                                .padding(if (compact) 8.dp else 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Image(
                                provider = ImageProvider(ringBitmap),
                                contentDescription = provider.label,
                                modifier = GlanceModifier.size(ringSizeDp.dp),
                            )
                            Spacer(GlanceModifier.height(4.dp))
                            Text(
                                widgetTrailingValue(
                                    allowance?.valueText(settings.quotaValueMode) ?: "—",
                                    account,
                                    stale,
                                    state.demo,
                                ),
                                style = TextStyle(
                                    color = colors.onSurface,
                                    fontSize = (if (compact) 13.sp else 15.sp) * quotaScale,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                ),
                                maxLines = 1,
                            )
                            Text(
                                provider.label,
                                style = TextStyle(
                                    color = colors.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                maxLines = 1,
                            )
                            if (!compact && allowance != null) {
                                Text(
                                    allowance.resetText(now, settings.quotaDateFormat),
                                    style = TextStyle(
                                        color = colors.onSurfaceVariant,
                                        fontSize = 10.sp,
                                        textAlign = TextAlign.Center,
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }
                        if (colIndex < rowProviders.lastIndex) {
                            Spacer(GlanceModifier.width(6.dp))
                        }
                    }
                    repeat(columns - rowProviders.size) {
                        Spacer(GlanceModifier.width(6.dp))
                        Spacer(GlanceModifier.defaultWeight())
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryBarWidgetRow(
    provider: Provider,
    state: MonitorState,
    now: Instant,
    widthDp: Float,
    rowHeight: Dp,
    compact: Boolean,
    first: Boolean,
    bottomGap: Dp,
) {
    val colors = GlanceTheme.colors
    val context = LocalContext.current
    val settings = state.settings
    val allowance = state.previews(provider, widget = true).firstOrNull()
    val fraction = allowance?.displayedFraction(settings.quotaValueMode)?.toFloat()
    val account = state.accounts[provider]
    val stale = state.allowanceIsStale(provider, now)
    val disconnected = !state.demo && account != null && !account.showingCache && account.status != AccountStatus.CONNECTED
    val (trackColor, accent, contentColor) = when {
        stale -> Triple(colors.surfaceVariant, colors.onSurfaceVariant, colors.onSurfaceVariant)
        allowance?.quotaStatus(settings.lowQuotaThresholdPercent) == QuotaStatus.LOW ||
            allowance?.quotaStatus(settings.lowQuotaThresholdPercent) == QuotaStatus.EXHAUSTED ->
            Triple(colors.errorContainer, colors.error, colors.onErrorContainer)
        else -> if (first) {
            Triple(colors.primaryContainer, colors.primary, colors.onPrimaryContainer)
        } else {
            Triple(colors.secondaryContainer, colors.secondary, colors.onSecondaryContainer)
        }
    }
    val track = trackColor.getColor(context)
    val bitmap = renderBatteryBarBitmap(
        progress = if (disconnected) 0f else fraction ?: 0f,
        fillColor = lerp(track, accent.getColor(context), 0.35f).toArgb(),
        trackColor = track.toArgb(),
        widthDp = widthDp,
        heightDp = rowHeight.value,
        density = context.resources.displayMetrics.density,
        rtl = context.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL,
    )
    Box(GlanceModifier.fillMaxWidth().padding(bottom = bottomGap)) {
        Box(
            modifier = GlanceModifier.fillMaxWidth().height(rowHeight)
                .background(ImageProvider(bitmap), contentScale = ContentScale.FillBounds)
                .cornerRadius(16.dp)
                .clickable(actionStartActivity(providerDetailIntent(context, provider))),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(provider.iconRes),
                    contentDescription = null,
                    modifier = GlanceModifier.size(20.dp),
                    colorFilter = ColorFilter.tint(contentColor),
                )
                Spacer(GlanceModifier.width(8.dp))
                Text(
                    provider.label,
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(color = contentColor, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.width(8.dp))
                Text(
                    widgetTrailingValue(
                        allowance?.valueText(settings.quotaValueMode) ?: "—",
                        account,
                        stale,
                        state.demo,
                    ),
                    style = TextStyle(
                        color = contentColor,
                        fontSize = (if (compact) 14.sp else 16.sp) * settings.quotaTextSize.scale,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

internal fun providerDetailIntent(context: Context, provider: Provider): Intent =
    Intent(context, MainActivity::class.java).apply {
        data = Uri.Builder().scheme("quotaman").authority("provider").appendPath(provider.name).build()
        putExtra(PROVIDER_EXTRA, provider.name)
    }

@Composable
private fun WidgetRefreshButton(refreshing: Boolean) {
    val colors = GlanceTheme.colors
    val target = GlanceModifier.size(WidgetRefreshTargetSize)
    Box(
        modifier = if (refreshing) target else target.clickable(actionRunCallback<RefreshQuotaWidget>()),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = GlanceModifier.size(36.dp).background(colors.primaryContainer).cornerRadius(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (refreshing) {
                CircularProgressIndicator(modifier = GlanceModifier.size(18.dp), color = colors.onPrimaryContainer)
            } else {
                Image(
                    provider = ImageProvider(UiResources.drawable.ic_refresh),
                    contentDescription = "Refresh quotas",
                    modifier = GlanceModifier.size(22.dp),
                    colorFilter = ColorFilter.tint(colors.onPrimaryContainer),
                )
            }
        }
    }
}
