package me.nanova.ai_quota

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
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
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.GlanceId
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import me.nanova.ai_quota.design.R as DesignResources
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.MonitorState
import me.nanova.ai_quota.domain.Provider
import me.nanova.ai_quota.domain.QuotaStatus
import me.nanova.ai_quota.presentation.accentRes
import me.nanova.ai_quota.presentation.displayLabel
import me.nanova.ai_quota.presentation.displayedFraction
import me.nanova.ai_quota.presentation.iconRes
import me.nanova.ai_quota.presentation.statusText
import me.nanova.ai_quota.presentation.updatedText
import me.nanova.ai_quota.presentation.widgetSummary
import java.time.Instant
import kotlinx.coroutines.delay

private const val WIDGET_REFRESH_WORK = "widget-refresh"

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

class QuotaWidget : GlanceAppWidget() {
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
            GlanceTheme { WidgetContent(state, now, refreshing = jobs.any { !it.state.isFinished }) }
        }
    }

    suspend fun updateAllWidgets(context: Context) = updateAll(context)
}

@Composable
private fun WidgetContent(state: MonitorState, now: Instant, refreshing: Boolean) {
    val colors = GlanceTheme.colors
    val context = LocalContext.current
    val settings = state.settings
    val quotaScale = settings.quotaTextSize.scale
    val compact = LocalSize.current.width < 280.dp || LocalSize.current.height < 160.dp
    val inset = if (compact) 8.dp else 12.dp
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
            val status = state.accounts[provider]?.status.takeUnless { state.demo || it == AccountStatus.CONNECTED }
            val detail = Intent(context, MainActivity::class.java).apply {
                data = Uri.Builder().scheme("quota-monitor").authority("provider").appendPath(provider.name).build()
                putExtra(PROVIDER_EXTRA, provider.name)
            }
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
                        val usageColor = when (allowance.quotaStatus(settings.lowQuotaThresholdPercent)) {
                            QuotaStatus.LOW, QuotaStatus.EXHAUSTED -> colors.error
                            else -> colors.primary
                        }
                        Text(allowance.displayLabel(), style = TextStyle(color = colors.onSurface, fontSize = 12.sp * quotaScale, fontWeight = FontWeight.Bold))
                        fraction?.let {
                            Box(GlanceModifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                LinearProgressIndicator(
                                    progress = it.toFloat(),
                                    modifier = GlanceModifier.fillMaxWidth().height((if (compact) 5.dp else 8.dp) * quotaScale),
                                    color = usageColor,
                                    backgroundColor = colors.surfaceVariant,
                                )
                            }
                        }
                        Text(
                            allowance.widgetSummary(now, settings),
                            style = TextStyle(color = colors.onSurface, fontSize = 12.sp * quotaScale),
                        )
                    }
                    Spacer(GlanceModifier.height(2.dp))
                    Text(
                        listOfNotNull(
                            "Demo".takeIf { state.demo },
                            reading?.updatedText(now, state.settings.refreshIntervalMinutes),
                            status?.statusText(),
                        ).joinToString(" · ").ifEmpty { "Usage unavailable" },
                        style = TextStyle(color = colors.onSurfaceVariant, fontSize = 11.sp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetRefreshButton(refreshing: Boolean) {
    val colors = GlanceTheme.colors
    val target = GlanceModifier.size(48.dp)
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
                    provider = ImageProvider(DesignResources.drawable.ic_refresh),
                    contentDescription = "Refresh quotas",
                    modifier = GlanceModifier.size(22.dp),
                    colorFilter = ColorFilter.tint(colors.onPrimaryContainer),
                )
            }
        }
    }
}
