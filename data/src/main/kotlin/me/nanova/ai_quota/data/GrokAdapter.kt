package me.nanova.ai_quota.data

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.Allowance
import me.nanova.ai_quota.domain.BrowserApproval
import me.nanova.ai_quota.domain.BrowserConnectResult.Failure
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.ConnectionOption
import me.nanova.ai_quota.domain.ProviderAccess
import me.nanova.ai_quota.domain.Reading
import org.json.JSONException
import org.json.JSONObject

internal class GrokAdapter(private val clock: Clock) : ProviderAdapter {
    override val deviceAuth: DeviceAuth = GrokDeviceAuth(clock)

    override val access = ProviderAccess(
        note = "Connect your Grok account to see included usage and the next reset.",
        url = "https://grok.com/?_s=usage",
        linkLabel = "Open Grok usage",
        methods = listOf(
            ConnectionOption(ConnectionMethod.DEVICE_CODE, "Approve access with your Grok account.", experimental = true),
        ),
    )

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        try {
            val headers = buildMap {
                put("Authorization", "Bearer ${credential.accessToken}")
                put("X-XAI-Token-Auth", "xai-grok-cli")
                credential.accountId?.let { put("x-userid", it) }
            }
            val response = requestJson("$PROXY_URL/billing?format=credits", headers)
            when (response.status) {
                200 -> {
                    val reading = readGrokUsage(response.json, clock.instant())
                        ?: return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                    val plan = fetchSubscriptionPlan(headers) ?: reading.subscriptionPlan
                    FetchResult.Success(reading.copy(subscriptionPlan = plan))
                }
                401 -> FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
                403, 404 -> FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                else -> FetchResult.Failed(AccountStatus.REFRESH_FAILED)
            }
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun fetchSubscriptionPlan(headers: Map<String, String>): String? = try {
        val settings = requestJson("$PROXY_URL/settings", headers)
        if (settings.status == 200) {
            val body = settings.json
            body.string("subscription_tier_display") ?: body.string("subscription_tier")
        } else {
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private companion object {
        const val PROXY_URL = "https://cli-chat-proxy.grok.com/v1"
    }
}

private class GrokDeviceAuth(private val clock: Clock) : DeviceAuth {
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
                delay(interval * 1000)
                val poll = post(
                    "/oauth2/token",
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to deviceCode,
                )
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
        val response = post(
            "/oauth2/token",
            "grant_type" to "refresh_token",
            "refresh_token" to requireNotNull(credential.refreshToken),
        )
        parseToken(response, credential)
    }

    private fun parseToken(response: Response, previous: StoredCredential? = null): DeviceAuthorization {
        if (response.status !in 200..299) return reject(response)
        val json = response.json
        val accessToken = json.string("access_token")?.takeIf { it.all { char -> char in '!'..'~' } }
            ?: return DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        val claims = tokenClaims(accessToken)
        val accountId = when (claims?.string("principal_type")) {
            "Team", "Organization" -> claims.string("principal_id")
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

internal fun readGrokUsage(body: JSONObject, fetchedAt: Instant): Reading? {
    val config = body.optJSONObject("config") ?: return null
    val period = config.optJSONObject("currentPeriod")
    val reportedPercent = config.optDouble("creditUsagePercent").takeIf { it.isFinite() && it >= 0 }
    val usedPercent = reportedPercent ?: run {
        val capacity = config.cents("monthlyLimit")?.takeIf { it > 0 } ?: return null
        val used = config.cents("used") ?: return null
        100.0 * used / capacity
    }
    val label = when (period?.string("type")) {
        "USAGE_PERIOD_TYPE_WEEKLY" -> "Weekly limit"
        "USAGE_PERIOD_TYPE_MONTHLY" -> "Monthly limit"
        else -> if (reportedPercent == null) "Monthly limit" else "Included usage"
    }
    val reset = parseReset(period?.string("end")) ?: parseReset(config.string("billingPeriodEnd"))
    val quota = Allowance("build", label, "%", remainingPercent = (100.0 - usedPercent).coerceAtLeast(0.0), resetsAt = reset)
    return Reading(listOf(quota), fetchedAt, subscriptionPlan = body.string("subscription_tier"))
}

private fun JSONObject.cents(key: String): Long? {
    val amount = optJSONObject(key) ?: return null
    // Protobuf JSON omits a zero-valued field from a present amount object.
    if (!amount.has("val")) return 0
    return amount.optString("val").toLongOrNull()?.takeUnless { it == Long.MIN_VALUE }?.let(::abs)
}

private fun parseReset(value: String?): Instant? = try {
    value?.let { OffsetDateTime.parse(it).toInstant() }
} catch (_: DateTimeParseException) {
    null
}
