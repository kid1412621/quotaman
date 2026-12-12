package me.nanova.ai_quota.data

import java.io.IOException
import java.net.URLEncoder
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.nanova.ai_quota.domain.AccountStatus
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.ConnectionOption
import me.nanova.ai_quota.domain.ProviderAccess
import me.nanova.ai_quota.domain.WebSignIn
import org.json.JSONException

internal class GeminiAdapter(private val clock: Clock) : ProviderAdapter {
    override val access = ProviderAccess(
        note = "Sign in to Gemini to see the 5-hour and weekly limits from gemini.google.com.",
        url = "https://gemini.google.com/usage",
        methods = listOf(
            ConnectionOption(
                ConnectionMethod.WEB_SESSION,
                "Sign in at Gemini. This phone keeps the session encrypted.",
            ),
        ),
        webSignIn = WebSignIn(
            startUrl = "https://gemini.google.com/usage",
            cookieUrl = "https://gemini.google.com/usage",
            finishHost = "gemini.google.com",
            requiredCookiePrefix = "__Secure-1PSID",
            acceptedCookiePrefixes = listOf(
                "__Secure-1PSID",
                "__Secure-3PSID",
                "SAPISID",
                "__Secure-1PAPISID",
                "__Secure-3PAPISID",
                "SID",
                "HSID",
                "SSID",
                "APISID",
            ),
        ),
    )

    override suspend fun fetch(credential: StoredCredential): FetchResult = withContext(Dispatchers.IO) {
        val cookie = credential.sessionCookie ?: return@withContext FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED)
        try {
            var denied = false
            for (prefix in accountPrefixes(credential.accountId)) {
                val response = requestSession(
                    usageUrl(prefix),
                    cookie,
                    "https://gemini.google.com",
                    "https://gemini.google.com$prefix/usage",
                )
                val location = response.header("Location").joinToString(" ")
                if (response.status in 300..399 && location.contains("google.com/sorry")) {
                    return@withContext FetchResult.Failed(AccountStatus.REFRESH_FAILED)
                }
                val failure = sessionFailure(response)
                if (failure == AccountStatus.SIGN_IN_EXPIRED) {
                    denied = true
                    continue
                }
                if (failure != null) return@withContext FetchResult.Failed(failure)
                when (val read = readGeminiUsage(response.text, clock.instant())) {
                    GeminiRead.Denied -> denied = true
                    GeminiRead.Unreadable -> return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                    is GeminiRead.Ready -> {
                        if (read.reading.allowances.isEmpty()) {
                            return@withContext FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
                        }
                        return@withContext FetchResult.Success(read.reading)
                    }
                }
            }
            FetchResult.Failed(if (denied) AccountStatus.SIGN_IN_EXPIRED else AccountStatus.METRICS_UNAVAILABLE)
        } catch (_: IOException) {
            FetchResult.Failed(AccountStatus.REFRESH_FAILED)
        } catch (_: JSONException) {
            FetchResult.Failed(AccountStatus.METRICS_UNAVAILABLE)
        }
    }

    private fun usageUrl(prefix: String): String {
        val variables = """{"g1Request":{"entrypoints":["GEMINI_USAGE_SETTINGS_UPGRADE_BANNER"]},"workspaceRequest":{"recommendationsForSurfaceRequests":[]},"includeUsageLimits":true}"""
        return "https://gemini.google.com$prefix/_/BardChatUi/graphql/schemas/GEMINI_WEB_GRAPHQL/executeQuery" +
            "?query_signature=${URLEncoder.encode(QUERY_SIGNATURE, "UTF-8")}" +
            "&variables=${URLEncoder.encode(variables, "UTF-8")}"
    }

    private fun accountPrefixes(accountId: String?): List<String> {
        val index = accountId?.toIntOrNull() ?: return ACCOUNT_PREFIXES
        return listOf(if (index == 0) "" else "/u/$index")
    }

    private companion object {
        const val QUERY_SIGNATURE = "2/5lDNmBrHIZkSoin7wYb4bP/STTnKMgWgTsrorauoKeg="
        val ACCOUNT_PREFIXES = listOf("", "/u/1", "/u/2", "/u/3")
    }
}
