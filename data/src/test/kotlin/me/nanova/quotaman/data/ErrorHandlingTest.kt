package me.nanova.quotaman.data

import android.content.SharedPreferences
import java.net.Socket
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.util.Base64
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.CodexModelHistory
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.BrowserCallback
import me.nanova.quotaman.domain.BrowserConnectResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorHandlingTest {
    @Test fun codexModelReportsSurviveReloadAndOlderAccountsStartEmpty() {
        val store = AccountStore(MemoryPreferences())
        val day = LocalDate.parse("2026-12-18")
        val history = CodexModelHistory(mapOf(day to mapOf("sol" to 1.23)), mapOf(day to mapOf("astra" to 13.0)))
        val account = Account(AccountStatus.CONNECTED, connectionMethod = ConnectionMethod.DEVICE_CODE, codexModels = history)
        assertTrue(store.writeAccount(Provider.CODEX, account))
        assertEquals(account, store.readAccount(Provider.CODEX))
        val legacy = store.decodeAccount(Provider.CODEX, """{"status":"CONNECTED"}""", true)
        assertEquals(CodexModelHistory(), legacy.codexModels)
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)

    @Test fun missingRefreshTokenExpiresWithoutANetworkCall() = runBlocking {
        val codex = CodexDeviceAuth(clock) { _, _, _ -> error("network") }
        val grok = GrokDeviceAuth(clock)
        val credential = StoredCredential("access", refreshToken = null, expiresAt = Instant.EPOCH)
        assertEquals(BrowserConnectResult.Failure.EXPIRED, (codex.renew(credential) as DeviceAuthorization.Rejected).reason)
        assertEquals(BrowserConnectResult.Failure.EXPIRED, (grok.renew(credential) as DeviceAuthorization.Rejected).reason)
    }

    @Test fun rotatedSessionCookieSurvivesAFailedUsageCall() = runBlocking {
        val adapter = sessionAdapter(usageStatus = 500)
        val result = adapter.fetch(sessionCredential()) as FetchResult.Failed
        assertEquals(AccountStatus.REFRESH_FAILED, result.status)
        assertEquals("__Secure-next-auth.session-token=rotated", result.credential?.sessionCookie)
    }

    @Test fun rejectedRotatedSessionCookieIsNotStored() = runBlocking {
        val adapter = sessionAdapter(usageStatus = 401)
        val result = adapter.fetch(sessionCredential()) as FetchResult.Failed
        assertEquals(AccountStatus.SIGN_IN_EXPIRED, result.status)
        assertNull(result.credential)
    }

    @Test fun sessionChallengesAreRetryableUntilTheyRedirectToSignIn() {
        val html = Response(200, "<html>challenge</html>")
        assertEquals(AccountStatus.REFRESH_FAILED, sessionFailure(html))
        val blocked = Response(403, "")
        assertEquals(AccountStatus.REFRESH_FAILED, sessionFailure(blocked))
        val sorry = Response(302, "", mapOf("Location" to listOf("https://www.google.com/sorry/index")))
        assertEquals(AccountStatus.REFRESH_FAILED, sessionFailure(sorry))
        val login = Response(302, "", mapOf("Location" to listOf("https://accounts.google.com/ServiceLogin")))
        assertEquals(AccountStatus.SIGN_IN_EXPIRED, sessionFailure(login))
        assertEquals(AccountStatus.SIGN_IN_EXPIRED, sessionFailure(Response(401, "")))
        assertNull(sessionFailure(Response(200, """{"ok":true}""")))
    }

    @Test fun githubAuthorizationClassifiesTransientAndAuthErrors() {
        val denied = githubAuthorizationJson(Response(400, """{"error":"access_denied"}"""))
        assertEquals("access_denied", denied.getString("error"))
        val html = githubAuthorizationJson(Response(400, "<html>"))
        assertEquals("http_400", html.getString("error"))
        val rateLimit = runCatching { githubAuthorizationJson(Response(429, "")) }.exceptionOrNull()
        assertTrue(rateLimit is TransientHttpException)
        assertEquals(429, (rateLimit as TransientHttpException).code)
        assertEquals("token", githubAuthorizationJson(Response(200, """{"access_token":"token"}""")).getString("access_token"))
        val leaked = githubAuthorizationJson(Response(400, """{"access_token":"stolen","refresh_token":"ghr_stolen"}"""))
        assertEquals("http_400", leaked.getString("error"))
        assertFalse(leaked.has("access_token"))
        assertFalse(leaked.has("refresh_token"))
        val deniedWithToken = githubAuthorizationJson(Response(401, """{"error":"access_denied","access_token":"stolen"}"""))
        assertEquals("access_denied", deniedWithToken.getString("error"))
        assertFalse(deniedWithToken.has("access_token"))
    }

    @Test fun workspaceChangeDropsCachedQuotaWhenTheNewCredentialIsKept() {
        val stored = StoredCredential(
            codexToken("user-a", "workspace-a"),
            accountId = "workspace-a",
            sessionCookie = "__Secure-next-auth.session-token=old",
        )
        val replacement = StoredCredential(
            codexToken("user-a", "workspace-b"),
            accountId = "workspace-b",
            sessionCookie = "__Secure-next-auth.session-token=rotated",
        )
        val account = Account(
            AccountStatus.CONNECTED,
            Reading(emptyList(), clock.instant()),
            ConnectionMethod.WEB_SESSION,
            burn = mapOf(LocalDate.parse("2026-12-16") to mapOf("codex/primary:%" to 4.0)),
        )
        val failed = FetchResult.Failed(AccountStatus.REFRESH_FAILED, replacement)
        val scoped = account.scopedToCredential(Provider.CODEX, stored, failed.credential)
        assertNull(scoped.reading)
        assertTrue(scoped.burn.isEmpty())
        assertEquals(AccountStatus.CONNECTED, scoped.status)
        assertEquals(ConnectionMethod.WEB_SESSION, scoped.connectionMethod)
        val rotatedCookie = StoredCredential(
            stored.accessToken,
            accountId = "workspace-a",
            sessionCookie = "__Secure-next-auth.session-token=rotated",
        )
        assertFalse(stored.changesBurnAccount(Provider.CODEX, rotatedCookie))
        assertEquals(account, account.scopedToCredential(Provider.CODEX, stored, rotatedCookie))
        val otherUser = StoredCredential(codexToken("user-b", "workspace-a"), accountId = "workspace-a")
        assertTrue(stored.changesBurnAccount(Provider.CODEX, otherUser))
        assertNull(account.scopedToCredential(Provider.CODEX, stored, otherUser).reading)
    }

    @Test fun corruptAccountJsonKeepsTheProviderVisible() {
        val store = AccountStore(MemoryPreferences())
        val corrupt = store.decodeAccount(Provider.CODEX, "{", hasCredential = false)
        assertEquals(AccountStatus.SIGN_IN_EXPIRED, corrupt.status)
        val withCredential = store.decodeAccount(Provider.CODEX, "not-json", hasCredential = true)
        assertEquals(AccountStatus.METRICS_UNAVAILABLE, withCredential.status)
        val valid = store.decodeAccount(
            Provider.CODEX,
            JSONObject().put("status", "CONNECTED").put("connection_method", "DEVICE_CODE").toString(),
            hasCredential = true,
        )
        assertEquals(AccountStatus.CONNECTED, valid.status)
    }

    @Test fun failedAccountWriteRollsBackInMemory() {
        val preferences = MemoryPreferences()
        val store = AccountStore(preferences)
        preferences.values["account_CODEX"] = "old-account"
        preferences.values["credential_CODEX"] = "old-credential"
        preferences.commitSucceeds = false
        assertFalse(store.writeAccount(Provider.CODEX, Account(AccountStatus.CONNECTED), "new-credential"))
        assertEquals("old-account", preferences.getString("account_CODEX", null))
        assertEquals("old-credential", preferences.getString("credential_CODEX", null))
        assertFalse(store.writeAccount(Provider.GROK, Account(AccountStatus.CONNECTED)))
        assertNull(preferences.getString("account_GROK", null))
        preferences.commitSucceeds = true
        assertTrue(store.writeAccount(Provider.GROK, Account(AccountStatus.REFRESH_FAILED)))
        assertTrue(preferences.getString("account_GROK", "")!!.contains("REFRESH_FAILED"))
    }

    @Test fun closedFaviconSocketDoesNotEndTheSignInWait() {
        val loopback = LoopbackCallback.open()
        loopback.expectedState = "state"
        val result = AtomicReference<BrowserCallback>()
        val waiter = Thread { result.set(loopback.await()) }
        waiter.isDaemon = true
        waiter.start()
        try {
            val port = URI(loopback.redirectUri).port
            Socket("127.0.0.1", port).use { socket ->
                socket.getOutputStream().write(
                    "GET /favicon.ico HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(),
                )
                socket.shutdownOutput()
            }
            Thread.sleep(50)
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write(
                    "GET /auth/callback?code=abc&state=state HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(),
                )
                socket.getOutputStream().flush()
                socket.getInputStream().read()
            }
            waiter.join(5_000)
            val callback = result.get()
            assertTrue(callback is BrowserCallback.Ready)
            assertEquals("abc", authorizationCode((callback as BrowserCallback.Ready).callback, "state"))
        } finally {
            loopback.close()
            waiter.join(1_000)
        }
    }

    private fun codexToken(subject: String, workspace: String): String {
        val claims = JSONObject()
            .put("sub", subject)
            .put("https://api.openai.com/auth", JSONObject().put("chatgpt_account_id", workspace))
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())
        return "header.$payload.sig"
    }

    private fun sessionCredential() = StoredCredential(
        accessToken = "",
        sessionCookie = "__Secure-next-auth.session-token=old",
    )

    private fun sessionAdapter(usageStatus: Int) = CodexAdapter(clock) { url, _, _, _, _, _, _ ->
        when {
            url.endsWith("/api/auth/session") -> Response(
                200,
                """{"accessToken":"session-access"}""",
                mapOf("Set-Cookie" to listOf("__Secure-next-auth.session-token=rotated; Path=/; Secure")),
            )
            url.endsWith("/wham/usage") -> Response(usageStatus, "")
            else -> Response(404, "")
        }
    }
}

private class MemoryPreferences : SharedPreferences {
    val values = linkedMapOf<String, Any?>()
    var commitSucceeds = true

    override fun getAll(): MutableMap<String, Any?> = values.filterValues { it != null }.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? =
        if (key != null && values.containsKey(key)) values[key] as String? else defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String?, defValue: Int) = defValue
    override fun getLong(key: String?, defValue: Long) = defValue
    override fun getFloat(key: String?, defValue: Float) = defValue
    override fun getBoolean(key: String?, defValue: Boolean) = defValue
    override fun contains(key: String?) = key != null && values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val updates = linkedMapOf<String, Any?>()
        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            updates[key!!] = value
            return this
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = this
        override fun putInt(key: String?, value: Int) = this
        override fun putLong(key: String?, value: Long) = this
        override fun putFloat(key: String?, value: Float) = this
        override fun putBoolean(key: String?, value: Boolean) = this
        override fun remove(key: String?): SharedPreferences.Editor {
            updates[key!!] = null
            return this
        }
        override fun clear() = this
        override fun commit(): Boolean {
            updates.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return commitSucceeds
        }
        override fun apply() { commit() }
    }
}
