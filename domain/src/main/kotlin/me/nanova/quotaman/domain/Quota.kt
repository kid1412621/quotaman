package me.nanova.quotaman.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow

enum class Provider(val label: String) {
    CODEX("OpenAI Codex"),
    CLAUDE("Claude Code"),
    GEMINI("Gemini"),
    ANTIGRAVITY("Google Antigravity"),
    COPILOT("GitHub Copilot"),
    GROK("Grok Build"),
}

enum class UsageKind { INCLUDED, TOTAL, ADDITIONAL, DISCOUNTED }
enum class AccountStatus { DISCONNECTED, CONNECTED, SIGN_IN_EXPIRED, REFRESH_FAILED, METRICS_UNAVAILABLE, BILLING_ACCESS_UNAVAILABLE }
enum class QuotaStatus(val label: String) {
    AVAILABLE("Available"), LOW("Low quota"), EXHAUSTED("Exhausted"), UNKNOWN("Remaining unavailable")
}

data class Allowance(
    val id: String,
    val label: String,
    val unit: String,
    val used: Double? = null,
    val remaining: Double? = null,
    val capacity: Double? = null,
    val remainingPercent: Double? = null,
    val resetsAt: Instant? = null,
    val kind: UsageKind = UsageKind.INCLUDED,
    val windowSeconds: Long? = null,
) {
    // Keep the stored unit stable so existing Burn history and widget selections still match.
    val displayUnit: String get() = if (id == "copilot_chat") "used" else unit

    val left: Double?
        get() = remaining ?: capacity?.let { total -> used?.let { (total - it).coerceAtLeast(0.0) } }

    val fractionLeft: Double?
        get() = remainingPercent?.div(100.0)?.coerceIn(0.0, 1.0)
            ?: capacity?.takeIf { it > 0 }?.let { total -> left?.div(total)?.coerceIn(0.0, 1.0) }

    val fractionUsed: Double?
        get() = fractionLeft?.let { 1.0 - it }

    val quotaStatus: QuotaStatus
        get() = quotaStatus()

    fun quotaStatus(lowThresholdPercent: Int = 20): QuotaStatus = when {
        left == 0.0 || fractionLeft == 0.0 -> QuotaStatus.EXHAUSTED
        fractionLeft != null && fractionLeft!! <= (lowThresholdPercent.coerceIn(1, 99) / 100.0) -> QuotaStatus.LOW
        left != null || fractionLeft != null -> QuotaStatus.AVAILABLE
        else -> QuotaStatus.UNKNOWN
    }

    fun qualifiesForResetReminder(lowThresholdPercent: Int, onlyWhenLow: Boolean): Boolean {
        if (!onlyWhenLow) return true
        return when (quotaStatus(lowThresholdPercent)) {
            QuotaStatus.LOW, QuotaStatus.EXHAUSTED -> true
            QuotaStatus.AVAILABLE, QuotaStatus.UNKNOWN -> false
        }
    }
}

// Optional daily usage is fetched separately from the quota counters.
enum class TokenReportStatus { RECEIVED, EMPTY, UNAVAILABLE, UNREADABLE }

data class Reading(
    val allowances: List<Allowance>,
    val fetchedAt: Instant,
    val subscriptionPlan: String? = null,
    val tokenReportStatus: TokenReportStatus? = null,
) {
    fun previews(selectedIds: Set<String>?): List<Allowance> {
        val selected = if (selectedIds != null) allowances.filter { it.id in selectedIds } else allowances.filter {
            it.kind == UsageKind.INCLUDED && (it.label.contains("5-hour", true) || it.label.contains("weekly", true) || it.id == "session")
        }
        return selected.ifEmpty { listOfNotNull(primary) }
    }

    val primary: Allowance?
        get() {
            val included = allowances.filter { it.kind == UsageKind.INCLUDED }
            return included.minByOrNull {
                when (it.quotaStatus) {
                    QuotaStatus.EXHAUSTED -> 0.0
                    QuotaStatus.UNKNOWN -> Double.POSITIVE_INFINITY
                    else -> it.fractionLeft ?: 1.0
                }
            } ?: allowances.firstOrNull()
        }

    fun isRefreshOverdue(now: Instant, intervalMinutes: Int = 30): Boolean =
        Duration.between(fetchedAt, now) >= Duration.ofMinutes(intervalMinutes.toLong().coerceAtLeast(1))

    fun isStale(now: Instant, intervalMinutes: Int = 30): Boolean =
        isRefreshOverdue(now, intervalMinutes) ||
            allowances.any { it.resetsAt?.let { reset -> reset <= now } == true }

    fun lowQuotaAlertAllowances(
        now: Instant,
        intervalMinutes: Int = 30,
        lowThresholdPercent: Int = 20,
    ): List<Allowance> {
        if (isRefreshOverdue(now, intervalMinutes)) return emptyList()
        return allowances.filter { allowance ->
            allowance.kind == UsageKind.INCLUDED && allowance.lowQuotaAlertCurrent(now, fetchedAt, lowThresholdPercent)
        }
    }

    // How long a posted low-quota notification may stay up without another app update.
    // The system dismisses it at this deadline. Dedup for the same window stays saved.
    fun lowQuotaTimeoutMillis(now: Instant, intervalMinutes: Int = 30, reset: Instant? = null): Long {
        val freshness = fetchedAt.plus(Duration.ofMinutes(intervalMinutes.toLong().coerceAtLeast(1)))
        val deadline = if (reset != null && reset > now && reset > fetchedAt) minOf(freshness, reset) else freshness
        return Duration.between(now, deadline).toMillis().coerceAtLeast(1)
    }

    // Overdue and reset-passed windows are dismissed without forgetting that they were sent.
    // Forgetting is only for a fresh recovery, so the same window can alert again later.
    fun forgetLowQuotaDedup(
        allowance: Allowance,
        now: Instant,
        intervalMinutes: Int = 30,
        lowThresholdPercent: Int = 20,
    ): Boolean = !isRefreshOverdue(now, intervalMinutes) &&
        allowance.kind == UsageKind.INCLUDED &&
        allowance.quotaStatus(lowThresholdPercent) == QuotaStatus.AVAILABLE

    // Notifications for these windows should be cleared. An overdue cache expires every
    // included window. A fresh cache expires a window that recovered or whose reset passed.
    fun expiredLowQuotaAllowances(
        now: Instant,
        intervalMinutes: Int = 30,
        lowThresholdPercent: Int = 20,
    ): List<Allowance> {
        val included = allowances.filter { it.kind == UsageKind.INCLUDED }
        if (isRefreshOverdue(now, intervalMinutes)) return included
        return included.filter { !it.lowQuotaAlertCurrent(now, fetchedAt, lowThresholdPercent) &&
            (it.quotaStatus(lowThresholdPercent) == QuotaStatus.AVAILABLE ||
                it.resetsAt?.let { reset -> reset <= now && reset > fetchedAt } == true) }
    }
}

enum class LowQuotaNotice { POST, UPDATE, SUPPRESS }

// A visible quota alert is refreshed in place. Reset reminders are one-time:
// renew is false, so a recorded reminder stays suppressed even while it is visible.
// A dismissed or timed-out quota alert also stays suppressed until the quota recovers.
fun lowQuotaNotice(recorded: Boolean, visible: Boolean, renew: Boolean = true): LowQuotaNotice = when {
    !recorded -> LowQuotaNotice.POST
    renew && visible -> LowQuotaNotice.UPDATE
    else -> LowQuotaNotice.SUPPRESS
}

private fun Allowance.lowQuotaAlertCurrent(
    now: Instant,
    fetchedAt: Instant,
    lowThresholdPercent: Int,
): Boolean {
    val reset = resetsAt
    val status = quotaStatus(lowThresholdPercent)
    return (status == QuotaStatus.LOW || status == QuotaStatus.EXHAUSTED) &&
        (reset == null || reset > now || reset <= fetchedAt)
}

data class AlertPreferences(val lowQuota: Boolean = false, val resetReminder: Boolean = false)
data class Account(
    val status: AccountStatus,
    val reading: Reading? = null,
    val connectionMethod: ConnectionMethod? = null,
    val burn: BurnHistory = emptyMap(),
    val dailyReports: Map<LocalDate, DailyReport> = emptyMap(),
    val grokHistoryAt: Instant? = null,
    val grokBillingLinked: Boolean = false,
    val grokBillingDates: Set<LocalDate> = emptySet(),
    val modelTokens: ModelTokenHistory = emptyMap(),
    val codexModels: CodexModelHistory = CodexModelHistory(),
    val consecutiveFailures: Int = 0,
) {
    val showingCache: Boolean get() = reading != null && status.isFetchFailure
    val updatesDelayed: Boolean get() = showingCache && consecutiveFailures >= 3

    fun refreshFailed(reason: AccountStatus = AccountStatus.REFRESH_FAILED): Account {
        // A dropped connection must not turn an auth or billing denial back into cached quota.
        val next = if (status.isAccessDenial && reason.isFetchFailure) status else reason
        return copy(
            status = next,
            consecutiveFailures = if (next.isFetchFailure) consecutiveFailures.coerceIn(0, 2) + 1 else 0,
        )
    }
}

private val AccountStatus.isFetchFailure: Boolean
    get() = this == AccountStatus.REFRESH_FAILED || this == AccountStatus.METRICS_UNAVAILABLE

private val AccountStatus.isAccessDenial: Boolean
    get() = this == AccountStatus.SIGN_IN_EXPIRED || this == AccountStatus.BILLING_ACCESS_UNAVAILABLE

enum class ConnectionMethod(val title: String, val description: String, val preference: Int) {
    GROK_DASHBOARD("Grok dashboard", "Sign in through Cursor for model allowances and automatic personal token history.", 1),
    BROWSER_OAUTH("Sign in with browser", "Sign in on the provider's website and authorize access to your account.", 2),
    WEB_SESSION("Sign in within app", "Sign in here and save your session securely on this device.", 1),
    DEVICE_CODE("Device code", "Copy a one-time code and enter it on the provider's website to approve access.", 0),
    PERSONAL_ACCESS_TOKEN("Personal access token", "Generate a token in your account settings and paste it here.", 3),
}

data class ConnectionOption(
    val method: ConnectionMethod,
    val instructions: String? = null,
)

data class CredentialPrompt(
    val label: String,
    val instructions: String,
    val setupLabel: String,
    val setupUrl: String,
)

data class WebSignIn(
    val startUrl: String,
    val cookieUrl: String,
    val finishHost: String,
    val requiredCookiePrefix: String,
    val acceptedCookiePrefixes: List<String>,
)

data class BrowserSignIn(
    val authorizationUrl: String,
    val instructions: String,
    val redirectPrefix: String,
)

sealed interface BrowserCallback {
    data class Ready(val callback: String) : BrowserCallback
    data object Closed : BrowserCallback
    data object TimedOut : BrowserCallback
}

data class ProviderAccess(
    val note: String,
    val url: String,
    val credential: CredentialPrompt? = null,
    val methods: List<ConnectionOption> = emptyList(),
    val linkLabel: String = "Open usage page",
    val webSignIn: WebSignIn? = null,
) {
    val canConnect: Boolean get() = methods.isNotEmpty()
}

/** Chrome mobile agent without the WebView marker. Google rejects the default WebView agent during sign-in. */
const val SESSION_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

fun WebSignIn.acceptsCookie(name: String): Boolean = acceptedCookiePrefixes.any { prefix ->
    name == prefix || name.startsWith(prefix) && (prefix.endsWith("token") || prefix.endsWith("PSID"))
}

fun WebSignIn.geminiAccountIndex(pageUrl: String): String? {
    if (!finishHost.equals("gemini.google.com", ignoreCase = true)) return null
    val uri = runCatching { java.net.URI(pageUrl) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val expected = finishHost.lowercase()
    if (host != expected && !host.endsWith(".$expected")) return null
    return GEMINI_ACCOUNT.find(uri.path.orEmpty())?.groupValues?.get(1) ?: "0"
}

private val GEMINI_ACCOUNT = Regex("^/u/(\\d+)(?:/|$)")

fun WebSignIn.pageFinished(pageUrl: String): Boolean {
    val host = runCatching { java.net.URI(pageUrl).host }.getOrNull()?.lowercase() ?: return false
    val expected = finishHost.lowercase()
    return host == expected || host.endsWith(".$expected")
}

fun WebSignIn.captureSession(rawCookie: String?): String? {
    if (rawCookie.isNullOrBlank()) return null
    val kept = rawCookie.split(';').mapNotNull { part ->
        val name = part.substringBefore('=').trim()
        val value = part.substringAfter('=', "").trim()
        if (name.isEmpty() || value.isEmpty() || !acceptsCookie(name)) return@mapNotNull null
        if (name.any { it !in '!'..'~' } || value.any { it !in '!'..'~' }) return@mapNotNull null
        name to value
    }
    if (kept.none { (name, _) -> name.startsWith(requiredCookiePrefix) }) return null
    val header = kept.joinToString("; ") { (name, value) -> "$name=$value" }
    return header.takeIf { it.length <= 24_576 }
}

sealed interface DeviceSignInProgress {
    data object CheckingQuota : DeviceSignInProgress
}

data class BrowserApproval(val code: String?, val verificationUrl: String, val siteName: String) : DeviceSignInProgress

sealed interface BrowserConnectResult {
    data class Completed(val status: AccountStatus) : BrowserConnectResult
    enum class Failure : BrowserConnectResult { UNAVAILABLE, DECLINED, EXPIRED, NETWORK }
}
enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

enum class QuotaTextSize(val label: String, val scale: Float) {
    SMALL("Small", 0.85f), DEFAULT("Default", 1f), LARGE("Large", 1.25f),
}

enum class QuotaDateFormat(val label: String) {
    LOCALIZED("Month name"), NUMERIC("Numeric date"), RELATIVE("Relative time"),
}

enum class QuotaValueMode(val label: String) {
    REMAINING("Remaining"), USED("Used"),
}

enum class ProgressBarStyle(val label: String) {
    STRAIGHT("Straight"), CURLY("Curly"), CIRCLE("Circle"),
}

enum class ModelBarDirection(val label: String) {
    HORIZONTAL("Horizontal"), VERTICAL("Vertical"),
}

enum class WidgetStyle(val label: String) {
    STANDARD("Standard"), BATTERY("Battery"),
}

enum class BatteryWidgetLayout(val label: String) {
    CIRCLE("Circle"), BAR("Bar"),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val refreshIntervalMinutes: Int = 30,
    val lowQuotaThresholdPercent: Int = 20,
    val resetReminderOnlyWhenLow: Boolean = false,
    val quotaTextSize: QuotaTextSize = QuotaTextSize.DEFAULT,
    val quotaDateFormat: QuotaDateFormat = QuotaDateFormat.LOCALIZED,
    val quotaValueMode: QuotaValueMode = QuotaValueMode.REMAINING,
    val appProgressStyle: ProgressBarStyle = ProgressBarStyle.CURLY,
    val widgetProgressStyle: ProgressBarStyle = ProgressBarStyle.CURLY,
    val widgetStyle: WidgetStyle = WidgetStyle.STANDARD,
    val modelBarDirection: ModelBarDirection = ModelBarDirection.HORIZONTAL,
    val batteryWidgetLayout: BatteryWidgetLayout = BatteryWidgetLayout.CIRCLE,
)

data class MonitorState(
    val demo: Boolean,
    val samples: Map<Provider, Reading>,
    val accounts: Map<Provider, Account>,
    val widgetProviders: Set<Provider>,
    val alerts: Map<Provider, AlertPreferences>,
    val appOrder: List<Provider> = Provider.entries,
    val widgetOrder: List<Provider> = Provider.entries,
    val settings: AppSettings = AppSettings(),
    val appWindows: Map<Provider, Set<String>> = emptyMap(),
    val widgetWindows: Map<Provider, Set<String>> = emptyMap(),
) {
    val monitoredProviders: List<Provider>
        get() = appOrder.filter { if (demo) it in samples else it in accounts }

    // Preview preferences affect what is shown, not whether the account is usable.
    // A fetch failure keeps the last reading until that reading is stale. Sign-in
    // and billing failures do not.
    fun quotaStatus(provider: Provider, now: Instant): QuotaStatus {
        val account = accounts[provider]
        if (!demo && account?.status != AccountStatus.CONNECTED && account?.showingCache != true) {
            return QuotaStatus.UNKNOWN
        }
        val current = reading(provider) ?: return QuotaStatus.UNKNOWN
        if (current.isStale(now, settings.refreshIntervalMinutes)) return QuotaStatus.UNKNOWN
        return current.primary?.quotaStatus(settings.lowQuotaThresholdPercent) ?: QuotaStatus.UNKNOWN
    }

    fun allowanceIsStale(provider: Provider, now: Instant): Boolean {
        if (demo) return false
        val account = accounts[provider] ?: return true
        if (account.status != AccountStatus.CONNECTED && !account.showingCache) return true
        val current = reading(provider) ?: return true
        return current.isStale(now, settings.refreshIntervalMinutes)
    }

    fun reading(provider: Provider): Reading? =
        if (demo) samples[provider] else accounts[provider]?.reading

    fun previews(provider: Provider, widget: Boolean = false): List<Allowance> =
        reading(provider)?.previews((if (widget) widgetWindows else appWindows)[provider]).orEmpty()
}

enum class ProviderOrderTarget { APP, WIDGET }

fun lowQuotaNotificationPrefix(provider: Provider, allowanceId: String) = "${provider.name}/low/$allowanceId/"

fun parseProviderOrder(stored: String?): List<Provider> {
    val saved = stored.orEmpty().split(',').mapNotNull { name ->
        Provider.entries.firstOrNull { it.name == name }
    }
    return (saved + Provider.entries).distinct()
}

fun List<Provider>.moveProvider(provider: Provider, earlier: Boolean): List<Provider> {
    val current = indexOf(provider)
    val destination = current + if (earlier) -1 else 1
    if (current < 0 || destination !in indices) return this
    return toMutableList().apply {
        removeAt(current)
        add(destination, provider)
    }
}

enum class GrokBillingResult { LINKED, ACCOUNT_MISMATCH, EXPIRED, UNAVAILABLE, NETWORK }

interface QuotaRepository {
    val state: StateFlow<MonitorState>
    val access: Map<Provider, ProviderAccess>
    suspend fun setDemo(enabled: Boolean)
    suspend fun refreshDemo()
    suspend fun connect(provider: Provider, credential: String): AccountStatus
    suspend fun connectWithDeviceCode(provider: Provider, onProgress: (DeviceSignInProgress) -> Unit): BrowserConnectResult
    suspend fun connectGrokDashboard(onProgress: (DeviceSignInProgress) -> Unit): BrowserConnectResult
    suspend fun linkGrokBilling(onProgress: (DeviceSignInProgress) -> Unit): GrokBillingResult
    suspend fun unlinkGrokBilling()
    suspend fun connectWithWebSession(provider: Provider, sessionCookie: String, pageUrl: String): AccountStatus
    fun invalidateBrowserSignIns(): Long
    suspend fun startBrowserSignIn(provider: Provider): BrowserSignIn?
    suspend fun awaitBrowserCallback(provider: Provider): BrowserCallback
    suspend fun finishBrowserSignIn(
        provider: Provider,
        callback: String,
        method: ConnectionMethod = ConnectionMethod.BROWSER_OAUTH,
    ): BrowserConnectResult
    suspend fun cancelBrowserSignIn(startedBefore: Long)
    suspend fun refresh(provider: Provider)
    suspend fun markRefreshFailed(provider: Provider)
    suspend fun disconnect(provider: Provider)
    suspend fun setWidgetProvider(provider: Provider, visible: Boolean)
    suspend fun setPreviewWindows(provider: Provider, widget: Boolean, windowIds: Set<String>)
    suspend fun moveProvider(target: ProviderOrderTarget, provider: Provider, earlier: Boolean)
    suspend fun setProviderOrder(target: ProviderOrderTarget, order: List<Provider>)
    suspend fun setAlerts(provider: Provider, alerts: AlertPreferences)
    suspend fun updateSettings(settings: AppSettings)
}
