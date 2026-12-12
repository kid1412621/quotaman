package me.nanova.ai_quota.data

import android.util.Base64
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.BrowserConnectResult.Failure
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.ConnectionOption
import me.nanova.ai_quota.domain.ProviderAccess
import org.json.JSONException
import org.json.JSONObject

internal class AntigravityAdapter(
    private val clock: Clock,
    clientId: String,
    clientSecret: String,
) : ProviderAdapter {
    private val oauth = AntigravityOAuth(clock, clientId, clientSecret)
    override val browserOAuth: BrowserOAuthClient = oauth

    override val access = ProviderAccess(
        note = if (oauth.available) {
            "Sign in with Google in the app, or in the phone browser, to see Antigravity model-group quotas."
        } else {
            "Add the Antigravity OAuth client to this build, then sign in with Google."
        },
        url = "https://antigravity.google",
        linkLabel = "Open Antigravity",
        methods = if (oauth.available) {
            listOf(
                ConnectionOption(
                    ConnectionMethod.WEB_SESSION,
                    "Google opens inside the app. If Google blocks the page, use the phone browser.",
                ),
                ConnectionOption(
                    ConnectionMethod.BROWSER_OAUTH,
                    "Google opens in the phone browser and returns here after you approve.",
                ),
            )
        } else {
            emptyList()
        },
    )

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization? {
        if (!oauth.available || credential.refreshToken == null) return null
        return oauth.renew(credential)
    }

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        if (credential.accessToken.isBlank()) return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
        try {
            val account = post(
                "/v1internal:loadCodeAssist",
                credential.accessToken,
                JSONObject().put("metadata", JSONObject()
                    .put("ideType", "ANTIGRAVITY")
                    .put("platform", "PLATFORM_UNSPECIFIED")
                    .put("pluginType", "GEMINI")),
            )
            when (account.status) {
                401 -> return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
                403 -> return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                200 -> Unit
                else -> return@withContext FetchResult.Failed(
                    if (account.status == 429 || account.status >= 500) AccountStatus.REFRESH_FAILED else AccountStatus.METRICS_UNAVAILABLE
                )
            }
            val project = account.json.optString("cloudaicompanionProject").trim()
            if (project.isEmpty()) return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
            val summary = post(
                "/v1internal:retrieveUserQuotaSummary",
                credential.accessToken,
                JSONObject().put("project", project),
            )
            when (summary.status) {
                401 -> return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
                403 -> return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                200 -> Unit
                else -> return@withContext FetchResult.Failed(
                    if (summary.status == 429 || summary.status >= 500) AccountStatus.REFRESH_FAILED else AccountStatus.METRICS_UNAVAILABLE
                )
            }
            val reading = readAntigravityQuota(summary.json, clock.instant(), antigravityPlan(account.json))
            if (reading.allowances.isEmpty()) return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
            val updated = if (credential.accountId == project) null
            else StoredCredential(
                accessToken = credential.accessToken,
                refreshToken = credential.refreshToken,
                expiresAt = credential.expiresAt,
                accountId = project,
            )
            FetchResult.Success(reading, updated)
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun post(path: String, accessToken: String, body: JSONObject): Response = requestJson(
        "$CLOUD_CODE$path",
        mapOf(
            "Authorization" to "Bearer $accessToken",
            "User-Agent" to CLI_AGENT,
        ),
        body.toString(),
        "application/json",
    )

    private companion object {
        const val CLOUD_CODE = "https://daily-cloudcode-pa.googleapis.com"
        // loadCodeAssist ignores clients that do not identify as the Antigravity CLI.
        const val CLI_AGENT = "antigravity/cli/1.5.14 (ai-quota-monitor; os_type=android; arch=arm64; auth_method=consumer)"
    }
}

private class AntigravityOAuth(
    private val clock: Clock,
    private val clientId: String,
    private val clientSecret: String,
) : BrowserOAuthClient {
    override val available: Boolean =
        clientId.matches(CLIENT_ID) && clientSecret.matches(CLIENT_SECRET)

    override val browserInstructions: String =
        "Approve access in the phone’s browser. This app continues when Google returns."

    override fun challenge(redirectUri: String): OAuthChallenge {
        val verifier = randomToken()
        val state = randomToken()
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val query = mapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "scope" to SCOPES,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "access_type" to "offline",
            "prompt" to "consent",
            "state" to state,
        ).entries.joinToString("&") { (name, value) ->
            "$name=${URLEncoder.encode(value, "UTF-8")}"
        }
        return OAuthChallenge(verifier, state, "https://accounts.google.com/o/oauth2/auth?$query", redirectUri)
    }

    override suspend fun exchange(
        verifier: String,
        state: String,
        callback: String,
        redirectUri: String,
    ): DeviceAuthorization = withContext(Dispatchers.IO) {
            if (!available) return@withContext DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
            val code = authorizationCode(callback, state) ?: return@withContext DeviceAuthorization.Rejected(Failure.DECLINED)
            tokenRequest(
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to clientId,
                    "client_secret" to clientSecret,
                    "code" to code,
                    "code_verifier" to verifier,
                    "redirect_uri" to redirectUri,
                ),
            )
        }

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization = withContext(Dispatchers.IO) {
        if (!available) return@withContext DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        tokenRequest(
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to clientId,
                "client_secret" to clientSecret,
                "refresh_token" to credential.refreshToken.orEmpty(),
            ),
            credential,
        )
    }

    private fun tokenRequest(fields: Map<String, String>, previous: StoredCredential? = null): DeviceAuthorization {
        val form = fields.entries.joinToString("&") { (name, value) ->
            "$name=${URLEncoder.encode(value, "UTF-8")}"
        }
        return try {
            val response = requestJson(
                TOKEN,
                emptyMap(),
                form,
                "application/x-www-form-urlencoded",
            )
            if (response.status !in 200..299) {
                return if (response.status == 400 || response.status == 401) DeviceAuthorization.Rejected(Failure.EXPIRED)
                else DeviceAuthorization.Rejected(if (response.status == 429 || response.status >= 500) Failure.NETWORK else Failure.UNAVAILABLE)
            }
            val json = response.json
            val access = json.optString("access_token").takeIf { it.isNotBlank() }
                ?: return DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
            val expires = json.optLong("expires_in").takeIf { it > 0 }?.let { clock.instant().plusSeconds(it) }
            DeviceAuthorization.Authorized(StoredCredential(
                accessToken = access,
                refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() } ?: previous?.refreshToken,
                expiresAt = expires ?: previous?.expiresAt,
                accountId = previous?.accountId,
            ))
        } catch (_: IOException) {
            DeviceAuthorization.Rejected(Failure.NETWORK)
        } catch (_: JSONException) {
            DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private companion object {
        const val TOKEN = "https://oauth2.googleapis.com/token"
        const val SCOPES = "https://www.googleapis.com/auth/cloud-platform " +
            "https://www.googleapis.com/auth/userinfo.email " +
            "https://www.googleapis.com/auth/userinfo.profile " +
            "https://www.googleapis.com/auth/cclog " +
            "https://www.googleapis.com/auth/experimentsandconfigs " +
            "https://www.googleapis.com/auth/aicode " +
            "openid"
        val CLIENT_ID = Regex("[0-9]+-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com")
        val CLIENT_SECRET = Regex("GOCSPX-[A-Za-z0-9_-]{16,64}")
    }
}
