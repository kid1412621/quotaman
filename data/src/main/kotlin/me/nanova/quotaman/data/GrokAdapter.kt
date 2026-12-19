package me.nanova.quotaman.data

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.BillingPeriodUsage
import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.BrowserConnectResult.Failure
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.ConnectionOption
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.Reading
import org.json.JSONException
import org.json.JSONObject

internal class GrokAdapter(
    private val clock: Clock,
    private val get: (String, Map<String, String>) -> Response = { url, headers -> requestJson(url, headers) },
) : ProviderAdapter {
    override val deviceAuth: DeviceAuth = GrokDeviceAuth(clock)
    val dashboard = GrokDashboard(clock)

    override val access = ProviderAccess(
        note = "Connect your Grok account to see included usage and the next reset.",
        url = "https://grok.com/dashboard/usage",
        linkLabel = "Open Grok usage",
        methods = listOf(
            ConnectionOption(ConnectionMethod.DEVICE_CODE, "View xAI billing periods. Link Billing V2 in Burn for automatic daily tokens."),
            ConnectionOption(ConnectionMethod.GROK_DASHBOARD, "Experimental. Creates a 90-day user API key."),
        ),
    )

    // Compare the existing personal session to the billing sign-in locally.
    fun verifiedEmail(credential: StoredCredential): String? {
        if (credential.grokDashboardKey != null) return null
        val subject = credential.accountId ?: return null
        if (credential.personalGrokIds().isEmpty()) return null
        return try {
            val response = get(
                "https://auth.x.ai/oauth2/userinfo",
                mapOf("Authorization" to "Bearer ${credential.accessToken}"),
            )
            if (response.status != 200) return null
            val profile = response.json
            if (profile.string("sub") != subject || profile.opt("email_verified") != true) return null
            profile.string("email")
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        if (credential.grokDashboardKey != null) return@withContext dashboard.fetch(credential)
        try {
            val headers = buildMap {
                put("Authorization", "Bearer ${credential.accessToken}")
                put("X-XAI-Token-Auth", "xai-grok-cli")
                credential.accountId?.let { put("x-userid", it) }
            }
            val response = get("$PROXY_URL/billing?format=credits", headers)
            when (response.status) {
                200, 404 -> {
                    val now = clock.instant()
                    val credits = if (response.status == 200) readGrokUsage(response.json, now) else null
                    // Some accounts expose earlier billing cycles only in the original format.
                    // An optional history lookup must never turn a good quota refresh into a failure.
                    val fallback = if (credits?.billingHistory.orEmpty().none { it.observedOn == null }) {
                        optionalJson("billing", headers)?.let { readGrokUsage(it, now) }
                    } else null
                    val reading = credits?.copy(billingHistory = credits.billingHistory + fallback?.billingHistory
                        .orEmpty().filter { it.observedOn == null })
                        ?: fallback ?: return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                    val settings = optionalJson("settings", headers)
                    val plan = settings?.string("subscription_tier_display") ?: settings?.string("subscription_tier")
                        ?: reading.subscriptionPlan
                    FetchResult.Success(reading.copy(subscriptionPlan = plan))
                }
                401 -> FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
                403 -> FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                else -> FetchResult.Failed(AccountStatus.REFRESH_FAILED)
            }
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun optionalJson(path: String, headers: Map<String, String>): JSONObject? = try {
        get("$PROXY_URL/$path", headers).takeIf { it.status == 200 }?.json
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private companion object {
        const val PROXY_URL = "https://cli-chat-proxy.grok.com/v1"
    }
}

internal class GrokDeviceAuth(private val clock: Clock) : DeviceAuth {
    override suspend fun authorize(onApproval: (BrowserApproval) -> Unit): DeviceAuthorization = authRequest {
        val response = post("/oauth2/device/code", "scope" to SCOPE, "referrer" to "grok-build")
        if (response.status !in 200..299) return@authRequest reject(response)
        val json = response.json
        val code = json.string("user_code")?.takeIf { it.matches(Regex("[A-Za-z0-9-]+")) }
        val deviceCode = json.string("device_code")
        val url = json.string("verification_uri")?.takeIf(::isVerificationUrl)
        val expiresIn = json.optLong("expires_in").coerceAtMost(3600)
        if (code == null || deviceCode == null || url == null || expiresIn <= 0) {
            return@authRequest DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        }
        val approvalUrl = json.string("verification_uri_complete")?.takeIf(::isVerificationUrl) ?: url
        var interval = json.optLong("interval", 5).coerceIn(1, expiresIn)
        withTimeoutOrNull(expiresIn * 1000) {
            onApproval(BrowserApproval(code, approvalUrl, "xAI"))
            var authorization: DeviceAuthorization? = null
            while (authorization == null) {
                val poll = pollDeviceCode(interval) {
                    post(
                        "/oauth2/token",
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                        "device_code" to deviceCode,
                    ).failIfTransient()
                }
                when (poll.oauthError()) {
                    "authorization_pending" -> Unit
                    "slow_down" -> interval += 5
                    else -> authorization = parseToken(poll)
                }
            }
            authorization
        } ?: DeviceAuthorization.Rejected(Failure.EXPIRED)
    }

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization = authRequest {
        // Dashboard keys expire without an xAI refresh grant.
        val refreshToken = credential.refreshToken?.takeIf { credential.grokDashboardKey == null }
            ?: return@authRequest DeviceAuthorization.Rejected(Failure.EXPIRED)
        val response = post(
            "/oauth2/token",
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
        )
        parseToken(response, credential)
    }

    private fun parseToken(response: Response, previous: StoredCredential? = null): DeviceAuthorization {
        if (response.status !in 200..299) return reject(response)
        val json = response.json
        val accessToken = json.string("access_token")?.takeIf { it.all { char -> char in '!'..'~' } }
            ?: return DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        val claims = tokenClaims(accessToken)
        val accountId = when (claims?.principalType()) {
            "team", "organization" -> claims.principalId()
            else -> tokenClaims(json.string("id_token"))?.string("sub") ?: claims?.string("sub")
        } ?: previous?.accountId
        val expiresAt = json.optLong("expires_in").takeIf { it in 1..MAX_EPOCH_SECONDS }
            ?.let { clock.instant().plusSeconds(it) }
            ?: claims?.optLong("exp")?.takeIf { it in 1..MAX_EPOCH_SECONDS }?.let(Instant::ofEpochSecond)
        return DeviceAuthorization.Authorized(
            StoredCredential(
                accessToken = accessToken,
                refreshToken = json.string("refresh_token") ?: previous?.refreshToken,
                expiresAt = expiresAt,
                accountId = accountId?.takeIf { it.all { char -> char in '!'..'~' } },
                grokBillingSession = previous?.grokBillingSession?.takeIf { previous.accountId == accountId },
            )
        )
    }

    private fun reject(response: Response): DeviceAuthorization.Rejected {
        if (response.status == 429 || response.status >= 500) {
            return DeviceAuthorization.Rejected(Failure.NETWORK)
        }
        val failure = when (response.oauthError()) {
            "access_denied" -> Failure.DECLINED
            "expired_token", "invalid_grant" -> Failure.EXPIRED
            else -> Failure.UNAVAILABLE
        }
        return DeviceAuthorization.Rejected(failure)
    }

    private suspend fun authRequest(block: suspend () -> DeviceAuthorization): DeviceAuthorization =
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (_: IOException) {
                DeviceAuthorization.Rejected(Failure.NETWORK)
            } catch (_: JSONException) {
                DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
            }
        }

    private fun post(path: String, vararg parameters: Pair<String, String>): Response {
        val form = (listOf("client_id" to CLIENT_ID) + parameters).joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, "UTF-8")}"
        }
        return requestJson(
            "https://auth.x.ai$path",
            mapOf("x-grok-client-surface" to "ui"),
            form,
            "application/x-www-form-urlencoded",
            readErrorBody = true,
        )
    }

    private companion object {
        // Public native client used by the Grok Build CLI.
        const val CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
        const val SCOPE = "openid profile email offline_access grok-cli:access api:access"
        const val MAX_EPOCH_SECONDS = 253402300799L
    }
}

private fun Response.oauthError(): String? = try {
    if (status in 200..299) null else json.string("error")
} catch (_: JSONException) {
    null
}

private fun isVerificationUrl(value: String): Boolean {
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    return uri.scheme == "https" && uri.host in setOf("auth.x.ai", "accounts.x.ai") &&
        uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443)
}

private fun tokenClaims(token: String?): JSONObject? = runCatching {
    val body = token?.split('.', limit = 3)?.getOrNull(1) ?: return null
    JSONObject(Base64.getUrlDecoder().decode(body).toString(Charsets.UTF_8))
}.getOrNull()

private fun JSONObject.string(key: String): String? = (opt(key) as? String)?.takeIf(String::isNotBlank)

// Grok's OIDC client accepts both spellings of these claims.
private fun JSONObject.principalType() = (string("principal_type") ?: string("principalType"))?.trim()?.lowercase()
private fun JSONObject.principalId() = string("principal_id") ?: string("principalId")

// The device sign-in subject used for x-userid and a personal billing principal
// can differ. Do not treat a team member's subject as the team's billing ID.
internal fun StoredCredential.personalGrokIds(): Set<String> {
    if (grokDashboardKey != null) return emptySet()
    val claims = tokenClaims(accessToken)
    val type = claims?.principalType()
    if (type != null && type != "user") return emptySet()
    return listOfNotNull(
        accountId,
        claims?.string("sub"),
        if (type == "user") claims.principalId() else null,
    ).mapNotNull { it.grokIdOrNull() }.toSet()
}

internal fun readGrokUsage(body: JSONObject, fetchedAt: Instant): Reading? {
    val config = body.optJSONObject("config") ?: return null
    val history = config.optJSONArray("history")
    val today = fetchedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate()
    val periods = buildList {
        if (history != null) for (index in 0 until history.length()) {
            val row = history.optJSONObject(index)?.billingPeriod() ?: continue
            if (row.endExclusive > today.minusDays(90) && row.start <= today) add(row)
        }
        // Some subscriptions expose only zero-dollar legacy months for past usage.
        // Keep the latest measured credit percentage for each actual reset window.
        val current = config.optJSONObject("currentPeriod")
        val start = parseTimestamp(current?.string("start"))
        val end = parseTimestamp(current?.string("end"))
        val percent = config.optDouble("creditUsagePercent")
        if (start != null && end != null && end.toLocalDate() > start.toLocalDate() &&
            fetchedAt >= start.toInstant() && fetchedAt < end.toInstant() &&
            percent.isFinite() && percent >= 0
        ) {
            add(BillingPeriodUsage(start.toLocalDate(), end.toLocalDate(),
                creditUsagePercent = percent, observedOn = fetchedAt.atOffset(start.offset).toLocalDate()))
        }
    }
    val quota = config.grokAllowance()
    if (quota == null && periods.isEmpty()) return null
    return Reading(listOfNotNull(quota), fetchedAt, body.string("subscription_tier"), periods)
}

private fun JSONObject.grokAllowance(): Allowance? {
    val period = optJSONObject("currentPeriod")
    val reportedPercent = optDouble("creditUsagePercent").takeIf { it.isFinite() && it >= 0 }
    val usedPercent = reportedPercent ?: run {
        val capacity = cents("monthlyLimit")?.takeIf { it > 0 } ?: return null
        val used = cents("used") ?: return null
        100.0 * used / capacity
    }
    val label = when (period?.string("type")) {
        "USAGE_PERIOD_TYPE_WEEKLY" -> "Weekly limit"
        "USAGE_PERIOD_TYPE_MONTHLY" -> "Monthly limit"
        else -> if (reportedPercent == null) "Monthly limit" else "Included usage"
    }
    val reset = parseReset(period?.string("end")) ?: parseReset(string("billingPeriodEnd"))
    return Allowance("build", label, "%", remainingPercent = (100.0 - usedPercent).coerceAtLeast(0.0), resetsAt = reset)
}

private fun JSONObject.billingPeriod(): BillingPeriodUsage? {
    val period = optJSONObject("period")
    val from = parseTimestamp(period?.string("start"))
    val until = parseTimestamp(period?.string("end"))
    val (start, end) = if (from != null && until != null) {
        // Keep the provider's calendar dates even when the device is in a different zone.
        if (until <= from) return null
        from.toLocalDate() to until.toLocalDate()
    } else {
        val cycle = optJSONObject("billingCycle") ?: return null
        val year = cycle.optInt("year").takeIf { it in 1..9999 } ?: return null
        val month = cycle.optInt("month").takeIf { it in 1..12 } ?: return null
        val first = YearMonth.of(year, month).atDay(1)
        first to first.plusMonths(1)
    }
    if (end <= start) return null
    val included = cents("includedUsed")
    val onDemand = cents("onDemandUsed")
    val total = cents("totalUsed")
    val percent = optDouble("creditUsagePercent").takeIf { it.isFinite() && it >= 0 }
    if (included == null && onDemand == null && total == null && percent == null) return null
    return BillingPeriodUsage(start, end, included, onDemand, total, percent)
}

private fun JSONObject.cents(key: String): Long? {
    val amount = optJSONObject(key) ?: return null
    // Protobuf JSON omits a zero-valued field from a present amount object.
    if (!amount.has("val")) return 0
    return amount.optString("val").toLongOrNull()?.takeUnless { it == Long.MIN_VALUE }?.let(::abs)
}

private fun parseReset(value: String?): Instant? = parseTimestamp(value)?.toInstant()

private fun parseTimestamp(value: String?): OffsetDateTime? = try {
    value?.let { OffsetDateTime.parse(it) }
} catch (_: DateTimeParseException) {
    null
}
