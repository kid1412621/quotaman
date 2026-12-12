package me.nanova.quotaman

import android.app.Application
import androidx.glance.appwidget.updateAll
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
            BuildConfig.GITHUB_APP_CLIENT_ID,
            BuildConfig.ANTIGRAVITY_OAUTH_CLIENT_ID,
            BuildConfig.ANTIGRAVITY_OAUTH_CLIENT_SECRET,
        )
    }
    val refreshQuotas by lazy { RefreshQuotas(repository, clock) }
    val alerts by lazy { QuotaAlerts(this, repository, clock) }

    override fun onCreate() {
        super.onCreate()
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
        alerts.update()
        QuotaWidget().updateAll(this)
        QuotaBatteryWidget().updateAll(this)
        BurnWidget().updateAll(this)
    }
}
