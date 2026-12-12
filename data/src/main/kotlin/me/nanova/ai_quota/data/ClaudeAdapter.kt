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

internal class ClaudeAdapter(private val clock: Clock) : ProviderAdapter {
    private val oauth = ClaudeOAuth(clock)
    override val browserOAuth: BrowserOAuthClient = oauth

    override val access = ProviderAccess(
        note = "Sign in with Claude in the app, or in the phone browser, to see the 5-hour and weekly limits.",
        url = "https://claude.ai/settings/usage",
        methods = listOf(
            ConnectionOption(
                ConnectionMethod.WEB_SESSION,
                "Claude opens inside the app. If the page is blocked, use the phone browser.",
            ),
            ConnectionOption(
                ConnectionMethod.BROWSER_OAUTH,
                "Claude opens in the phone browser and returns here after you approve.",
            ),
        ),
    )

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization? {
        if (credential.refreshToken == null) return null
        return oauth.renew(credential)
    }

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        if (credential.accessToken.isBlank()) return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
        try {
            val usage = get(USAGE, credential.accessToken)
            when (usage.status) {
                401 -> return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
                403, 404 -> return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                200 -> Unit
                else -> return@withContext FetchResult.Failed(
                    if (usage.status == 429 || usage.status >= 500) AccountStatus.REFRESH_FAILED else AccountStatus.METRICS_UNAVAILABLE
                )
            }
            val reading = readClaudeUsage(usage.json, clock.instant())
            if (reading.allowances.isEmpty()) FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
            else FetchResult.Success(reading)
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private companion object {
        const val USAGE = "https://api.anthropic.com/api/oauth/usage"
    }
}

private class ClaudeOAuth(private val clock: Clock) : BrowserOAuthClient {
    override val available: Boolean = true
    override val callbackPath: String = "/callback"
    override val browserInstructions: String =
        "Approve access in the phone’s browser. This app continues when Claude returns."

    override fun challenge(redirectUri: String): OAuthChallenge {
        val verifier = randomToken()
        val state = randomToken()
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val query = mapOf(
            "code" to "true",
            "client_id" to CLIENT_ID,
            "response_type" to "code",
            "redirect_uri" to redirectUri,
            "scope" to SCOPES,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "state" to state,
        ).entries.joinToString("&") { (name, value) ->
            "$name=${URLEncoder.encode(value, "UTF-8")}"
        }
        return OAuthChallenge(verifier, state, "$AUTHORIZE?$query", redirectUri)
    }

    override suspend fun exchange(
        verifier: String,
        state: String,
        callback: String,
        redirectUri: String,
    ): DeviceAuthorization = withContext(Dispatchers.IO) {
        val code = claudeAuthorizationCode(callback, state) ?: return@withContext DeviceAuthorization.Rejected(Failure.DECLINED)
        tokenRequest(
            JSONObject()
                .put("grant_type", "authorization_code")
                .put("client_id", CLIENT_ID)
                .put("code", code)
                .put("state", state)
                .put("redirect_uri", redirectUri)
                .put("code_verifier", verifier),
        )
    }

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization = withContext(Dispatchers.IO) {
        tokenRequest(
            JSONObject()
                .put("grant_type", "refresh_token")
                .put("client_id", CLIENT_ID)
                .put("refresh_token", credential.refreshToken.orEmpty()),
            credential,
        )
    }

    private fun tokenRequest(body: JSONObject, previous: StoredCredential? = null): DeviceAuthorization = try {
        val response = requestJson(TOKEN, OAUTH_HEADERS, body.toString(), "application/json")
        if (response.status !in 200..299) {
            DeviceAuthorization.Rejected(
                when (response.status) {
                    400, 401 -> Failure.EXPIRED
                    429 -> Failure.NETWORK
                    else -> if (response.status >= 500) Failure.NETWORK else Failure.UNAVAILABLE
                },
            )
        } else {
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
        }
    } catch (_: IOException) {
        DeviceAuthorization.Rejected(Failure.NETWORK)
    } catch (_: JSONException) {
        DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private companion object {
        const val CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"
        const val AUTHORIZE = "https://claude.com/cai/oauth/authorize"
        const val TOKEN = "https://platform.claude.com/v1/oauth/token"
        const val SCOPES = "org:create_api_key user:profile user:inference user:sessions:claude_code user:mcp_servers user:file_upload"
        val OAUTH_HEADERS = mapOf(
            "anthropic-beta" to "oauth-2025-04-20",
            "User-Agent" to "claude-code/2.0.55",
        )
    }
}

private fun get(url: String, accessToken: String): Response = requestJson(
    url,
    mapOf(
        "Authorization" to "Bearer $accessToken",
        "anthropic-beta" to "oauth-2025-04-20",
        "User-Agent" to "claude-code/2.0.55",
        "Content-Type" to "application/json",
    ),
)
