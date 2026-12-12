package me.nanova.ai_quota.data

import android.util.Base64
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.Allowance
import me.nanova.ai_quota.domain.BrowserApproval
import me.nanova.ai_quota.domain.BrowserConnectResult.Failure
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.ConnectionOption
import me.nanova.ai_quota.domain.ProviderAccess
import me.nanova.ai_quota.domain.Reading
import me.nanova.ai_quota.domain.SESSION_USER_AGENT
import me.nanova.ai_quota.domain.WebSignIn
import me.nanova.ai_quota.domain.acceptsCookie
import java.io.IOException
import java.net.URLEncoder
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject

internal class CodexAdapter(private val clock: Clock) : ProviderAdapter {
    override val deviceAuth: DeviceAuth = CodexDeviceAuth(clock)

    override val access = ProviderAccess(
        note = "Sign in with ChatGPT to see Codex quota.",
        url = "https://chatgpt.com/settings/usage?tab=overview",
        methods = listOf(
            ConnectionOption(
                ConnectionMethod.WEB_SESSION,
                "Sign in at ChatGPT. This phone keeps the session encrypted.",
            ),
            ConnectionOption(
                ConnectionMethod.DEVICE_CODE,
                "Enable device-code sign-in in your ChatGPT security settings.",
            ),
        ),
        webSignIn = WebSignIn(
            startUrl = "https://chatgpt.com/",
            cookieUrl = "https://chatgpt.com/",
            finishHost = "chatgpt.com",
            requiredCookiePrefix = "__Secure-next-auth.session-token",
            acceptedCookiePrefixes = listOf("__Secure-next-auth.session-token", "cf_clearance"),
        ),
    )

    override suspend fun fetch(credential: StoredCredential): FetchResult {
        val cookie = credential.sessionCookie
        return if (cookie == null) fetchUsage(credential) else fetchSession(credential, cookie)
    }

    private suspend fun fetchSession(credential: StoredCredential, cookie: String): FetchResult = withContext(Dispatchers.IO) {
        try {
            val session = request(
                "https://chatgpt.com/api/auth/session",
                credential = null,
                cookie = cookie,
                userAgent = SESSION_USER_AGENT,
            )
            sessionFailure(session)?.let { return@withContext FetchResult.Failed(it) }
            val accessToken = session.json.optString("accessToken").takeIf { it.isNotBlank() }
                ?: return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
            val accept = access.webSignIn?.let { signIn -> { name: String -> signIn.acceptsCookie(name) } } ?: { true }
            val refreshed = mergeSessionCookies(cookie, session.header("Set-Cookie"), accept)
            val bearer = StoredCredential(
                accessToken = accessToken,
                accountId = chatgptAccountId(accessToken) ?: credential.accountId,
                sessionCookie = refreshed,
            )
            when (val usage = fetchUsage(bearer, cookie = refreshed)) {
                is FetchResult.Failed -> usage
                is FetchResult.Success -> FetchResult.Success(
                    usage.reading,
                    bearer.takeIf { refreshed != cookie || bearer.accountId != credential.accountId },
                )
            }
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private suspend fun fetchUsage(credential: StoredCredential, cookie: String? = null): FetchResult = withContext(Dispatchers.IO) {
        try {
            val response = request(
                "https://chatgpt.com/backend-api/wham/usage",
                credential = credential,
                cookie = cookie,
                userAgent = if (cookie == null) null else SESSION_USER_AGENT,
            )
            when (response.status) {
                200 -> {
                    val reading = readCodexUsage(response.json, clock.instant())
                    if (reading.allowances.isEmpty()) FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                    else FetchResult.Success(reading)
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
}

private class CodexDeviceAuth(private val clock: Clock) : DeviceAuth {
    override suspend fun authorize(onApproval: (BrowserApproval) -> Unit): DeviceAuthorization = authRequest {
        val initial = postDevice("usercode", JSONObject().put("client_id", CLIENT_ID))
        if (initial.status !in 200..299) return@authRequest initial.rejection()
        val response = initial.json
        val userCode = response.optString("user_code").ifEmpty { response.getString("usercode") }
        val deviceId = response.getString("device_auth_id")
        val interval = response.optLong("interval", 5).coerceIn(1, APPROVAL_SECONDS)
        onApproval(BrowserApproval(userCode, "$ISSUER/codex/device", "ChatGPT"))

        val approval = withTimeoutOrNull(APPROVAL_SECONDS * 1000) {
            val poll = JSONObject().put("device_auth_id", deviceId).put("user_code", userCode)
            var result: Response
            do {
                delay(interval * 1000)
                result = postDevice("token", poll)
            } while (result.status == 403 || result.status == 404)
            result
        } ?: return@authRequest DeviceAuthorization.Rejected(Failure.EXPIRED)
        if (approval.status !in 200..299) return@authRequest approval.rejection()
        val code = approval.json
        val fields = mapOf(
            "grant_type" to "authorization_code",
            "client_id" to CLIENT_ID,
            "code" to code.getString("authorization_code"),
            "code_verifier" to code.getString("code_verifier"),
            "redirect_uri" to "$ISSUER/deviceauth/callback",
        )
        val form = fields.entries.joinToString("&") { (name, value) ->
            "$name=${URLEncoder.encode(value, "UTF-8")}"
        }
        parseToken(request("$ISSUER/oauth/token", form, "application/x-www-form-urlencoded"))
    }

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization = authRequest {
        val json = JSONObject()
            .put("client_id", CLIENT_ID)
            .put("grant_type", "refresh_token")
            .put("refresh_token", credential.refreshToken)
        parseToken(request("$ISSUER/oauth/token", json.toString(), "application/json"), credential)
    }

    private fun parseToken(response: Response, previous: StoredCredential? = null): DeviceAuthorization {
        if (response.status !in 200..299) {
            return if (response.status == 400 || response.status == 401) DeviceAuthorization.Rejected(Failure.EXPIRED)
            else response.rejection()
        }
        val json = response.json
        val access = json.getString("access_token")
        val claims = tokenClaims(access)
        val account = accountId(claims) ?: accountId(tokenClaims(json.optString("id_token"))) ?: previous?.accountId
        val expires = json.optLong("expires_in").takeIf { it > 0 }?.let { clock.instant().plusSeconds(it) }
            ?: claims?.optLong("exp")?.takeIf { it in 1..MAX_EPOCH_SECONDS }?.let(Instant::ofEpochSecond)
        return DeviceAuthorization.Authorized(StoredCredential(
            accessToken = access,
            refreshToken = json.optString("refresh_token").ifEmpty { previous?.refreshToken },
            expiresAt = expires,
            accountId = account,
        ))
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

    private fun postDevice(endpoint: String, json: JSONObject): Response =
        request("$ISSUER/api/accounts/deviceauth/$endpoint", json.toString(), "application/json")

    private fun accountId(claims: JSONObject?): String? = claims?.optJSONObject("https://api.openai.com/auth")
        ?.optString("chatgpt_account_id")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }

    private fun tokenClaims(token: String): JSONObject? = runCatching {
        val body = token.split('.')[1]
        JSONObject(Base64.decode(body, Base64.URL_SAFE or Base64.NO_WRAP).toString(Charsets.UTF_8))
    }.getOrNull()

    private companion object {
        const val ISSUER = "https://auth.openai.com"
        // Public native client used by OpenAI's open-source Codex CLI device flow.
        const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val APPROVAL_SECONDS = 900L
    }
}

private const val MAX_EPOCH_SECONDS = 253402300799L

internal fun readCodexUsage(body: JSONObject, fetchedAt: Instant): Reading {
    val allowances = buildList {
        body.optJSONObject("rate_limit")?.let { addAll(windows(it, "codex", null)) }
        val extra = body.optJSONArray("additional_rate_limits")
        for (i in 0 until (extra?.length() ?: 0)) {
            val bucket = extra?.optJSONObject(i) ?: continue
            val name = bucket.optString("limit_name").takeIf(String::isNotBlank)
            val id = bucket.optString("metered_feature").ifBlank { "extra/${name ?: i}" }
            bucket.optJSONObject("rate_limit")?.let { addAll(windows(it, id, name ?: id)) }
        }
    }.distinctBy(Allowance::id)
    val subscription = when ((body.opt("plan_type") as? String)?.trim()?.lowercase()) {
        "free" -> "Free"
        "free_workspace" -> "Free Workspace"
        "go" -> "Go"
        "plus" -> "Plus"
        "pro" -> "Pro"
        "prolite" -> "Pro Lite"
        "promax" -> "Pro Max"
        "team" -> "Team"
        "business", "self_serve_business_usage_based" -> "Business"
        "self_serve_business_prolite" -> "Business Pro Lite"
        "enterprise", "ent26", "enterprise_cbp_automation", "enterprise_cbp_usage_based" -> "Enterprise"
        "education", "edu" -> "Edu"
        "edu_plus" -> "Edu Plus"
        "edu_pro" -> "Edu Pro"
        "k12" -> "K–12"
        else -> null
    }
    return Reading(allowances, fetchedAt, subscription)
}

private fun windows(bucket: JSONObject, id: String, group: String?): List<Allowance> =
    listOf("primary", "secondary").mapNotNull { slot ->
        val window = bucket.optJSONObject("${slot}_window") ?: return@mapNotNull null
        val usage = window.optDouble("used_percent").takeIf { it.isFinite() && it >= 0 } ?: return@mapNotNull null
        val duration = window.optLong("limit_window_seconds")
        val label = when {
            duration == 604800L -> "Weekly limit"
            duration >= 86400L && duration % 86400 == 0L -> "${duration / 86400}-day window"
            duration >= 3600L && duration % 3600 == 0L -> "${duration / 3600}-hour window"
            duration >= 60L && duration % 60 == 0L -> "${duration / 60}-minute window"
            slot == "primary" -> "Primary limit"
            else -> "Secondary limit"
        }
        Allowance(
            id = "$id/$slot",
            label = if (group == null) label else "$group · ${label.lowercase()}",
            unit = "%",
            remainingPercent = (100.0 - usage).coerceAtLeast(0.0),
            resetsAt = window.optLong("reset_at").takeIf { it in 1..MAX_EPOCH_SECONDS }?.let(Instant::ofEpochSecond),
        )
    }

private fun Response.rejection(): DeviceAuthorization.Rejected = DeviceAuthorization.Rejected(
    if (status == 429 || status >= 500) Failure.NETWORK else Failure.UNAVAILABLE
)

private fun chatgptAccountId(token: String): String? = runCatching {
    val body = token.split('.')[1]
    val claims = JSONObject(Base64.decode(body, Base64.URL_SAFE or Base64.NO_WRAP).toString(Charsets.UTF_8))
    claims.optJSONObject("https://api.openai.com/auth")?.optString("chatgpt_account_id")
        ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }
}.getOrNull()

private fun request(
    url: String,
    payload: String? = null,
    type: String? = null,
    credential: StoredCredential? = null,
    cookie: String? = null,
    userAgent: String? = null,
): Response {
    val headers = buildMap {
        if (credential != null) {
            put("Authorization", "Bearer ${credential.accessToken}")
            credential.accountId?.let { put("ChatGPT-Account-ID", it) }
        }
        if (cookie != null) put("Cookie", cookie)
        if (userAgent != null) put("User-Agent", userAgent)
    }
    return requestJson(url, headers, payload, type)
}
