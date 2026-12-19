package me.nanova.quotaman.data

import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.CodexModelHistory
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.ConnectionOption
import me.nanova.quotaman.domain.CredentialPrompt
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.CopilotMetric
import me.nanova.quotaman.domain.burnKey
import java.io.IOException
import java.net.URL
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

// A workspace ID alone can be shared by several users. A Gemini account index
// is also not a stable identity. Never transfer a different user's history.
internal fun StoredCredential.matchesBurnAccount(provider: Provider, other: StoredCredential): Boolean {
    // Older Copilot credentials predate storage of GitHub's numeric user ID.
    if (provider == Provider.COPILOT && accountId == null && accessToken.isNotBlank()) {
        return accessToken == other.accessToken
    }
    if (accountId != other.accountId) return false
    if (provider == Provider.GROK && (grokDashboardKey != null || other.grokDashboardKey != null)) {
        return grokDashboardKey != null && other.grokDashboardKey != null && !accountId.isNullOrBlank()
    }
    if (!sessionCookie.isNullOrBlank() && sessionCookie == other.sessionCookie) return true
    if (accessToken.isNotBlank() && accessToken == other.accessToken) return true
    if (provider == Provider.COPILOT) return (accountId?.toLongOrNull() ?: 0) > 0
    if ((provider != Provider.CODEX && provider != Provider.GROK) || accountId.isNullOrBlank()) return false
    fun subject(token: String): String? = runCatching {
        val payload = java.util.Base64.getUrlDecoder().decode(token.split('.')[1])
        (JSONObject(payload.toString(Charsets.UTF_8)).opt("sub") as? String)?.takeIf { it.isNotBlank() }
    }.getOrNull()
    val previous = subject(accessToken) ?: return false
    return previous == subject(other.accessToken)
}

// Cookie rotation alone is not an identity change. A known workspace or user
// that differs must not keep the previous account's quota or burn history.
internal fun StoredCredential.changesBurnAccount(provider: Provider, other: StoredCredential): Boolean {
    if (accountId != null && other.accountId != null && accountId != other.accountId) return true
    if (provider != Provider.CODEX && provider != Provider.GROK) return false
    val previous = accessToken.jwtSubject() ?: return false
    val next = other.accessToken.jwtSubject() ?: return false
    return previous != next
}

internal fun Account.scopedToCredential(
    provider: Provider,
    stored: StoredCredential?,
    replacement: StoredCredential?,
): Account = if (stored != null && replacement != null && stored.changesBurnAccount(provider, replacement)) {
    Account(status, connectionMethod = connectionMethod)
} else {
    this
}

private fun String.jwtSubject(): String? = runCatching {
    val payload = java.util.Base64.getUrlDecoder().decode(split('.')[1])
    (JSONObject(payload.toString(Charsets.UTF_8)).opt("sub") as? String)?.takeIf { it.isNotBlank() }
}.getOrNull()

internal sealed interface FetchResult {
    data class Success(
        val reading: Reading,
        val credential: StoredCredential? = null,
        val dailyTokens: Map<LocalDate, Long> = emptyMap(),
        val codexModels: CodexModelHistory = CodexModelHistory(),
    ) : FetchResult
    data class Failed(val status: AccountStatus, val credential: StoredCredential? = null) : FetchResult
}

internal interface BrowserOAuthClient {
    val available: Boolean
    val callbackPath: String get() = "/auth/callback"
    val browserInstructions: String
        get() = "Approve access in the phone’s browser. This app continues when the provider returns."
    fun challenge(redirectUri: String): OAuthChallenge
    suspend fun exchange(verifier: String, state: String, callback: String, redirectUri: String): DeviceAuthorization
    suspend fun renew(credential: StoredCredential): DeviceAuthorization
}

internal data class OAuthChallenge(
    val verifier: String,
    val state: String,
    val authorizationUrl: String,
    val redirectPrefix: String,
)

internal interface ProviderAdapter {
    val access: ProviderAccess
    val deviceAuth: DeviceAuth? get() = null
    val browserOAuth: BrowserOAuthClient? get() = null
    suspend fun fetch(credential: StoredCredential): FetchResult
    suspend fun renew(credential: StoredCredential): DeviceAuthorization? = null
}

internal fun providerAdapters(
    clock: Clock,
    copilot: CopilotAdapter,
    grok: GrokAdapter,
    antigravityClientId: String,
    antigravityClientSecret: String,
): Map<Provider, ProviderAdapter> = mapOf(
    Provider.CODEX to CodexAdapter(clock),
    Provider.CLAUDE to ClaudeAdapter(clock),
    Provider.GEMINI to GeminiAdapter(clock),
    Provider.ANTIGRAVITY to AntigravityAdapter(clock, antigravityClientId, antigravityClientSecret),
    Provider.COPILOT to copilot,
    Provider.GROK to grok,
)

private class UnavailableAdapter(note: String, url: String, linkLabel: String = "Open usage page") : ProviderAdapter {
    override val access = ProviderAccess(note, url, linkLabel = linkLabel)
    override suspend fun fetch(credential: StoredCredential) = FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
}

internal class CopilotAdapter(
    private val clock: Clock,
    private val get: (String, String) -> JSONObject = ::githubGet,
) : ProviderAdapter {
    override val deviceAuth = GitHubDeviceAuth(clock)

    override val access = ProviderAccess(
        note = "Personal billing reports show AI credits or premium requests. Remaining quota appears when GitHub shares it for this provider.",
        url = "https://github.com/settings/billing",
        methods = listOf(
            ConnectionOption(ConnectionMethod.DEVICE_CODE, "Approve Quotaman with your GitHub account."),
            ConnectionOption(ConnectionMethod.PERSONAL_ACCESS_TOKEN, "Use a fine-grained token with Plan: read access."),
        ),
        credential = CredentialPrompt(
            label = "GitHub token",
            instructions = "Create a fine-grained token for your personal account. Under Account permissions, select Plan → Read-only. Leave repository access at Public repositories. Generate the token and paste it below. Organization-paid Copilot usage is excluded.",
            setupLabel = "Create a token on GitHub",
            setupUrl = "https://github.com/settings/personal-access-tokens/new?name=Quotaman&plan=read",
        ),
    )

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        try {
            val (login, id) = user(credential)
            val month = YearMonth.now(clock.withZone(ZoneOffset.UTC))
            // GitHub resets individual included credits at the start of each UTC calendar month.
            val reset = month.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC)
            val snapshot = optionalReport("/copilot_internal/user", credential.accessToken)
            val quota = mergeCopilotQuota(emptyList(), snapshot, clock.instant())
            val billing = try {
                val report = get(reportPath(login, month), credential.accessToken)
                val totals = copilotAllowances(report, reset).ifEmpty {
                    fallbackReport(login, month, credential.accessToken)?.let { copilotAllowances(it.second, reset) }.orEmpty()
                }
                if (quota.isEmpty() && totals.isEmpty() && report.getJSONArray("usageItems").length() != 0) {
                    return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                }
                totals
            } catch (error: IOException) {
                if (quota.isEmpty() || error is HttpFailure && error.code == 401) throw error
                emptyList()
            } catch (error: JSONException) {
                if (quota.isEmpty()) throw error
                emptyList()
            }
            val allowances = if (billing.isEmpty()) quota else mergeCopilotQuota(billing, snapshot, clock.instant())
            // A valid empty month (e.g. on the first) can still have previous daily reports.
            val identified = if (credential.accountId == id) null else StoredCredential(
                credential.accessToken, credential.refreshToken, credential.expiresAt, accountId = id,
                githubClientId = credential.githubClientId,
            )
            val plan = if (snapshot?.optString("access_type_sku") == "free_limited_copilot") "Free"
                else (snapshot?.opt("copilot_plan") as? String)?.takeIf { it.isNotBlank() }
            FetchResult.Success(Reading(allowances, clock.instant(), subscriptionPlan = plan), credential = identified)
        } catch (error: HttpFailure) {
            FetchResult.Failed(
                when (error.code) {
                    401 -> AccountStatus.SIGN_IN_EXPIRED
                    403, 404 -> AccountStatus.BILLING_ACCESS_UNAVAILABLE
                    else -> AccountStatus.REFRESH_FAILED
                }
            )
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun user(credential: StoredCredential): Pair<String, String> {
        val user = get("/user", credential.accessToken)
        val login = user.getString("login")
        val id = user.getLong("id")
        if (!login.matches(Regex("[A-Za-z0-9-]{1,39}")) || id <= 0 ||
            (credential.accountId != null && credential.accountId != id.toString())
        ) throw JSONException("Invalid GitHub user")
        return login to id.toString()
    }

    private fun reportPath(login: String, month: YearMonth, endpoint: String = "ai_credit/usage") =
        "/users/$login/settings/billing/$endpoint?year=${month.year}&month=${month.monthValue}"

    private fun optionalReport(path: String, token: String): JSONObject? = try {
        get(path, token)
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    // These reports overlap. Take the first usable source, never add totals across reports.
    private fun fallbackReport(login: String, month: YearMonth, token: String): Pair<String, JSONObject>? {
        for (endpoint in listOf("usage/summary", "premium_request/usage")) {
            val path = reportPath(login, month, endpoint)
            try {
                val report = get(path, token)
                if (copilotCounters(report).isNotEmpty()) return endpoint to report
            } catch (error: HttpFailure) {
                if (error.code !in listOf(403, 404)) throw error
            } catch (_: JSONException) {
                continue
            }
        }
        return null
    }

    suspend fun importHistory(
        credential: StoredCredential,
        dates: List<LocalDate>,
        save: suspend (LocalDate, Map<String, Double>, Map<String, Double>) -> Boolean,
    ) {
        if (dates.isEmpty()) return
        val login = user(credential).first
        // Probe alternatives once per month instead of issuing three requests for every empty day.
        val fallbacks = mutableMapOf<YearMonth, String?>()
        for (date in dates) {
            currentCoroutineContext().ensureActive()
            val path = reportPath(login, YearMonth.from(date)) + "&day=${date.dayOfMonth}"
            // An invalid day stays pending. HTTP failures still stop the batch.
            val loaded = try {
                val report = get(path, credential.accessToken)
                val daily = copilotDailyValues(report, date)
                val models = copilotDailyModels(report, date).orEmpty()
                if (!daily.isNullOrEmpty() || report.getJSONArray("usageItems").length() > 0) daily to models else {
                    val month = YearMonth.from(date)
                    if (month !in fallbacks) fallbacks[month] = fallbackReport(login, month, credential.accessToken)?.first
                    val endpoint = fallbacks[month]
                    if (endpoint == null) daily to models else {
                        val alternate = reportPath(login, month, endpoint) + "&day=${date.dayOfMonth}"
                        val fallback = get(alternate, credential.accessToken)
                        copilotDailyValues(fallback, date) to copilotDailyModels(fallback, date).orEmpty()
                    }
                }
            } catch (_: JSONException) {
                null
            } ?: continue
            val (values, models) = loaded
            if (values == null) continue
            if (!save(date, values, models)) return
        }
    }
}

internal class HttpFailure(val code: Int) : IOException()

private fun githubGet(path: String, token: String): JSONObject {
    val connection = URL("https://api.github.com$path").openConnection() as HttpsURLConnection
    return try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2026-03-10")
        connection.setRequestProperty("Authorization", "Bearer $token")
        val code = connection.responseCode
        if (code != 200) throw HttpFailure(code)
        connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    } finally {
        connection.disconnect()
    }
}

internal fun copilotAllowances(report: JSONObject, reset: java.time.Instant): List<Allowance> =
    copilotCounters(report).map { (metric, value) ->
        metric.window.copy(label = metric.monthlyLabel, used = value, resetsAt = reset)
    }

internal fun copilotDailyValues(report: JSONObject, date: LocalDate): Map<String, Double>? {
    // Do not accidentally repeat a whole month's totals on every day.
    val period = report.optJSONObject("timePeriod") ?: return null
    if (period.optInt("year") != date.year || period.optInt("month") != date.monthValue ||
        period.optInt("day") != date.dayOfMonth
    ) return null
    val counters = copilotCounters(report)
    // Don't cache unrecognized rows as a successfully imported empty day.
    if (counters.isEmpty() && report.getJSONArray("usageItems").length() > 0) return null
    return counters.mapKeys { it.key.window.burnKey }
}

internal fun copilotDailyModels(report: JSONObject, date: LocalDate): Map<String, Double>? {
    val period = report.optJSONObject("timePeriod") ?: return null
    if (period.optInt("year") != date.year || period.optInt("month") != date.monthValue ||
        period.optInt("day") != date.dayOfMonth
    ) return null
    val usage = report.getJSONArray("usageItems")
    val totals = mutableMapOf<String, Double>()
    for (index in 0 until usage.length()) {
        val row = usage.getJSONObject(index)
        val product = row.optString("product").trim().lowercase().removePrefix("github ")
        if (!product.startsWith("copilot") && !row.optString("sku").trim().startsWith("Copilot ", ignoreCase = true)) continue
        val unit = row.optString("unitType").lowercase().replace(creditSeparators, "")
        if (unit !in creditUnits) continue
        val input = row.optDouble("tokenInput").takeIf { it.isFinite() && it >= 0 } ?: continue
        val output = row.optDouble("tokenOutput").takeIf { it.isFinite() && it >= 0 } ?: continue
        val tokens = input + output
        if (!tokens.isFinite()) return null
        val model = row.optString("model").trim().ifBlank { "Unknown" }.take(80)
        totals[model] = (totals[model] ?: 0.0) + tokens
    }
    return totals
}

private fun copilotCounters(report: JSONObject): Map<CopilotMetric, Double> {
    val usage = report.getJSONArray("usageItems")
    val copilot = (0 until usage.length()).map(usage::getJSONObject)
        .filter {
            val product = it.optString("product").trim().lowercase().removePrefix("github ")
            product.startsWith("copilot") || it.optString("sku").trim().startsWith("Copilot ", ignoreCase = true)
        }
    fun JSONObject.unitType() = optString("unitType").lowercase().replace(creditSeparators, "")
    val rows = copilot.filter { it.unitType() in creditUnits }
    if (rows.isEmpty()) {
        val requests = copilot.filter {
            it.unitType() in setOf("request", "requests", "premiumrequests") &&
                it.optString("sku").contains("premium", ignoreCase = true)
        }
        if (requests.isEmpty()) return emptyMap()
        val count = sum(requests, "grossQuantity") ?: return emptyMap()
        return mapOf(CopilotMetric.REQUESTS to count)
    }
    val input = sum(rows, "tokenInput")
    val output = sum(rows, "tokenOutput")
    return buildMap {
        sum(rows, "grossQuantity")?.let { put(CopilotMetric.CREDITS, it) }
        if (input != null && output != null && (input + output).isFinite()) put(CopilotMetric.TOKENS, input + output)
        sum(rows, "netQuantity")?.let { put(CopilotMetric.BILLED, it) }
        sum(rows, "discountQuantity")?.let { put(CopilotMetric.DISCOUNTED, it) }
    }
}

private val creditSeparators = Regex("[\\s_-]+")
private val creditUnits = setOf("aicredit", "aicredits", "credit", "credits", "aiunit", "aiunits")

private fun sum(rows: List<JSONObject>, key: String): Double? {
    val values = rows.map { it.optDouble(key).takeIf { value -> value.isFinite() && value >= 0 } }
    return if (values.all { it != null }) values.filterNotNull().sum().takeIf(Double::isFinite) else null
}
