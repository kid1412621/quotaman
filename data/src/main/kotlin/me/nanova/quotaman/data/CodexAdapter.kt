package me.nanova.quotaman.data

import android.util.Base64
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.BrowserConnectResult.Failure
import me.nanova.quotaman.domain.BurnHistory
import me.nanova.quotaman.domain.CodexModelHistory
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.ConnectionOption
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.TokenReportStatus
import me.nanova.quotaman.domain.SESSION_USER_AGENT
import me.nanova.quotaman.domain.WebSignIn
import me.nanova.quotaman.domain.acceptsCookie
import java.io.IOException
import java.net.URLEncoder
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject

internal class CodexAdapter(
    private val clock: Clock,
    private val http: (
        url: String,
        payload: String?,
        type: String?,
        credential: StoredCredential?,
        cookie: String?,
        userAgent: String?,
        revalidate: Boolean,
    ) -> Response = ::request,
) : ProviderAdapter {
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
            val session = http(
                "https://chatgpt.com/api/auth/session",
                null,
                null,
                null,
                cookie,
                SESSION_USER_AGENT,
                false,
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
            val rotated = refreshed != cookie || bearer.accountId != credential.accountId
            when (val usage = fetchUsage(bearer, cookie = refreshed)) {
                is FetchResult.Failed -> if (rotated && usage.status != AccountStatus.SIGN_IN_EXPIRED) {
                    usage.copy(credential = bearer)
                } else {
                    usage
                }
                is FetchResult.Success -> usage.copy(credential = bearer.takeIf { rotated })
            }
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private suspend fun fetchUsage(credential: StoredCredential, cookie: String? = null): FetchResult = withContext(Dispatchers.IO) {
        try {
            val response = http(
                "https://chatgpt.com/backend-api/wham/usage",
                null,
                null,
                credential,
                cookie,
                if (cookie == null) null else SESSION_USER_AGENT,
                false,
            )
            when (response.status) {
                200 -> {
                    val reading = readCodexUsage(response.json, clock.instant())
                    if (reading.allowances.isEmpty()) FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                    else {
                        val today = reading.fetchedAt.atZone(ZoneOffset.UTC).toLocalDate()
                        val range = "start_date=${today.minusDays(90)}&group_by=day"
                        // Breakdown includes end_date. Daily counts stop just before it.
                        val usage = async {
                            val path = "usage/daily-token-usage-breakdown?$range&end_date=$today&units=percent"
                            readCodexModels(report(path, credential, cookie), percentages = true)
                        }
                        val turns = async {
                            val path = "analytics/daily-workspace-usage-counts?$range&end_date=${today.plusDays(1)}&workspace_user=true"
                            readCodexModels(report(path, credential, cookie), percentages = false)
                        }
                        reading.withCodexProfile(report("profiles/me", credential, cookie))
                            .copy(codexModels = CodexModelHistory(usage.await(), turns.await()))
                    }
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

    // Each report is optional. A failed request must not interrupt quota refresh.
    private fun report(path: String, credential: StoredCredential, cookie: String?): Response? = try {
        http(
            "https://chatgpt.com/backend-api/wham/$path",
            null,
            null,
            credential,
            cookie,
            if (cookie == null) null else SESSION_USER_AGENT,
            true,
        )
    } catch (_: IOException) {
        null
    }
}

internal fun readCodexModels(response: Response?, percentages: Boolean): BurnHistory = buildMap {
    if (response?.status != 200) return@buildMap
    val json = try { response.json } catch (_: JSONException) { return@buildMap }
    if (json.optString("group_by") != "day") return@buildMap
    if (percentages && json.optString("units") != "percent") return@buildMap
    val days = json.optJSONArray("data") ?: return@buildMap
    for (index in 0 until days.length()) {
        val day = days.optJSONObject(index) ?: continue
        val date = try {
            LocalDate.parse(day.optString("date"))
        } catch (_: DateTimeParseException) {
            continue
        }
        val models = day.optJSONArray("models") ?: continue
        val totals = mutableMapOf<String, Double>()
        for (i in 0 until models.length()) {
            val row = models.optJSONObject(i) ?: continue
            val model = (row.opt("model") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val amount = row.optDouble(if (percentages) "credits" else "turns")
            if (!amount.isFinite() || amount < 0 || (!percentages && amount % 1.0 != 0.0)) continue
            // The same model can appear at multiple speeds.
            totals[model] = (totals[model] ?: 0.0) + amount
        }
        if (totals.values.any { it > 0 } && totals.values.sum().isFinite()) put(date, totals)
    }
}

internal fun Reading.withCodexProfile(response: Response?): FetchResult.Success {
    if (response?.status != 200) {
        return FetchResult.Success(copy(tokenReportStatus = TokenReportStatus.UNAVAILABLE))
    }
    val profile = try { response.json } catch (_: JSONException) { null }
    val stats = profile?.optJSONObject("stats")
    val tokens = profile?.let(::readCodexDailyTokens).orEmpty()
    val status = when {
        tokens.isNotEmpty() -> TokenReportStatus.RECEIVED
        stats != null && (stats.isNull("daily_usage_buckets") ||
            stats.optJSONArray("daily_usage_buckets")?.length() == 0) -> TokenReportStatus.EMPTY
        else -> TokenReportStatus.UNREADABLE
    }
    return FetchResult.Success(copy(tokenReportStatus = status), dailyTokens = tokens)
}

internal fun readCodexDailyTokens(profile: JSONObject): Map<LocalDate, Long> = buildMap {
    val buckets = profile.optJSONObject("stats")?.optJSONArray("daily_usage_buckets") ?: return@buildMap
    for (index in 0 until buckets.length()) {
        val bucket = buckets.optJSONObject(index) ?: continue
        val tokens = bucket.optString("tokens").trim().toLongOrNull()?.takeIf { it >= 0 } ?: continue
        val day = try {
            LocalDate.parse(bucket.optString("start_date").trim().substringBefore('T'))
        } catch (_: DateTimeParseException) {
            continue
        }
        put(day, tokens)
    }
}

internal class CodexDeviceAuth(
    private val clock: Clock,
    private val post: (String, String, String) -> Response = { url, body, type -> request(url, body, type) },
) : DeviceAuth {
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
                result = pollDeviceCode(interval) { postDevice("token", poll).failIfTransient() }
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
        parseToken(post("$ISSUER/oauth/token", form, "application/x-www-form-urlencoded"))
    }

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization = authRequest {
        val refreshToken = credential.refreshToken
            ?: return@authRequest DeviceAuthorization.Rejected(Failure.EXPIRED)
        val json = JSONObject()
            .put("client_id", CLIENT_ID)
            .put("grant_type", "refresh_token")
            .put("refresh_token", refreshToken)
        parseToken(post("$ISSUER/oauth/token", json.toString(), "application/json"), credential)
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
        post("$ISSUER/api/accounts/deviceauth/$endpoint", json.toString(), "application/json")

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
            windowSeconds = duration.takeIf { it > 0 },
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
    revalidate: Boolean = false,
): Response {
    val headers = buildMap {
        if (revalidate) put("Cache-Control", "no-cache")
        if (credential != null) {
            put("Authorization", "Bearer ${credential.accessToken}")
            credential.accountId?.let { put("ChatGPT-Account-ID", it) }
        }
        if (cookie != null) put("Cookie", cookie)
        if (userAgent != null) put("User-Agent", userAgent)
    }
    return requestJson(url, headers, payload, type)
}
