package me.nanova.quotaman.data

import java.time.Clock
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.BrowserApproval
import me.nanova.quotaman.domain.BrowserConnectResult
import me.nanova.quotaman.domain.DeviceSignInProgress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceConnectionTest {
    private val code = Response(200, """{"user_code":"TEST","device_auth_id":"id","interval":"1"}""")
    private val approved = Response(200, """{"authorization_code":"abc","code_verifier":"xyz"}""")

    @Test fun approvalClosesPromptBeforeQuotaValidationWithoutBrowserCallback() = runBlocking {
        val progress = mutableListOf<DeviceSignInProgress>()
        var polls = 0
        val auth = CodexDeviceAuth(Clock.systemUTC()) { url, body, _ ->
            when {
                url.endsWith("/deviceauth/usercode") -> code
                url.endsWith("/deviceauth/token") -> {
                    assertEquals("id", JSONObject(body).getString("device_auth_id"))
                    assertEquals("TEST", JSONObject(body).getString("user_code"))
                    if (++polls == 1) Response(403, "") else approved
                }
                url.endsWith("/oauth/token") -> {
                    assertTrue(body.contains("code_verifier=xyz"))
                    assertTrue(body.contains("code=abc"))
                    Response(200, """{"access_token":"test-access","refresh_token":"test-refresh"}""")
                }
                else -> error("Unexpected endpoint")
            }
        }
        val result = auth.connectDevice({ progress.add(it) }) { credential ->
            assertEquals("test-access", credential.accessToken)
            assertEquals("test-refresh", credential.refreshToken)
            assertEquals("TEST", (progress.first() as BrowserApproval).code)
            assertEquals(DeviceSignInProgress.CheckingQuota, progress.last())
            AccountStatus.METRICS_UNAVAILABLE
        }
        assertEquals(BrowserConnectResult.Completed(AccountStatus.METRICS_UNAVAILABLE), result)
        assertEquals(2, polls)
    }

    @Test fun failedTokenExchangeNeverStartsQuotaCheck() = runBlocking {
        val responses = ArrayDeque(listOf(code, approved, Response(401, "")))
        val auth = CodexDeviceAuth(Clock.systemUTC()) { _, _, _ -> responses.removeFirst() }
        val progress = mutableListOf<DeviceSignInProgress>()
        val result = auth.connectDevice({ progress.add(it) }) { error("Unexpected credential") }
        assertEquals(BrowserConnectResult.Failure.EXPIRED, result)
        assertTrue(progress.single() is BrowserApproval)
    }
}
