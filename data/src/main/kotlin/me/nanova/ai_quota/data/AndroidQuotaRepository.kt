package me.nanova.ai_quota.data

import android.content.Context
import me.nanova.ai_quota.domain.Account
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.AlertPreferences
import me.nanova.ai_quota.domain.AppSettings
import me.nanova.ai_quota.domain.BatteryWidgetLayout
import me.nanova.ai_quota.domain.BrowserApproval
import me.nanova.ai_quota.domain.BrowserConnectResult
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.MonitorState
import me.nanova.ai_quota.domain.ProgressBarStyle
import me.nanova.ai_quota.domain.Provider
import me.nanova.ai_quota.domain.ProviderOrderTarget
import me.nanova.ai_quota.domain.QuotaRepository
import me.nanova.ai_quota.domain.QuotaDateFormat
import me.nanova.ai_quota.domain.QuotaTextSize
import me.nanova.ai_quota.domain.QuotaValueMode
import me.nanova.ai_quota.domain.ThemeMode
import me.nanova.ai_quota.domain.WidgetStyle
import me.nanova.ai_quota.domain.moveProvider
import me.nanova.ai_quota.domain.parseProviderOrder
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class AndroidQuotaRepository(context: Context, private val clock: Clock, githubClientId: String) : QuotaRepository {
    private val preferences = context.getSharedPreferences("quota_monitor", Context.MODE_PRIVATE)
    private val accounts = AccountStore(preferences)
    private val adapters = providerAdapters(clock, githubClientId)
    private val locks = Provider.entries.associateWith { Mutex() }
    private val orderLock = Mutex()
    // Each entry is accessed only while holding that provider's lock.
    private val connectionAttempts = Provider.entries.associateWith { 0L }.toMutableMap()

    override val access = adapters.mapValues { it.value.access }

    private val savedWidgetStyle = preferences.getString("widget_style", null)

    private val mutableState = MutableStateFlow(
        MonitorState(
            demo = preferences.getBoolean("demo", true),
            samples = demoReadings(
                Instant.ofEpochMilli(preferences.getLong("demoAnchor", clock.millis()))
            ),
            accounts = Provider.entries.mapNotNull { provider ->
                accounts.readAccount(provider)?.let { provider to it }
            }.toMap(),
            widgetProviders = Provider.entries.filter {
                preferences.getBoolean("widget_${it.name}", true)
            }.toSet(),
            alerts = Provider.entries.associateWith {
                AlertPreferences(
                    preferences.getBoolean("low_${it.name}", false),
                    preferences.getBoolean("reset_${it.name}", false),
                )
            },
            appOrder = parseProviderOrder(preferences.getString("app_order", null)),
            widgetOrder = parseProviderOrder(preferences.getString("widget_order", null)),
            appWindows = Provider.entries.mapNotNull { p -> (preferences.getStringSet("app_windows_${p.name}", null) ?: preferences.getString("app_window_${p.name}", null)?.let(::setOf))?.let { p to it.toSet() } }.toMap(),
            widgetWindows = Provider.entries.mapNotNull { p -> (preferences.getStringSet("widget_windows_${p.name}", null) ?: preferences.getString("widget_window_${p.name}", null)?.let(::setOf))?.let { p to it.toSet() } }.toMap(),
            settings = AppSettings(
                themeMode = ThemeMode.entries.firstOrNull {
                    it.name == preferences.getString("theme_mode", null)
                } ?: ThemeMode.SYSTEM,
                dynamicColor = preferences.getBoolean("dynamic_color", true),
                refreshIntervalMinutes = preferences.getInt("refresh_interval_minutes", 30).coerceIn(15, 120),
                lowQuotaThresholdPercent = preferences.getInt("low_quota_threshold", 20).coerceIn(5, 50),
                quotaTextSize = QuotaTextSize.entries.firstOrNull {
                    it.name == preferences.getString("quota_text_size", null)
                } ?: QuotaTextSize.DEFAULT,
                quotaDateFormat = QuotaDateFormat.entries.firstOrNull {
                    it.name == preferences.getString("quota_date_format", null)
                } ?: QuotaDateFormat.LOCALIZED,
                quotaValueMode = QuotaValueMode.entries.firstOrNull {
                    it.name == preferences.getString("quota_value_mode", null)
                } ?: QuotaValueMode.REMAINING,
                appProgressStyle = ProgressBarStyle.entries.firstOrNull {
                    it.name == preferences.getString("app_progress_style", null)
                } ?: ProgressBarStyle.CURLY,
                widgetProgressStyle = ProgressBarStyle.entries.firstOrNull {
                    it.name == preferences.getString("widget_progress_style", null)
                } ?: ProgressBarStyle.CURLY,
                widgetStyle = when (savedWidgetStyle) {
                    "BATTERY_BARS" -> WidgetStyle.BATTERY
                    else -> WidgetStyle.entries.firstOrNull { it.name == savedWidgetStyle } ?: WidgetStyle.STANDARD
                },
                batteryWidgetLayout = BatteryWidgetLayout.entries.firstOrNull {
                    it.name == preferences.getString("battery_widget_layout", null)
                } ?: if (savedWidgetStyle == "BATTERY_BARS") BatteryWidgetLayout.BAR else BatteryWidgetLayout.CIRCLE,
            ),
        )
    )
    override val state = mutableState.asStateFlow()

    init {
        if (!preferences.contains("demoAnchor")) {
            preferences.edit().putLong("demoAnchor", state.value.samples.getValue(Provider.CODEX).fetchedAt.toEpochMilli()).apply()
        }
    }

    override suspend fun setDemo(enabled: Boolean) {
        preferences.edit().putBoolean("demo", enabled).apply()
        mutableState.update { it.copy(demo = enabled) }
    }

    override suspend fun refreshDemo() {
        val now = clock.instant()
        preferences.edit().putLong("demoAnchor", now.toEpochMilli()).apply()
        mutableState.update { it.copy(samples = demoReadings(now)) }
    }

    override suspend fun connect(provider: Provider, credential: String): AccountStatus =
        withContext(Dispatchers.IO) {
            if (adapters.getValue(provider).access.credential == null) {
                return@withContext AccountStatus.METRICS_UNAVAILABLE
            }
            val clean = credential.trim()
            if (clean.isEmpty() || clean.any { it !in '!'..'~' }) {
                return@withContext AccountStatus.SIGN_IN_EXPIRED
            }
            val attempt = beginConnection(provider)
            saveConnection(provider, attempt, ConnectionMethod.PERSONAL_ACCESS_TOKEN, StoredCredential(clean))
        }

    override suspend fun connectWithDeviceCode(
        provider: Provider,
        onApproval: (BrowserApproval) -> Unit,
    ): BrowserConnectResult {
        val auth = adapters.getValue(provider).deviceAuth ?: return BrowserConnectResult.Failure.UNAVAILABLE
        val attempt = beginConnection(provider)
        return when (val authorization = auth.authorize(onApproval)) {
            is DeviceAuthorization.Rejected -> authorization.reason
            is DeviceAuthorization.Authorized -> withContext(Dispatchers.IO) {
                BrowserConnectResult.Completed(
                    saveConnection(provider, attempt, ConnectionMethod.DEVICE_CODE, authorization.credential)
                )
            }
        }
    }

    private suspend fun beginConnection(provider: Provider): Long = locks.getValue(provider).withLock {
        val attempt = connectionAttempts.getValue(provider) + 1
        connectionAttempts[provider] = attempt
        attempt
    }

    private suspend fun saveConnection(
        provider: Provider,
        attempt: Long,
        method: ConnectionMethod,
        credential: StoredCredential,
    ): AccountStatus =
        locks.getValue(provider).withLock {
            if (attempt != connectionAttempts.getValue(provider)) return@withLock AccountStatus.REFRESH_FAILED
            when (val result = adapters.getValue(provider).fetch(credential)) {
                is FetchResult.Failed -> result.status
                is FetchResult.Success -> {
                    val encrypted = accounts.encrypt(provider, credential) ?: return@withLock AccountStatus.REFRESH_FAILED
                    coroutineContext.ensureActive()
                    val account = Account(AccountStatus.CONNECTED, result.reading, method)
                    if (!accounts.writeAccount(provider, account, encrypted)) return@withLock AccountStatus.REFRESH_FAILED
                    mutableState.update { it.copy(accounts = it.accounts + (provider to account)) }
                    AccountStatus.CONNECTED
                }
            }
        }

    override suspend fun refresh(provider: Provider): Unit = withContext(Dispatchers.IO) {
        locks.getValue(provider).withLock {
            val previous = state.value.accounts[provider] ?: return@withLock
            val credential = accounts.credential(provider)
            val result = if (credential == null) FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
            else refreshWithCredential(provider, previous, credential)
            val account = when (result) {
                is FetchResult.Success -> previous.copy(status = AccountStatus.CONNECTED, reading = result.reading)
                is FetchResult.Failed -> previous.copy(status = result.status)
            }
            if (accounts.writeAccount(provider, account)) {
                mutableState.update { it.copy(accounts = it.accounts + (provider to account)) }
            }
        }
    }

    private suspend fun refreshWithCredential(
        provider: Provider, account: Account, credential: StoredCredential,
    ): FetchResult {
        val adapter = adapters.getValue(provider)
        val expired = credential.expiresAt?.let { it <= clock.instant().plusSeconds(60) } == true
        val result = if (expired) FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
        else adapter.fetch(credential)
        if (result !is FetchResult.Failed || result.status != AccountStatus.SIGN_IN_EXPIRED) return result

        if (credential.refreshToken == null) return result
        val auth = adapter.deviceAuth ?: return result
        // Once GitHub rotates a token, the previous refresh token cannot be used again.
        val renewed = withContext(NonCancellable) {
            val authorization = auth.renew(credential)
            if (authorization is DeviceAuthorization.Authorized) {
                val encrypted = accounts.encrypt(provider, authorization.credential)
                if (encrypted == null || !accounts.writeAccount(provider, account, encrypted)) {
                    return@withContext DeviceAuthorization.Rejected(BrowserConnectResult.Failure.NETWORK)
                }
            }
            authorization
        }
        return when (renewed) {
            is DeviceAuthorization.Rejected -> FetchResult.Failed(
                if (renewed.reason == BrowserConnectResult.Failure.NETWORK) AccountStatus.REFRESH_FAILED
                else AccountStatus.SIGN_IN_EXPIRED
            )
            is DeviceAuthorization.Authorized -> adapter.fetch(renewed.credential)
        }
    }

    override suspend fun disconnect(provider: Provider): Unit = withContext(Dispatchers.IO) {
        locks.getValue(provider).withLock {
            check(accounts.delete(provider)) { "Could not remove local account" }
            connectionAttempts[provider] = connectionAttempts.getValue(provider) + 1
            mutableState.update {
                it.copy(
                    accounts = it.accounts - provider,
                    alerts = it.alerts + (provider to AlertPreferences()),
                )
            }
        }
    }

    override suspend fun setWidgetProvider(provider: Provider, visible: Boolean) {
        preferences.edit().putBoolean("widget_${provider.name}", visible).apply()
        mutableState.update {
            it.copy(widgetProviders = if (visible) it.widgetProviders + provider else it.widgetProviders - provider)
        }
    }

    override suspend fun setPreviewWindows(provider: Provider, widget: Boolean, windowIds: Set<String>) {
        val key = "${if (widget) "widget" else "app"}_windows_${provider.name}"
        preferences.edit().putStringSet(key, windowIds.toSet()).apply()
        mutableState.update { state ->
            val current = if (widget) state.widgetWindows else state.appWindows
            val updated = current + (provider to windowIds.toSet())
            if (widget) state.copy(widgetWindows = updated) else state.copy(appWindows = updated)
        }
    }

    override suspend fun moveProvider(target: ProviderOrderTarget, provider: Provider, earlier: Boolean) {
        orderLock.withLock {
            val app = target == ProviderOrderTarget.APP
            val current = if (app) state.value.appOrder else state.value.widgetOrder
            val changed = current.moveProvider(provider, earlier)
            if (changed == current) return@withLock
            val key = if (app) "app_order" else "widget_order"
            preferences.edit().putString(key, changed.joinToString(",") { it.name }).apply()
            mutableState.update { if (app) it.copy(appOrder = changed) else it.copy(widgetOrder = changed) }
        }
    }

    override suspend fun setProviderOrder(target: ProviderOrderTarget, order: List<Provider>) {
        require(order.size == Provider.entries.size && order.toSet() == Provider.entries.toSet())
        orderLock.withLock {
            val app = target == ProviderOrderTarget.APP
            preferences.edit().putString(if (app) "app_order" else "widget_order", order.joinToString(",") { it.name }).apply()
            mutableState.update { if (app) it.copy(appOrder = order.toList()) else it.copy(widgetOrder = order.toList()) }
        }
    }

    override suspend fun setAlerts(provider: Provider, alerts: AlertPreferences) {
        locks.getValue(provider).withLock {
            if (provider !in state.value.accounts) return@withLock
            preferences.edit()
                .putBoolean("low_${provider.name}", alerts.lowQuota)
                .putBoolean("reset_${provider.name}", alerts.resetReminder)
                .apply()
            mutableState.update { it.copy(alerts = it.alerts + (provider to alerts)) }
        }
    }

    override suspend fun updateSettings(settings: AppSettings) {
        preferences.edit()
            .putString("theme_mode", settings.themeMode.name)
            .putBoolean("dynamic_color", settings.dynamicColor)
            .putInt("refresh_interval_minutes", settings.refreshIntervalMinutes)
            .putInt("low_quota_threshold", settings.lowQuotaThresholdPercent)
            .putString("quota_text_size", settings.quotaTextSize.name)
            .putString("quota_date_format", settings.quotaDateFormat.name)
            .putString("quota_value_mode", settings.quotaValueMode.name)
            .putString("app_progress_style", settings.appProgressStyle.name)
            .putString("widget_progress_style", settings.widgetProgressStyle.name)
            .putString("widget_style", settings.widgetStyle.name)
            .putString("battery_widget_layout", settings.batteryWidgetLayout.name)
            .apply()
        mutableState.update { it.copy(settings = settings) }
    }
}
