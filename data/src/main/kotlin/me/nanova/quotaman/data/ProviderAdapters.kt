package me.nanova.quotaman.data

import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.ConnectionOption
import me.nanova.quotaman.domain.CredentialPrompt
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.UsageKind
import java.io.IOException
import java.net.URL
import java.time.Clock
import java.time.YearMonth
import java.time.ZoneOffset
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal sealed interface FetchResult {
    data class Success(val reading: Reading, val credential: StoredCredential? = null) : FetchResult
    data class Failed(val status: AccountStatus) : FetchResult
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
    githubClientId: String,
    antigravityClientId: String,
    antigravityClientSecret: String,
): Map<Provider, ProviderAdapter> = mapOf(
    Provider.CODEX to CodexAdapter(clock),
    Provider.CLAUDE to ClaudeAdapter(clock),
    Provider.GEMINI to GeminiAdapter(clock),
    Provider.ANTIGRAVITY to AntigravityAdapter(clock, antigravityClientId, antigravityClientSecret),
    Provider.COPILOT to CopilotAdapter(clock, githubClientId),
    Provider.GROK to GrokAdapter(clock),
)

private class UnavailableAdapter(note: String, url: String, linkLabel: String = "Open usage page") : ProviderAdapter {
    override val access = ProviderAccess(note, url, linkLabel = linkLabel)
    override suspend fun fetch(credential: StoredCredential) = FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
}

private class CopilotAdapter(private val clock: Clock, clientId: String) : ProviderAdapter {
    override val deviceAuth = clientId.takeIf(String::isNotBlank)?.let { GitHubDeviceAuth(it, clock) }

    override val access = ProviderAccess(
        note = "For personally billed Copilot plans. See monthly credits and input plus output tokens when reported. Check GitHub for your remaining included credits.",
        url = "https://github.com/settings/billing",
        methods = buildList {
            if (deviceAuth != null) {
                add(ConnectionOption(ConnectionMethod.DEVICE_CODE, "Approve access with your GitHub account."))
            }
            add(ConnectionOption(ConnectionMethod.PERSONAL_ACCESS_TOKEN, "Use a fine-grained token with Plan: read access."))
        },
        credential = CredentialPrompt(
            label = "GitHub token",
            instructions = "Create a fine-grained GitHub personal access token with read access to Plan and paste it below.",
            setupLabel = "Create a token on GitHub",
            setupUrl = "https://github.com/settings/personal-access-tokens/new",
        ),
    )

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        try {
            val login = get("/user", credential.accessToken).getString("login")
            if (!login.matches(Regex("[A-Za-z0-9-]{1,39}"))) {
                return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
            }
            val month = YearMonth.now(clock.withZone(ZoneOffset.UTC))
            // GitHub resets individual included credits at the start of each UTC calendar month.
            val reset = month.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC)
            val report = get(
                "/users/$login/settings/billing/ai_credit/usage?year=${month.year}&month=${month.monthValue}",
                credential.accessToken,
            )
            val allowances = copilotAllowances(report, reset)
            if (allowances.isEmpty()) FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
            else FetchResult.Success(Reading(allowances, clock.instant()))
        } catch (error: HttpFailure) {
            FetchResult.Failed(
                when (error.code) {
                    401 -> AccountStatus.SIGN_IN_EXPIRED
                    403, 404 -> AccountStatus.METRICS_UNAVAILABLE
                    else -> AccountStatus.REFRESH_FAILED
                }
            )
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun get(path: String, token: String): JSONObject {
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

    private class HttpFailure(val code: Int) : IOException()
}

internal fun copilotAllowances(report: JSONObject, reset: java.time.Instant): List<Allowance> {
    val usage = report.getJSONArray("usageItems")
    val rows = (0 until usage.length()).map(usage::getJSONObject)
        .filter {
            it.optString("product").startsWith("Copilot", ignoreCase = true) &&
                it.optString("unitType").lowercase() in setOf("ai-credits", "credits")
        }
    if (rows.isEmpty()) {
        return emptyList()
    }
    val input = sum(rows, "tokenInput")
    val output = sum(rows, "tokenOutput")
    return listOfNotNull(
        sum(rows, "grossQuantity")?.let {
            Allowance(
                "total", "AI credits reported this month", "AI credits",
                used = it, resetsAt = reset, kind = UsageKind.TOTAL,
            )
        },
        if (input != null && output != null) {
            Allowance("tokens", "Input + output this month", "tokens", used = input + output, resetsAt = reset, kind = UsageKind.TOTAL)
        } else null,
        sum(rows, "netQuantity")?.let {
            Allowance("billed", "Billed AI credits", "AI credits", used = it, resetsAt = reset, kind = UsageKind.ADDITIONAL)
        },
        sum(rows, "discountQuantity")?.let {
            Allowance("discounted", "Discounted AI credits", "AI credits", used = it, resetsAt = reset, kind = UsageKind.DISCOUNTED)
        },
    )
}

private fun sum(rows: List<JSONObject>, key: String): Double? {
    val values = rows.map { it.optDouble(key).takeIf { value -> value.isFinite() && value >= 0 } }
    return if (values.all { it != null }) values.filterNotNull().sum() else null
}
