package me.nanova.quotaman

import android.app.Application
import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import me.nanova.quotaman.data.AndroidQuotaRepository
import me.nanova.quotaman.domain.RefreshQuotas
import java.time.Clock
import java.util.concurrent.TimeUnit

class QuotaApplication : Application() {
    private val clock = Clock.systemUTC()
    val repository by lazy {
        AndroidQuotaRepository(
            this,
            clock,
            BuildConfig.ANTIGRAVITY_OAUTH_CLIENT_ID,
            BuildConfig.ANTIGRAVITY_OAUTH_CLIENT_SECRET,
        )
    }
    val refreshQuotas by lazy { RefreshQuotas(repository, clock) }
    lateinit var alerts: QuotaAlerts
        private set

    override fun onCreate() {
        super.onCreate()
        alerts = QuotaAlerts(this, repository, clock)
        schedulePeriodicRefresh(repository.state.value.settings.refreshIntervalMinutes, ExistingPeriodicWorkPolicy.KEEP)
    }

    fun schedulePeriodicRefresh(
        intervalMinutes: Int,
        policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE,
    ) {
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "quota-refresh",
            policy,
            PeriodicWorkRequestBuilder<QuotaRefreshWorker>(intervalMinutes.toLong().coerceAtLeast(15), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }

    suspend fun publish() {
        if (repository.needsGrokHistory()) {
            WorkManager.getInstance(this).enqueueUniqueWork(
                "grok-dashboard-usage",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<GrokHistoryWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                    .build(),
            )
        }
        if (repository.needsCopilotHistory()) {
            WorkManager.getInstance(this).enqueueUniqueWork(
                "copilot-daily-usage",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CopilotHistoryWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                    .build(),
            )
        }
        alerts.update()
        QuotaWidget().updateAll(this)
        QuotaBatteryWidget().updateAll(this)
        BurnWidget().updateAll(this)
        ModelBurnWidget().updateAll(this)
    }
}

class GrokHistoryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as QuotaApplication
        val complete = app.repository.syncGrokHistory()
        BurnWidget().updateAll(app)
        ModelBurnWidget().updateAll(app)
        return if (complete || runAttemptCount >= 2) Result.success() else Result.retry()
    }
}

class CopilotHistoryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as QuotaApplication
        val complete = app.repository.syncCopilotHistory()
        BurnWidget().updateAll(app)
        ModelBurnWidget().updateAll(app)
        return if (complete || runAttemptCount >= 2) Result.success() else Result.retry()
    }
}
