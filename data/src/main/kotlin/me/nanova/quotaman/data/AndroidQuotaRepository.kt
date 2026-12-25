package me.nanova.quotaman.data

import android.content.Context
import me.nanova.quotaman.domain.GrokBillingResult
import me.nanova.quotaman.domain.withGrokTokens
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.AlertPreferences
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.BatteryWidgetLayout
import me.nanova.quotaman.domain.DeviceSignInProgress
import me.nanova.quotaman.domain.TokenReportStatus
import me.nanova.quotaman.domain.BrowserCallback
import me.nanova.quotaman.domain.BrowserConnectResult
import me.nanova.quotaman.domain.BrowserSignIn
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.captureSession
import me.nanova.quotaman.domain.geminiAccountIndex
import me.nanova.quotaman.domain.MonitorState
import me.nanova.quotaman.domain.ProgressBarStyle
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderOrderTarget
import me.nanova.quotaman.domain.QuotaRepository
import me.nanova.quotaman.domain.QuotaDateFormat
import me.nanova.quotaman.domain.QuotaTextSize
import me.nanova.quotaman.domain.QuotaValueMode
import me.nanova.quotaman.domain.ThemeMode
import me.nanova.quotaman.domain.WidgetStyle
import me.nanova.quotaman.domain.ModelBarDirection
import me.nanova.quotaman.domain.moveProvider
import me.nanova.quotaman.domain.parseProviderOrder
import java.time.Clock
import java.time.ZoneId
import java.time.ZoneOffset
import java.io.IOException
import org.json.JSONException
import me.nanova.quotaman.domain.refreshed
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

class AndroidQuotaRepository(
    context: Context,
    private val clock: Clock,
    antigravityClientId: String = "",
    antigravityClientSecret: String = "",
) : QuotaRepository {
    private val preferences = context.getSharedPreferences("quotaman", Context.MODE_PRIVATE)
    private val accounts = AccountStore(preferences)
    private val copilot = CopilotAdapter(clock)
    private val grok = GrokAdapter(clock)
    private val adapters = providerAdapters(clock, copilot, grok, antigravityClientId, antigravityClientSecret)
    private val locks = Provider.entries.associateWith { Mutex() }
    private val orderLock = Mutex()
    private val pendingOAuth = mutableMapOf<Provider, PendingOAuth>()
    private val loopbacks = mutableMapOf<Provider, LoopbackCallback>()
    private val browserSignInEpoch = AtomicLong()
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
                dynamicColor = preferences.getBoolean("dynamic_color", AppSettings().dynamicColor),
                refreshIntervalMinutes = preferences.getInt("refresh_interval_minutes", 30).coerceIn(15, 120),
                lowQuotaThresholdPercent = preferences.getInt("low_quota_threshold", 20).coerceIn(5, 50),
                resetReminderOnlyWhenLow = preferences.getBoolean("reset_reminder_only_when_low", false),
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
                modelBarDirection = ModelBarDirection.entries.firstOrNull {
                    it.name == preferences.getString("model_bar_direction", null)
                } ?: ModelBarDirection.HORIZONTAL,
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

    override suspend fun connectGrokDashboard(
        onProgress: (DeviceSignInProgress) -> Unit,
    ): BrowserConnectResult = withContext(Dispatchers.IO) {
        val attempt = beginConnection(Provider.GROK)
        when (val result = grok.dashboard.authorize(onProgress)) {
            is DeviceAuthorization.Rejected -> result.reason
            is DeviceAuthorization.Authorized -> {
                coroutineContext.ensureActive()
                onProgress(DeviceSignInProgress.CheckingQuota)
                BrowserConnectResult.Completed(saveConnection(
                    Provider.GROK, attempt, ConnectionMethod.GROK_DASHBOARD, result.credential,
                ))
            }
        }
    }

    override suspend fun connectWithDeviceCode(
        provider: Provider,
        onProgress: (DeviceSignInProgress) -> Unit,
    ): BrowserConnectResult {
        val auth = adapters.getValue(provider).deviceAuth ?: return BrowserConnectResult.Failure.UNAVAILABLE
        val attempt = beginConnection(provider)
        return auth.connectDevice(onProgress) { credential ->
            withContext(Dispatchers.IO) {
                saveConnection(provider, attempt, ConnectionMethod.DEVICE_CODE, credential)
            }
        }
    }

    override suspend fun connectWithWebSession(provider: Provider, sessionCookie: String, pageUrl: String): AccountStatus =
        withContext(Dispatchers.IO) {
            val signIn = adapters.getValue(provider).access.webSignIn
                ?: return@withContext AccountStatus.METRICS_UNAVAILABLE
            val header = signIn.captureSession(sessionCookie) ?: return@withContext AccountStatus.SIGN_IN_EXPIRED
            val attempt = beginConnection(provider)
            saveConnection(
                provider,
                attempt,
                ConnectionMethod.WEB_SESSION,
                StoredCredential(
                    accessToken = "",
                    sessionCookie = header,
                    accountId = signIn.geminiAccountIndex(pageUrl),
                ),
            )
        }

    override fun invalidateBrowserSignIns(): Long = browserSignInEpoch.incrementAndGet()

    override suspend fun startBrowserSignIn(provider: Provider): BrowserSignIn? {
        val oauth = adapters.getValue(provider).browserOAuth?.takeIf { it.available } ?: return null
        val epoch = browserSignInEpoch.incrementAndGet()
        val loopback = LoopbackCallback.open(oauth.callbackPath)
        try {
            val attempt = beginConnection(provider)
            val challenge = oauth.challenge(loopback.redirectUri)
            loopback.expectedState = challenge.state
            val published = locks.getValue(provider).withLock {
                if (browserSignInEpoch.get() != epoch) {
                    loopback.close()
                    false
                } else {
                    loopbacks.remove(provider)?.close()
                    loopbacks[provider] = loopback
                    pendingOAuth[provider] = PendingOAuth(
                        challenge.verifier,
                        challenge.state,
                        attempt,
                        loopback.redirectUri,
                        epoch,
                    )
                    true
                }
            }
            if (!published) return null
            return BrowserSignIn(
                challenge.authorizationUrl,
                oauth.browserInstructions,
                loopback.redirectUri,
            )
        } catch (error: Throwable) {
            loopback.close()
            locks.getValue(provider).withLock {
                if (pendingOAuth[provider]?.epoch == epoch) {
                    pendingOAuth.remove(provider)
                    loopbacks.remove(provider)
                }
            }
            throw error
        }
    }

    override suspend fun awaitBrowserCallback(provider: Provider): BrowserCallback {
        val loopback = locks.getValue(provider).withLock { loopbacks[provider] } ?: return BrowserCallback.Closed
        return withContext(Dispatchers.IO) {
            coroutineContext.job.invokeOnCompletion { error ->
                if (error != null) loopback.close()
            }
            loopback.await()
        }
    }

    override suspend fun finishBrowserSignIn(
        provider: Provider,
        callback: String,
        method: ConnectionMethod,
    ): BrowserConnectResult {
        val oauth = adapters.getValue(provider).browserOAuth ?: return BrowserConnectResult.Failure.UNAVAILABLE
        val pending = locks.getValue(provider).withLock {
            loopbacks.remove(provider)?.close()
            val current = pendingOAuth[provider] ?: return BrowserConnectResult.Failure.EXPIRED
            if (current.attempt != connectionAttempts.getValue(provider)) {
                pendingOAuth.remove(provider)
                return BrowserConnectResult.Failure.EXPIRED
            }
            current
        }
        return when (val authorization = oauth.exchange(pending.verifier, pending.state, callback, pending.redirectUri)) {
            is DeviceAuthorization.Rejected -> authorization.reason
            is DeviceAuthorization.Authorized -> withContext(Dispatchers.IO) {
                locks.getValue(provider).withLock { pendingOAuth.remove(provider) }
                BrowserConnectResult.Completed(
                    saveConnection(provider, pending.attempt, method, authorization.credential)
                )
            }
        }
    }

    override suspend fun cancelBrowserSignIn(startedBefore: Long) {
        Provider.entries.forEach { provider ->
            locks.getValue(provider).withLock {
                val pending = pendingOAuth[provider] ?: return@withLock
                if (pending.epoch >= startedBefore) return@withLock
                pendingOAuth.remove(provider)
                loopbacks.remove(provider)?.close()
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
                    val saved = result.credential ?: credential
                    val previous = accounts.credential(provider)
                    val existing = state.value.accounts[provider]?.takeIf {
                        previous?.matchesBurnAccount(provider, saved) == true
                    }
                    val linked = if (existing?.grokBillingLinked == true)
                        saved.withGrokBilling(previous?.grokBillingSession) else saved
                    val encrypted = accounts.encrypt(provider, linked) ?: return@withLock AccountStatus.REFRESH_FAILED
                    coroutineContext.ensureActive()
                    val baseline = existing?.copy(connectionMethod = method)
                        ?: Account(AccountStatus.CONNECTED, connectionMethod = method)
                    val account = baseline.applyReading(provider, result)
                    if (!accounts.writeAccount(provider, account, encrypted)) return@withLock AccountStatus.REFRESH_FAILED
                    // Also invalidate history jobs that began while the sign-in prompt was open.
                    connectionAttempts[provider] = attempt + 1
                    mutableState.update { it.copy(accounts = it.accounts + (provider to account)) }
                    AccountStatus.CONNECTED
                }
            }
        }

    override suspend fun markRefreshFailed(provider: Provider) = withContext(Dispatchers.IO) {
        locks.getValue(provider).withLock {
            val previous = state.value.accounts[provider] ?: return@withLock
            rememberRefreshFailure(provider, previous)
        }
    }

    override suspend fun refresh(provider: Provider): Unit = withContext(Dispatchers.IO) {
        locks.getValue(provider).withLock {
            val previous = state.value.accounts[provider] ?: return@withLock
            val credential = accounts.credential(provider)
            val result = if (credential == null) FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
            else refreshWithCredential(provider, previous, credential)
            val replacement = when (result) {
                is FetchResult.Success -> result.credential
                is FetchResult.Failed -> result.credential
            }
            val encrypted = replacement?.let { accounts.encrypt(provider, it) }
            if (replacement != null && encrypted == null) {
                rememberRefreshFailure(provider, previous)
                return@withLock
            }
            val baseline = previous.scopedToCredential(provider, credential, replacement)
            val account = when (result) {
                is FetchResult.Success -> baseline.applyReading(provider, result)
                is FetchResult.Failed -> baseline.refreshFailed(result.status)
            }
            if (accounts.writeAccount(provider, account, encrypted)) {
                mutableState.update { it.copy(accounts = it.accounts + (provider to account)) }
            } else {
                rememberRefreshFailure(provider, previous)
            }
        }
    }

    private fun rememberRefreshFailure(provider: Provider, previous: Account) {
        val failed = previous.refreshFailed()
        accounts.writeAccount(provider, failed)
        mutableState.update { it.copy(accounts = it.accounts + (provider to failed)) }
    }

    private fun Account.applyReading(provider: Provider, result: FetchResult.Success): Account {
        val zone = if (provider == Provider.COPILOT) ZoneOffset.UTC else ZoneId.systemDefault()
        val account = refreshed(result.reading, zone, result.dailyTokens)
        if (provider != Provider.CODEX) return account
        val today = result.reading.fetchedAt.atZone(zone).toLocalDate()
        return account.copy(codexModels = codexModels.updated(result.codexModels, today))
    }

    private fun liveGrok(): Account? = grokAccount()?.takeIf { it.status == AccountStatus.CONNECTED }

    // Quota refresh can fail while a billing history request is already in flight.
    // Keep that result; only a real sign-out drops it.
    private fun grokAccount(): Account? = state.value.takeUnless { it.demo }?.accounts?.get(Provider.GROK)

    private fun grokForHistory(): Account? = grokAccount()?.takeIf {
        it.status == AccountStatus.CONNECTED || it.showingCache
    }

    override suspend fun linkGrokBilling(
        onProgress: (DeviceSignInProgress) -> Unit,
    ): GrokBillingResult = withContext(Dispatchers.IO) {
        val provider = Provider.GROK
        val lock = locks.getValue(provider)
        val attempt = lock.withLock {
            if (liveGrok() == null) return@withContext GrokBillingResult.UNAVAILABLE
            connectionAttempts.getValue(provider)
        }
        try {
            val token = grok.dashboard.browserSession(onProgress, forBilling = true)
                ?: return@withContext GrokBillingResult.EXPIRED
            coroutineContext.ensureActive()
            onProgress(DeviceSignInProgress.CheckingQuota)
            val billing = GrokBilling(token.access)
            val snapshot = lock.withLock {
                if (attempt != connectionAttempts[provider]) return@withContext GrokBillingResult.UNAVAILABLE
                val account = liveGrok() ?: return@withContext GrokBillingResult.UNAVAILABLE
                val credential = accounts.credential(provider) ?: return@withContext GrokBillingResult.UNAVAILABLE
                if (credential.grokDashboardKey == null &&
                    credential.expiresAt?.isBefore(clock.instant().plusSeconds(30)) == true
                ) {
                    (renewCredential(provider, account, grok, credential) as? DeviceAuthorization.Authorized)
                        ?.credential ?: return@withContext GrokBillingResult.EXPIRED
                } else credential
            }
            if (!billing.matches(snapshot) { grok.verifiedEmail(snapshot) }) {
                return@withContext GrokBillingResult.ACCOUNT_MISMATCH
            }
            billing.checkAccess(clock.instant())
            lock.withLock {
                coroutineContext.ensureActive()
                val account = liveGrok() ?: return@withContext GrokBillingResult.UNAVAILABLE
                val current = accounts.credential(provider) ?: return@withContext GrokBillingResult.UNAVAILABLE
                if (attempt != connectionAttempts[provider] || !snapshot.matchesBurnAccount(provider, current)) {
                    return@withContext GrokBillingResult.ACCOUNT_MISMATCH
                }
                setBillingSession(account, current, token)
                GrokBillingResult.LINKED
            }
        } catch (_: GrokBillingAuthRequired) {
            GrokBillingResult.EXPIRED
        } catch (_: IOException) {
            GrokBillingResult.NETWORK
        } catch (_: JSONException) {
            GrokBillingResult.UNAVAILABLE
        }
    }

    override suspend fun unlinkGrokBilling() = withContext(Dispatchers.IO) {
        locks.getValue(Provider.GROK).withLock {
            val account = state.value.accounts[Provider.GROK] ?: return@withLock
            val credential = accounts.credential(Provider.GROK) ?: return@withLock
            setBillingSession(account, credential, null)
        }
    }

    private fun setBillingSession(account: Account, credential: StoredCredential, token: GrokBillingSession?) {
        val provider = Provider.GROK
        val encrypted = accounts.encrypt(provider, credential.withGrokBilling(token))
            ?: throw IOException("Could not encrypt billing session")
        val updated = account.copy(
            grokBillingLinked = token != null, grokHistoryAt = null,
            reading = account.reading?.copy(tokenReportStatus = null),
        )
        if (!accounts.writeAccount(provider, updated, encrypted)) throw IOException("Could not save billing session")
        connectionAttempts[provider] = connectionAttempts.getValue(provider) + 1
        mutableState.update { it.copy(accounts = it.accounts + (provider to updated)) }
    }

    fun needsGrokHistory(): Boolean {
        val account = grokForHistory() ?: return false
        if (!account.grokBillingLinked && account.connectionMethod != ConnectionMethod.GROK_DASHBOARD) return false
        val fetched = account.reading?.fetchedAt ?: return false
        if (account.needsModelBackfill()) return true
        return account.grokHistoryAt?.let { it < fetched } ?: true
    }

    suspend fun syncGrokHistory(): Boolean = withContext(Dispatchers.IO) {
        val provider = Provider.GROK
        val lock = locks.getValue(provider)
        val sync = lock.withLock {
            if (!needsGrokHistory()) return@withContext true
            val account = grokForHistory() ?: return@withContext true
            val credential = accounts.credential(provider) ?: return@withContext true
            GrokHistorySync(connectionAttempts.getValue(provider), credential, account.grokHistoryAt, account.needsModelBackfill())
        }
        val attempt = sync.attempt
        val credential = sync.credential
        val previous = sync.previous
        val fullBackfill = sync.fullBackfill
        val now = clock.instant()
        val zone = ZoneId.systemDefault()
        var retry = false
        val history = try {
            val session = credential.grokBillingSession
            val token = if (session != null && session.needsRenewal(now)) {
                // Serialize refresh-token rotation with quota refresh, unlink and account changes.
                lock.withLock {
                    val account = grokForHistory() ?: return@withContext !needsGrokHistory()
                    if (connectionAttempts[provider] != attempt) return@withContext !needsGrokHistory()
                    val current = accounts.credential(provider) ?: return@withContext true
                    val latest = current.grokBillingSession ?: throw GrokBillingAuthRequired()
                    if (latest.access != session.access) return@withLock latest.access
                    val renewed = grok.dashboard.renewBilling(latest)
                    val encrypted = accounts.encrypt(provider, current.withGrokBilling(renewed))
                        ?: throw IOException("Could not encrypt renewed session")
                    if (!accounts.writeAccount(provider, account, encrypted)) throw IOException("Could not save renewal")
                    renewed.access
                }
            } else grok.dashboard.billingToken(credential)
            GrokBilling(token).history(if (fullBackfill) null else previous, now, zone)
        } catch (_: GrokBillingAuthRequired) {
            null
        } catch (_: IOException) {
            retry = true
            null
        } catch (_: JSONException) {
            null
        }
        lock.withLock {
            coroutineContext.ensureActive()
            val account = grokForHistory() ?: return@withContext !needsGrokHistory()
            if (connectionAttempts[provider] != attempt || account.grokHistoryAt != previous) {
                return@withContext !needsGrokHistory()
            }
            val status = when {
                retry -> TokenReportStatus.UNAVAILABLE
                history == null -> TokenReportStatus.UNREADABLE
                history.daily.isEmpty() -> TokenReportStatus.EMPTY
                else -> TokenReportStatus.RECEIVED
            }
            val today = now.atZone(zone).toLocalDate()
            val updated = account.withGrokTokens(
                history?.daily.orEmpty(),
                today,
                history?.models.orEmpty().mapValues { (_, models) -> models.mapValues { it.value.toDouble() } },
            ).copy(
                reading = account.reading?.copy(tokenReportStatus = status),
                grokHistoryAt = if (history == null) previous else now,
                grokBillingDates = (account.grokBillingDates + history?.daily.orEmpty().keys)
                    .filterTo(mutableSetOf()) { it in today.minusDays(90)..today },
            )
            if (!accounts.writeAccount(provider, updated)) return@withContext false
            mutableState.update { it.copy(accounts = it.accounts + (provider to updated)) }
            // A refresh that finished while pages were loading needs its own follow-up.
            if (history == null) !retry else !needsGrokHistory()
        }
    }

    private fun liveCopilot(): Account? = state.value.takeUnless { it.demo }?.accounts?.get(Provider.COPILOT)
        ?.takeIf { it.status == AccountStatus.CONNECTED || it.showingCache }

    fun needsCopilotHistory() = !liveCopilot()?.pendingCopilotDates(clock.instant()).isNullOrEmpty()

    // Fetch outside the account lock. Commit each completed day to the current
    // account only while this connection is still active. Stop on replacement.
    suspend fun syncCopilotHistory(): Boolean = withContext(Dispatchers.IO) {
        val provider = Provider.COPILOT
        val lock = locks.getValue(provider)
        val (attempt, credential, dates) = lock.withLock {
            val account = liveCopilot() ?: return@withContext true
            val credential = accounts.credential(provider) ?: return@withContext true
            Triple(connectionAttempts.getValue(provider), credential, account.pendingCopilotDates(clock.instant()))
        }
        try {
            copilot.importHistory(credential, dates) { date, values, models ->
                lock.withLock {
                    if (connectionAttempts[provider] != attempt) return@withLock false
                    val account = liveCopilot() ?: return@withLock false
                    val updated = account.withCopilotReport(date, values, clock.instant(), models)
                    if (!accounts.writeAccount(provider, updated)) throw IOException("Could not save daily report")
                    mutableState.update { it.copy(accounts = it.accounts + (provider to updated)) }
                    true
                }
            }
            // A replacement may have requested work while this unique job was still running.
            lock.withLock { connectionAttempts[provider] == attempt || !needsCopilotHistory() }
        } catch (failure: HttpFailure) {
            // Authentication and permission errors are handled by the regular refresh.
            failure.code < 500 && failure.code != 429
        } catch (_: IOException) {
            false
        } catch (_: JSONException) {
            true
        }
    }

    private suspend fun refreshWithCredential(
        provider: Provider, account: Account, credential: StoredCredential,
    ): FetchResult {
        val adapter = adapters.getValue(provider)
        val expired = credential.expiresAt?.let { it <= clock.instant().plusSeconds(60) } == true &&
            credential.sessionCookie == null
        var current = credential
        if (expired) {
            if (credential.refreshToken == null) return FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
            current = when (val renewed = renewCredential(provider, account, adapter, current)) {
                is DeviceAuthorization.Authorized -> renewed.credential
                is DeviceAuthorization.Rejected -> return FetchResult.Failed(
                    if (renewed.reason == BrowserConnectResult.Failure.NETWORK) AccountStatus.REFRESH_FAILED
                    else AccountStatus.SIGN_IN_EXPIRED
                )
                null -> return FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
            }
        }
        val result = adapter.fetch(current)
        if (result !is FetchResult.Failed || result.status != AccountStatus.SIGN_IN_EXPIRED) return result
        if (current.refreshToken == null) return result
        return when (val renewed = renewCredential(provider, account, adapter, current)) {
            is DeviceAuthorization.Authorized -> adapter.fetch(renewed.credential)
            is DeviceAuthorization.Rejected -> FetchResult.Failed(
                if (renewed.reason == BrowserConnectResult.Failure.NETWORK) AccountStatus.REFRESH_FAILED
                else AccountStatus.SIGN_IN_EXPIRED
            )
            null -> result
        }
    }

    private suspend fun renewCredential(
        provider: Provider,
        account: Account,
        adapter: ProviderAdapter,
        credential: StoredCredential,
    ): DeviceAuthorization? = withContext(NonCancellable) {
        // A rotated refresh token cannot be used again, so the replacement is stored before returning.
        val authorization = adapter.renew(credential) ?: adapter.deviceAuth?.renew(credential) ?: return@withContext null
        if (authorization is DeviceAuthorization.Authorized) {
            // A rotated device token must never carry a linked billing session to another user.
            if (provider == Provider.GROK && credential.changesBurnAccount(provider, authorization.credential)) {
                return@withContext DeviceAuthorization.Rejected(BrowserConnectResult.Failure.EXPIRED)
            }
            val encrypted = accounts.encrypt(provider, authorization.credential)
            if (encrypted == null || !accounts.writeAccount(provider, account, encrypted)) {
                return@withContext DeviceAuthorization.Rejected(BrowserConnectResult.Failure.NETWORK)
            }
        }
        authorization
    }

    override suspend fun disconnect(provider: Provider): Unit = withContext(Dispatchers.IO) {
        locks.getValue(provider).withLock {
            check(accounts.delete(provider)) { "Could not remove local account" }
            connectionAttempts[provider] = connectionAttempts.getValue(provider) + 1
            pendingOAuth.remove(provider)
            loopbacks.remove(provider)?.close()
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
            .putBoolean("reset_reminder_only_when_low", settings.resetReminderOnlyWhenLow)
            .putString("quota_text_size", settings.quotaTextSize.name)
            .putString("quota_date_format", settings.quotaDateFormat.name)
            .putString("quota_value_mode", settings.quotaValueMode.name)
            .putString("app_progress_style", settings.appProgressStyle.name)
            .putString("widget_progress_style", settings.widgetProgressStyle.name)
            .putString("widget_style", settings.widgetStyle.name)
            .putString("model_bar_direction", settings.modelBarDirection.name)
            .putString("battery_widget_layout", settings.batteryWidgetLayout.name)
            .apply()
        mutableState.update { it.copy(settings = settings) }
    }
}

private data class GrokHistorySync(
    val attempt: Long,
    val credential: StoredCredential,
    val previous: Instant?,
    val fullBackfill: Boolean,
)

private data class PendingOAuth(
    val verifier: String,
    val state: String,
    val attempt: Long,
    val redirectUri: String,
    val epoch: Long,
)
