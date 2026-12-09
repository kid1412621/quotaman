package me.nanova.ai_quota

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
import me.nanova.ai_quota.design.R as DesignResources
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.Allowance
import me.nanova.ai_quota.domain.Provider
import me.nanova.ai_quota.domain.QuotaRepository
import me.nanova.ai_quota.domain.QuotaStatus
import me.nanova.ai_quota.domain.UsageKind
import me.nanova.ai_quota.presentation.displayLabel
import me.nanova.ai_quota.presentation.valueText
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
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Quota alerts", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    suspend fun update() = lock.withLock {
        val now = clock.instant()
        val state = repository.state.value
        state.accounts.forEach { (provider, account) ->
            val preferences = state.alerts[provider]
            if (preferences?.resetReminder != true) work.cancelAllWorkByTag(tag(provider))
            if (preferences?.lowQuota != true) {
                notifications.activeNotifications
                    .filter { it.tag?.startsWith("${provider.name}/low/") == true }
                    .forEach { notifications.cancel(it.tag, it.id) }
            }
            if (account.status != AccountStatus.CONNECTED) return@forEach
            val reading = account.reading ?: return@forEach
            if (preferences?.lowQuota == true) {
                val intervalMinutes = state.settings.refreshIntervalMinutes
                val thresholdPercent = state.settings.lowQuotaThresholdPercent
                if (!reading.isRefreshOverdue(now, intervalMinutes)) {
                    reading.allowances.filter {
                        it.kind == UsageKind.INCLUDED && it.quotaStatus(thresholdPercent) == QuotaStatus.AVAILABLE
                    }.forEach { allowance ->
                        ledger.edit().remove("${provider.name}/low/${allowance.id}/unknown").apply()
                    }
                }
                reading.lowQuotaAlertAllowances(now, intervalMinutes, thresholdPercent).forEach { allowance ->
                    val reset = allowance.resetsAt
                    send(
                        provider, "low/${windowKey(allowance, reset)}",
                        "${provider.label} · ${allowance.quotaStatus(thresholdPercent).label.lowercase()}",
                        "${allowance.displayLabel()} · ${allowance.valueText()} remaining",
                        reset?.let { maxOf(it, now).toEpochMilli() } ?: Long.MAX_VALUE,
                    )
                }
            }
            if (preferences?.resetReminder != true) return@forEach
            reading.allowances.forEach windows@{ allowance ->
                val reset = allowance.resetsAt ?: return@windows
                val id = windowKey(allowance, reset)
                if (reset <= now) {
                    if (reading.fetchedAt < reset && now.toEpochMilli() - reset.toEpochMilli() <= TimeUnit.HOURS.toMillis(12)) {
                        sendReset(provider, allowance, reset.toEpochMilli())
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
        sendReset(provider, allowance, reset)
    }

    private fun sendReset(provider: Provider, allowance: Allowance, reset: Long) {
        send(provider, "reset/${allowance.id}/$reset", "${provider.label} · estimated reset",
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

    private fun send(provider: Provider, key: String, title: String, message: String, ledgerTimestamp: Long) {
        val id = "${provider.name}/$key"
        if (ledger.contains(id) || !notifications.areNotificationsEnabled() ||
            notifications.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        ) return
        val link = Intent(context, MainActivity::class.java).putExtra(PROVIDER_EXTRA, provider.name)
        val pendingIntent = PendingIntent.getActivity(
            context, provider.ordinal, link, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(DesignResources.drawable.ic_quota_symbol)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(pendingIntent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        notifications.notify(id, 0, notification)
        ledger.edit().putLong(id, ledgerTimestamp).apply()
    }

    private fun tag(provider: Provider) = "quota-reset:${provider.name}"
    private fun windowKey(allowance: Allowance, reset: Instant?) =
        "${allowance.id}/${reset?.toEpochMilli() ?: "unknown"}"

    private companion object { const val CHANNEL = "quota_alerts" }
}
