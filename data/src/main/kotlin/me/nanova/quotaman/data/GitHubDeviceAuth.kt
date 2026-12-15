package me.nanova.quotaman.data

import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.BrowserConnectResult.Failure
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.Clock
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject

internal class StoredCredential(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Instant? = null,
    val accountId: String? = null,
    val sessionCookie: String? = null,
    val githubClientId: String? = null,
)

internal sealed interface DeviceAuthorization {
    data class Authorized(val credential: StoredCredential) : DeviceAuthorization
    data class Rejected(val reason: Failure) : DeviceAuthorization
}

internal interface DeviceAuth {
    suspend fun authorize(onApproval: (BrowserApproval) -> Unit): DeviceAuthorization
    suspend fun renew(credential: StoredCredential): DeviceAuthorization
}

// Public identifier for Quotaman’s GitHub App. Device flow needs no client secret.
private const val CLIENT_ID = "Iv23liy9NRvc49zGAXso"

internal class GitHubDeviceAuth(private val clock: Clock) : DeviceAuth {
    override suspend fun authorize(onApproval: (BrowserApproval) -> Unit): DeviceAuthorization = request {
        val code = post("/login/device/code")
        if (code.has("error")) return@request DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
        val deviceCode = code.getString("device_code")
        val userCode = code.getString("user_code")
        val expiresIn = code.getLong("expires_in").coerceIn(1, 900)
        var interval = code.optLong("interval", 5).coerceAtLeast(5)
        onApproval(BrowserApproval(userCode, "https://github.com/login/device", "GitHub"))

        withTimeoutOrNull(expiresIn * 1000) {
            var authorization: DeviceAuthorization? = null
            while (authorization == null) {
                val result = pollDeviceCode(interval.coerceAtMost(expiresIn)) {
                    post(
                        "/login/oauth/access_token",
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                        "device_code" to deviceCode,
                    )
                }
                when (result.optString("error")) {
                    "authorization_pending" -> Unit
                    "slow_down" -> interval = maxOf(interval + 5, result.optLong("interval", 0))
                    else -> authorization = parseToken(result)
                }
            }
            authorization
        } ?: DeviceAuthorization.Rejected(Failure.EXPIRED)
    }

    override suspend fun renew(credential: StoredCredential): DeviceAuthorization = request {
        // Build 25 allowed a custom GitHub App. Its refresh tokens belong to that app.
        val issuer = credential.githubClientId ?: CLIENT_ID
        val refreshToken = credential.refreshToken ?: return@request DeviceAuthorization.Rejected(Failure.EXPIRED)
        parseToken(post(
            "/login/oauth/access_token",
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            clientId = issuer,
        ), credential.accountId, issuer)
    }

    private fun parseToken(
        json: JSONObject,
        accountId: String? = null,
        clientId: String = CLIENT_ID,
    ): DeviceAuthorization = when (json.optString("error")) {
        "" -> DeviceAuthorization.Authorized(
            StoredCredential(
                accessToken = json.getString("access_token"),
                refreshToken = json.optString("refresh_token").takeIf { it.startsWith("ghr_") },
                accountId = accountId,
                githubClientId = clientId,
                expiresAt = json.optLong("expires_in").takeIf { it > 0 }?.let { clock.instant().plusSeconds(it) },
            )
        )
        "access_denied" -> DeviceAuthorization.Rejected(Failure.DECLINED)
        "expired_token", "token_expired", "bad_refresh_token" -> DeviceAuthorization.Rejected(Failure.EXPIRED)
        else -> DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
    }

    private suspend fun request(block: suspend () -> DeviceAuthorization): DeviceAuthorization =
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (_: IOException) {
                DeviceAuthorization.Rejected(Failure.NETWORK)
            } catch (_: JSONException) {
                DeviceAuthorization.Rejected(Failure.UNAVAILABLE)
            }
        }

    private fun post(path: String, vararg parameters: Pair<String, String>, clientId: String = CLIENT_ID): JSONObject {
        val fields = listOf("client_id" to clientId) + parameters
        val payload = fields.joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, "UTF-8")}"
        }.toByteArray(Charsets.UTF_8)
        val connection = URL("https://github.com$path").openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.requestMethod = "POST"
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            if (connection.responseCode !in 200..299) throw IOException("GitHub authorization request failed")
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }
}
