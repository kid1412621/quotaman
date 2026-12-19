package me.nanova.quotaman.data

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.BrowserConnectResult.Failure
import me.nanova.quotaman.domain.Reading
import org.json.JSONException
import org.json.JSONObject

// Mirrors @cursor/sdk browser login. The xAI device grant belongs to a different service.
private const val API = "https://api2.cursor.sh"
private const val DASHBOARD = "/aiserver.v1.DashboardService/"

internal class GrokBillingSession(val access: String, val refresh: String?)

internal class GrokDashboard(
    private val clock: Clock,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val getPoll: (String) -> Response = { url -> requestJson(url, emptyMap()) },
    private val post: (String, Map<String, String>, String) -> Response = { url, headers, body ->
        requestJson(url, headers, body, "application/json", readErrorBody = true)
    },
) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    private fun request(path: String, token: String? = null, body: JSONObject = JSONObject()): Response {
        val headers = buildMap {
            if (token != null) put("Authorization", "Bearer $token")
            if (path.startsWith(DASHBOARD)) {
                put("connect-protocol-version", "1")
                put("x-cursor-client-type", "cli")
            }
        }
        return post(API + path, headers, body.toString())
    }

    suspend fun browserSession(onApproval: (BrowserApproval) -> Unit, forBilling: Boolean): GrokBillingSession? {
        val uuid = UUID.randomUUID().toString()
        val verifier = encoder.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val challenge = encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val target = if (forBilling) "cli" else "sdk"
        val url = "https://cursor.com/loginDeepControl?challenge=$challenge&uuid=$uuid&mode=login&redirectTarget=$target"
        val body = JSONObject().put("uuid", uuid).put("verifier", verifier)
        onApproval(BrowserApproval(null, url, "Grok Build"))
        return withTimeoutOrNull(5 * 60_000L) {
            poll(forBilling) {
                if (forBilling) getPoll("$API/auth/poll?uuid=$uuid&verifier=$verifier")
                else request("/auth/poll", body = body)
            }
        }
    }

    suspend fun authorize(onApproval: (BrowserApproval) -> Unit): DeviceAuthorization {
        return try {
            val session = browserSession(onApproval, forBilling = false)
                ?: return DeviceAuthorization.Rejected(Failure.EXPIRED)
            val expiry = clock.instant().plus(Duration.ofDays(90))
            currentCoroutineContext().ensureActive()
            // Never retry key creation: a timed-out request may already have succeeded.
            val created = request(DASHBOARD + "CreateUserApiKey", session.access,
                JSONObject().put("name", "Quotaman").put("expiresAt", expiry.toEpochMilli().toString()))
            when (created.status) {
                200 -> DeviceAuthorization.Authorized(StoredCredential(
                    accessToken = "", expiresAt = expiry, grokDashboardKey = created.json.secret("apiKey"),
                ))
                401, 403 -> DeviceAuthorization.Rejected(Failure.DECLINED)
                429, in 500..599 -> DeviceAuthorization.Rejected(Failure.NETWORK)
                else -> DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
            }
        } catch (_: IOException) {
            DeviceAuthorization.Rejected(Failure.NETWORK)
        } catch (_: JSONException) {
            DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        }
    }

    private suspend fun poll(forBilling: Boolean, check: () -> Response): GrokBillingSession {
        var wait = 1000L
        var failures = 0
        while (true) {
            pause(wait)
            val result = try {
                check()
            } catch (_: IOException) {
                null
            }
            when {
                result?.status == 200 -> {
                    val json = result.json
                    return GrokBillingSession(json.secret("accessToken"),
                        if (forBilling && !json.isNull("refreshToken")) json.secret("refreshToken") else null)
                }
                result?.status == 202 || result?.status == 404 && (forBilling || result.text.trim() == "Not found") -> failures = 0
                result == null || result.status == 429 || result.status >= 500 ->
                    if (++failures >= 3) throw IOException("Grok sign-in unavailable")
                else -> throw JSONException("Unexpected Grok sign-in response")
            }
            wait = (wait * 6 / 5).coerceAtMost(10_000)
        }
    }

    private fun JSONObject.secret(name: String): String =
        (opt(name) as? String)?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' } }
            ?: throw JSONException("Missing credential")

    private fun exchange(key: String): Response = request("/auth/exchange_user_api_key", key)

    fun fetch(credential: StoredCredential): FetchResult {
        val key = requireNotNull(credential.grokDashboardKey)
        return try {
            val exchange = exchange(key)
            if (exchange.status != 200) return exchange.failure()
            val token = exchange.json.secret("accessToken")
            val response = request(DASHBOARD + "GetCurrentPeriodUsage", token)
            if (response.status != 200) return response.failure()
            val reading = dashboardReading(response.json, clock.instant())
                ?: return FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
            val subject = dashboardSubject(token)
            if (credential.accountId != null && credential.accountId != subject) {
                return FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
            }
            val updated = if (credential.accountId == null) StoredCredential(
                accessToken = "", expiresAt = credential.expiresAt, accountId = subject, grokDashboardKey = key,
            ) else null
            FetchResult.Success(reading, updated)
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun Response.failure() = FetchResult.Failed(when (status) {
        401 -> AccountStatus.SIGN_IN_EXPIRED
        429, in 500..599 -> AccountStatus.REFRESH_FAILED
        else -> AccountStatus.METRICS_UNAVAILABLE
    })

    // Rotate only the separate Cursor CLI grant. Never use the device or SDK grant here.
    fun renewBilling(session: GrokBillingSession): GrokBillingSession {
        val refresh = session.refresh ?: throw GrokBillingAuthRequired()
        val body = JSONObject().put("grant_type", "refresh_token")
            .put("client_id", "KbZUR41cY7W6zRSdpSUJ7I7mLYBKOCmB")
            .put("refresh_token", refresh)
        val response = request("/oauth/token", body = body)
        if (response.status in setOf(400, 401, 403)) throw GrokBillingAuthRequired()
        if (response.status != 200) throw IOException("Billing renewal unavailable")
        val json = response.json
        if (json.optBoolean("shouldLogout")) throw GrokBillingAuthRequired()
        val access = json.secret("access_token")
        if (dashboardSubject(access) != dashboardSubject(session.access)) throw GrokBillingAuthRequired()
        return GrokBillingSession(access, json.secret("refresh_token"))
    }

    // Only an exchanged Cursor key or an explicitly linked Cursor session can reach Billing V2.
    fun billingToken(credential: StoredCredential): String {
        credential.grokBillingSession?.let { return it.access }
        val key = credential.grokDashboardKey ?: throw GrokBillingAuthRequired()
        val exchange = exchange(key)
        if (exchange.status == 401 || exchange.status == 403) throw GrokBillingAuthRequired()
        if (exchange.status != 200) throw IOException("Billing authorization unavailable")
        val token = exchange.json.secret("accessToken")
        if (dashboardSubject(token) != credential.accountId) throw GrokBillingAuthRequired()
        return token
    }
}

private fun dashboardClaims(token: String): JSONObject {
    val payload = token.split('.', limit = 3).getOrNull(1) ?: throw JSONException("Missing account")
    val decoded = try {
        Base64.getUrlDecoder().decode(payload)
    } catch (_: IllegalArgumentException) {
        throw JSONException("Invalid account")
    }
    return JSONObject(decoded.toString(Charsets.UTF_8))
}

internal fun GrokBillingSession.needsRenewal(now: Instant): Boolean {
    val expiry = dashboardClaims(access).optLong("exp")
    return expiry > 0 && expiry <= now.epochSecond + 60
}

internal fun dashboardSubject(token: String): String {
    val subject = (dashboardClaims(token).opt("sub") as? String)
        ?.takeIf { it.isNotBlank() } ?: throw JSONException("Missing account")
    return "cursor:$subject"
}

internal fun dashboardReading(body: JSONObject, now: Instant): Reading? {
    val usage = body.optJSONObject("planUsage") ?: return null
    val end = body.optLong("billingCycleEnd").takeIf { it > 0 }?.let(Instant::ofEpochMilli)
    val windows = listOf(
        "totalPercentUsed" to "Overall",
        "autoPercentUsed" to "Cursor models",
        "apiPercentUsed" to "Other models",
    ).mapNotNull { (id, label) ->
        val used = usage.optDouble(id).takeIf { it.isFinite() && it >= 0 } ?: return@mapNotNull null
        Allowance(id, label, "%", remainingPercent = (100.0 - used).coerceAtLeast(0.0), resetsAt = end)
    }
    return windows.takeIf { it.isNotEmpty() }?.let { Reading(it, now) }
}
