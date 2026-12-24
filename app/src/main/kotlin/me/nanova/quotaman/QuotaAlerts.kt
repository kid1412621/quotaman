package me.nanova.quotaman

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.QuotaRepository
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.LowQuotaNotice
import me.nanova.quotaman.domain.lowQuotaNotice
import me.nanova.quotaman.domain.lowQuotaNotificationPrefix
import me.nanova.quotaman.domain.UsageKind
import me.nanova.quotaman.ui.AlertChannel
import me.nanova.quotaman.ui.displayLabel
import me.nanova.quotaman.ui.valueText
import me.nanova.quotaman.ui.R as UiResources
import java.time.Clock
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class QuotaRefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as QuotaApplication
        val manual = inputData.getBoolean("manual", false)
        app.refreshQuotas(force = manual, includeDemo = manual)
        app.publish()
        return Result.success()
    }
}

class ResetReminderWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val provider = Provider.entries.firstOrNull { it.name == inputData.getString("provider") } ?: return Result.failure()
        val window = inputData.getString("window") ?: return Result.failure()
        val reset = inputData.getLong("reset", -1)
        if (reset <= 0) return Result.failure()
        (applicationContext as QuotaApplication).alerts.remind(provider, window, reset)
        return Result.success()
    }
}

class QuotaAlerts(private val context: Context, private val repository: QuotaRepository, private val clock: Clock) {
    private val lock = Mutex()
    private val work = WorkManager.getInstance(context)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val ledger = context.getSharedPreferences("notification_windows", Context.MODE_PRIVATE)

    init {
        syncChannels(repository.state.value)
    }

    fun ensureChannel(channel: AlertChannel) {
        notifications.createNotificationChannel(
            NotificationChannel(channel.id, channel.label, NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun syncChannels(state: MonitorState) {
        // Android grants notification permission app-wide. Only expose categories in use.
        val active = AlertChannel.activeFor(state.accounts.keys.mapNotNull(state.alerts::get))
        val existing = notifications.notificationChannels.associateBy { it.id }
        for (channel in AlertChannel.entries) {
            val current = existing[channel.id]
            if (channel in active) {
                if (current?.name != channel.label) ensureChannel(channel)
            } else if (current != null) {
                notifications.deleteNotificationChannel(channel.id)
            }
        }
    }

    suspend fun update() = lock.withLock {
        val now = clock.instant()
        val state = repository.state.value
        syncChannels(state)
        state.accounts.forEach { (provider, account) ->
            val preferences = state.alerts[provider]
            if (preferences?.resetReminder != true) {
                work.cancelAllWorkByTag(tag(provider))
                notifications.activeNotifications
                    .filter { it.tag?.startsWith("${provider.name}/reset/") == true }
                    .forEach { notifications.cancel(it.tag, it.id) }
            }
            val cached = account.status == AccountStatus.CONNECTED || account.showingCache
            if (preferences?.lowQuota != true || !cached) {
                notifications.activeNotifications
                    .filter { it.tag?.startsWith("${provider.name}/low/") == true }
                    .forEach { notifications.cancel(it.tag, it.id) }
            }
            if (!cached) return@forEach
            val reading = account.reading ?: return@forEach
            if (preferences?.lowQuota == true) {
                val intervalMinutes = state.settings.refreshIntervalMinutes
                val thresholdPercent = state.settings.lowQuotaThresholdPercent
                if (reading.isRefreshOverdue(now, intervalMinutes)) {
                    dismissLowQuota("${provider.name}/low/")
                } else {
                    reading.expiredLowQuotaAllowances(now, intervalMinutes, thresholdPercent).forEach { allowance ->
                        val prefix = lowQuotaNotificationPrefix(provider, allowance.id)
                        if (reading.forgetLowQuotaDedup(allowance, now, intervalMinutes, thresholdPercent)) {
                            clearLowQuota(prefix)
                        } else {
                            dismissLowQuota(prefix)
                        }
                    }
                }
                reading.lowQuotaAlertAllowances(now, intervalMinutes, thresholdPercent).forEach { allowance ->
                    val reset = allowance.resetsAt
                    send(
                        AlertChannel.QUOTA, provider, "low/${windowKey(allowance, reset)}",
                        "${provider.label} · ${allowance.quotaStatus(thresholdPercent).label.lowercase()}",
                        "${allowance.displayLabel()} · ${allowance.valueText()} remaining",
                        reset?.let { maxOf(it, now).toEpochMilli() } ?: Long.MAX_VALUE,
                        timeoutMillis = reading.lowQuotaTimeoutMillis(now, intervalMinutes, reset),
                    )
                }
            }
            if (preferences?.resetReminder != true) return@forEach
            reading.allowances.forEach windows@{ allowance ->
                val reset = allowance.resetsAt ?: return@windows
                val id = windowKey(allowance, reset)
                if (reset <= now) {
                    val recorded = ledger.contains("${provider.name}/reset/${allowance.id}/${reset.toEpochMilli()}")
                    if (!recorded && reading.fetchedAt < reset &&
                        now.toEpochMilli() - reset.toEpochMilli() <= TimeUnit.HOURS.toMillis(12)
                    ) {
                        sendReset(provider, allowance, reset.toEpochMilli(), state.settings)
                    }
                    return@windows
                }
                if (!ledger.contains("${provider.name}/reset/$id")) {
                    val request = OneTimeWorkRequestBuilder<ResetReminderWorker>()
                        .setInitialDelay((reset.toEpochMilli() - now.toEpochMilli()), TimeUnit.MILLISECONDS)
                        .setInputData(workDataOf("provider" to provider.name, "window" to allowance.id, "reset" to reset.toEpochMilli()))
                        .addTag(tag(provider))
                        .build()
                    work.enqueueUniqueWork("${tag(provider)}:$id", ExistingWorkPolicy.KEEP, request)
                }
            }
        }
        val cutoff = now.minusSeconds(31 * 24 * 3600L).toEpochMilli()
        ledger.edit().apply {
            ledger.all.forEach { (key, value) -> if (value is Long && value < cutoff) remove(key) }
        }.apply()
    }

    suspend fun remind(provider: Provider, window: String, reset: Long) = lock.withLock {
        val state = repository.state.value
        if (state.alerts[provider]?.resetReminder != true) return@withLock
        val allowance = state.accounts[provider]?.reading?.allowances?.firstOrNull { it.id == window }
            ?: return@withLock
        val now = clock.millis()
        if (now < reset || now - reset > TimeUnit.HOURS.toMillis(12)) return@withLock
        if (allowance.resetsAt?.toEpochMilli() != reset) return@withLock
        sendReset(provider, allowance, reset, state.settings)
    }

    private fun sendReset(provider: Provider, allowance: Allowance, reset: Long, settings: AppSettings) {
        if (!allowance.qualifiesForResetReminder(settings.lowQuotaThresholdPercent, settings.resetReminderOnlyWhenLow)) return
        send(AlertChannel.RESET, provider, "reset/${allowance.id}/$reset", "${provider.label} · estimated reset",
            "The estimated reset time for ${allowance.displayLabel()} has arrived. Refresh to check the current quota.", reset)
    }

    suspend fun disconnect(provider: Provider) = lock.withLock {
        work.cancelAllWorkByTag(tag(provider))
        notifications.activeNotifications.filter { it.tag?.startsWith("${provider.name}/") == true }
            .forEach { notifications.cancel(it.tag, it.id) }
        ledger.edit().apply {
            ledger.all.keys.filter { it.startsWith("${provider.name}/") }.forEach { remove(it) }
        }.apply()
    }

    private fun send(
        channel: AlertChannel,
        provider: Provider,
        key: String,
        title: String,
        message: String,
        ledgerTimestamp: Long,
        timeoutMillis: Long? = null,
    ) {
        val id = "${provider.name}/$key"
        if (!notifications.areNotificationsEnabled() || channel.isBlocked(notifications)) return
        val visible = notifications.activeNotifications.any { it.tag == id && it.id == 0 }
        val notice = lowQuotaNotice(ledger.contains(id), visible, renew = channel == AlertChannel.QUOTA)
        if (notice == LowQuotaNotice.SUPPRESS) return
        val link = Intent(context, MainActivity::class.java).putExtra(PROVIDER_EXTRA, provider.name)
        val pendingIntent = PendingIntent.getActivity(
            context, provider.ordinal, link, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, channel.id)
            .setSmallIcon(UiResources.drawable.ic_quota_symbol)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(pendingIntent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(notice == LowQuotaNotice.UPDATE)
            .apply { if (timeoutMillis != null) setTimeoutAfter(timeoutMillis) }
            .build()
        notifications.notify(id, 0, notification)
        ledger.edit().putLong(id, ledgerTimestamp).apply()
    }

    private fun dismissLowQuota(prefix: String) {
        notifications.activeNotifications
            .filter { it.tag?.startsWith(prefix) == true }
            .forEach { notifications.cancel(it.tag, it.id) }
    }

    private fun clearLowQuota(prefix: String) {
        dismissLowQuota(prefix)
        val staleKeys = ledger.all.keys.filter { it.startsWith(prefix) }
        if (staleKeys.isNotEmpty()) ledger.edit().apply { staleKeys.forEach(::remove) }.apply()
    }

    private fun tag(provider: Provider) = "quota-reset:${provider.name}"
    private fun windowKey(allowance: Allowance, reset: Instant?) =
        "${allowance.id}/${reset?.toEpochMilli() ?: "unknown"}"

}
