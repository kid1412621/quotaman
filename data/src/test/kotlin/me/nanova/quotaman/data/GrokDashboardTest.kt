package me.nanova.quotaman.data

import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.BrowserConnectResult.Failure
import me.nanova.quotaman.domain.Provider
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GrokDashboardTest {
    private val now = Instant.parse("2026-12-18T17:30:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val zone = ZoneId.of("Asia/Hong_Kong")
    private val today = LocalDate.of(2026, 12, 19)
    private val key = StoredCredential("", accountId = "cursor:account", grokDashboardKey = "test-key")
    private val jwt = "header." + Base64.getUrlEncoder().withoutPadding()
        .encodeToString("""{"sub":"account"}""".toByteArray()) + ".signature"
    private val exchange = Response(200, """{"accessToken":"$jwt"}""")

    @Test fun browserApprovalBindsTheChallengeAndCreatesOneExpiringKey() = runBlocking {
        var polls = 0
        var creates = 0
        var query = emptyMap<String, String>()
        val dashboard = GrokDashboard(clock, pause = {}) { url, headers, payload ->
            val body = JSONObject(payload)
            when (url) {
                "https://api2.cursor.sh/auth/poll" -> {
                    assertFalse(headers.containsKey("Authorization"))
                    assertEquals(query["uuid"], body.getString("uuid"))
                    val digest = MessageDigest.getInstance("SHA-256").digest(body.getString("verifier").toByteArray())
                    assertEquals(query["challenge"], Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
                    if (++polls == 1) Response(404, "Not found") else Response(200, """{"accessToken":"temporary"}""")
                }
                "https://api2.cursor.sh/aiserver.v1.DashboardService/CreateUserApiKey" -> {
                    creates++
                    assertEquals("Bearer temporary", headers["Authorization"])
                    assertEquals("1", headers["connect-protocol-version"])
                    assertEquals("Quotaman", body.getString("name"))
                    assertEquals(now.plus(Duration.ofDays(90)).toEpochMilli(), body.getLong("expiresAt"))
                    Response(200, """{"apiKey":"test-key"}""")
                }
                else -> error("Unexpected request")
            }
        }
        val credential = (dashboard.authorize {
            assertNull(it.code)
            val url = URI(it.verificationUrl)
            assertEquals("https://cursor.com/loginDeepControl", it.verificationUrl.substringBefore('?'))
            query = url.rawQuery.split('&').associate { field -> field.substringBefore('=') to field.substringAfter('=') }
            assertEquals("sdk", query["redirectTarget"])
            assertFalse(query.containsKey("verifier"))
        } as DeviceAuthorization.Authorized).credential
        assertEquals(2, polls)
        assertEquals(1, creates)
        assertEquals("test-key", credential.grokDashboardKey)
        assertEquals("", credential.accessToken)
        assertNull(credential.refreshToken)
        assertEquals(now.plus(Duration.ofDays(90)), credential.expiresAt)
    }

    @Test fun expiredDashboardKeysCannotUseXaiRenewal() = runBlocking {
        val result = GrokAdapter(clock).deviceAuth.renew(key)
        assertEquals(Failure.EXPIRED, (result as DeviceAuthorization.Rejected).reason)
    }

    @Test fun rejectedKeyCreationIsNotRetried() = runBlocking {
        var calls = 0
        val dashboard = GrokDashboard(clock, pause = {}) { _, _, _ ->
            if (++calls == 1) exchange else Response(403, "")
        }
        assertEquals(Failure.DECLINED, (dashboard.authorize {} as DeviceAuthorization.Rejected).reason)
        assertEquals(2, calls)
    }

    @Test fun dashboardKeyIsOnlySentForExchangeAndNeverUsedForXai() {
        val dashboard = GrokDashboard(clock) { url, headers, _ ->
            when (url) {
                "https://api2.cursor.sh/auth/exchange_user_api_key" -> {
                    assertEquals("Bearer test-key", headers["Authorization"])
                    exchange
                }
                "https://api2.cursor.sh/aiserver.v1.DashboardService/GetCurrentPeriodUsage" -> {
                    assertEquals("Bearer $jwt", headers["Authorization"])
                    Response(200, """{"billingCycleEnd":"1800000000000","planUsage":{
                        "totalPercentUsed":45.5,"autoPercentUsed":0,"apiPercentUsed":110}}""")
                }
                else -> error("Unexpected request")
            }
        }
        val result = dashboard.fetch(StoredCredential("", grokDashboardKey = "test-key")) as FetchResult.Success
        val saved = requireNotNull(result.credential)
        assertEquals("cursor:account", saved.accountId)
        assertTrue(saved.personalGrokIds().isEmpty())
        assertNull(GrokAdapter(clock) { _, _ -> error("Unexpected xAI request") }.verifiedEmail(saved))
        assertFalse(saved.matchesBurnAccount(Provider.GROK, StoredCredential(jwt, accountId = saved.accountId)))
        assertTrue(saved.matchesBurnAccount(Provider.GROK, StoredCredential("", accountId = saved.accountId, grokDashboardKey = "new")))
        val windows = result.reading.allowances
        assertEquals(listOf(54.5, 100.0, 0.0), windows.map { it.remainingPercent })
        assertTrue(windows.all { it.resetsAt == Instant.ofEpochMilli(1800000000000) })
        assertNull(dashboardReading(JSONObject("""{"planUsage":{"autoPercentUsed":-1}}"""), now))
        assertEquals(AccountStatus.SIGN_IN_EXPIRED, (dashboard.fetch(
            StoredCredential("", accountId = "different", grokDashboardKey = "test-key")
        ) as FetchResult.Failed).status)
    }

    @Test fun linkingBillingUsesBrowserApprovalWithoutCreatingAKey() = runBlocking {
        var polls = 0
        val dashboard = GrokDashboard(clock, pause = {}, getPoll = { url ->
            assertTrue(url.startsWith("https://api2.cursor.sh/auth/poll?uuid="))
            assertTrue(url.contains("&verifier="))
            if (++polls == 1) Response(404, "") else Response(200, """{"accessToken":"$jwt","refreshToken":"refresh"}""")
        }) { _, _, _ -> error("No API key creation") }
        val token = dashboard.browserSession({
            assertTrue(it.verificationUrl.contains("redirectTarget=cli"))
        }, forBilling = true)
        assertEquals(jwt, token?.access)
        assertEquals("refresh", token?.refresh)
        val device = StoredCredential("xai-token", accountId = "xai-account")
        assertThrows(GrokBillingAuthRequired::class.java) { dashboard.billingToken(device) }
        assertEquals(jwt, dashboard.billingToken(device.withGrokBilling(token)))
        assertEquals("xai-token", device.withGrokBilling(token).accessToken)
    }

    @Test fun billingRefreshRotatesOnlyTheLinkedGrantAndChecksTheSubject() {
        val oldJwt = "header." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"account","exp":${now.epochSecond}}""".toByteArray()) + ".signature"
        val session = GrokBillingSession(oldJwt, "old-refresh")
        assertTrue(session.needsRenewal(now))
        assertFalse(session.needsRenewal(now.minusSeconds(120)))
        val dashboard = GrokDashboard(clock) { url, headers, payload ->
            assertEquals("https://api2.cursor.sh/oauth/token", url)
            assertFalse(headers.containsKey("Authorization"))
            assertEquals("old-refresh", JSONObject(payload).getString("refresh_token"))
            Response(200, """{"access_token":"$jwt","refresh_token":"new-refresh"}""")
        }
        val renewed = dashboard.renewBilling(session)
        assertEquals(jwt, renewed.access)
        assertEquals("new-refresh", renewed.refresh)
        val other = "header." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"other"}""".toByteArray()) + ".signature"
        assertThrows(GrokBillingAuthRequired::class.java) {
            dashboard.renewBilling(GrokBillingSession(other, "old-refresh"))
        }
    }

    @Test fun dashboardBillingUsesOnlyAnAccountMatchedExchange() {
        val dashboard = GrokDashboard(clock) { url, headers, _ ->
            assertEquals("https://api2.cursor.sh/auth/exchange_user_api_key", url)
            assertEquals("Bearer test-key", headers["Authorization"])
            exchange
        }
        assertEquals(jwt, dashboard.billingToken(key))
        assertThrows(GrokBillingAuthRequired::class.java) {
            dashboard.billingToken(StoredCredential("", accountId = "cursor:other", grokDashboardKey = "test-key"))
        }
    }

    @Test fun billingLinkMatchesOnlyPersonalAccounts() {
        val billing = GrokBilling(jwt) { url, headers ->
            assertEquals("https://cursor.com/api/auth/me", url)
            assertEquals("WorkosCursorSessionToken=account%3A%3A$jwt", headers["Cookie"])
            assertFalse(headers.containsKey("Authorization"))
            Response(200, """{"email":"Me@example.org"}""")
        }
        assertTrue(billing.matches(key) { error("No xAI call") })
        assertFalse(billing.matches(StoredCredential("", accountId = "cursor:other", grokDashboardKey = "k")) { null })
        val device = StoredCredential("xai-token", accountId = "xai-user")
        assertTrue(billing.matches(device) { "me@example.org" })
        assertFalse(billing.matches(device) { "other@example.org" })
        assertFalse(billing.matches(device) { null })
        val team = "header." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"principal_type":"team"}""".toByteArray()) + ".signature"
        assertFalse(billing.matches(StoredCredential(team, accountId = "account")) { error("No team") })
    }

    private fun row(id: String, time: Instant = now, product: String = "cursor") = JSONObject("""
        {"billingItemId":"$id","product":"$product","chargeCategory":"usage","eventTime":"$time",
         "principal":{"type":"user","id":"user-a"},"usage":{"prompt-text-tokens":"12",
         "completion-text-tokens":7,"cached-prompt-text-tokens":"30","cache-write-text-tokens":4,"audio-seconds":100}}
    """)

    private fun page(vararg rows: JSONObject, next: String? = null) = Response(200, JSONObject()
        .put("data", org.json.JSONArray(rows.toList()))
        .put("pagination", JSONObject().put("hasMore", next != null).put("nextCursor", next)).toString())

    @Test fun billingGroupsAllFourMetersByLocalDateAndDeduplicatesPages() = runBlocking {
        val before = now.minusSeconds(7200)
        var calls = 0
        val billing = GrokBilling(jwt) { url, headers ->
            assertTrue(url.startsWith("https://cursor.com/api/dashboard/v2/query-billing-items?scope=user&"))
            assertTrue(URI(url).query.contains("startTime=2026-12-16T16:00:00Z"))
            assertEquals("WorkosCursorSessionToken=account%3A%3A$jwt", headers["Cookie"])
            if (++calls == 1) page(row("a", before), row("c", product = "grok-chat"), next = "a+b&/")
            else {
                assertTrue(url.endsWith("&cursor=a%2Bb%26%2F"))
                page(row("a", before), row("b", product = "grok-build")
                    .put("usage", JSONObject().put("Completion text tokens", "5")),
                    row("d").put("chargeCategory", "fee"), row("e").put("hasTokenMeters", false))
            }
        }
        val actual = billing.history(now, now, zone)
        assertEquals(2, calls)
        assertEquals(mapOf(today.minusDays(1) to 53L, today to 5L), actual.daily)
        assertEquals(mapOf("Unknown" to 53L), actual.models.getValue(today.minusDays(1)))
        assertEquals(mapOf("Unknown" to 5L), actual.models.getValue(today))
    }

    @Test fun billingKeepsModelTotalsBesideDailyTokens() = runBlocking {
        val billing = GrokBilling(jwt) { _, _ ->
            page(
                row("a").put("displayExtras", JSONObject().put("model", "grok-4")),
                row("b").put("displayExtras", JSONObject().put("model", "grok-4")),
                row("c").put("model", "cursor-small"),
            )
        }
        val actual = billing.history(now, now, zone)
        assertEquals(mapOf(today to 159L), actual.daily)
        assertEquals(mapOf("grok-4" to 106L, "cursor-small" to 53L), actual.models.getValue(today))
    }

    @Test fun initialBackfillCovers91LocalDatesWithoutDoubleCountingWindowBoundaries() = runBlocking {
        val boundary = now.minus(Duration.ofDays(30))
        val start = today.minusDays(90).atStartOfDay(zone).toInstant()
        var calls = 0
        val billing = GrokBilling(jwt) { url, _ ->
            val query = URI(url).query
            when (++calls) {
                1, 2 -> page(row("boundary", boundary))
                3 -> page()
                4 -> {
                    assertTrue(query.contains("startTime=$start"))
                    page(row("first", start))
                }
                else -> error("Too many windows")
            }
        }
        assertEquals(mapOf(today.minusDays(30) to 53L, today.minusDays(90) to 53L), billing.history(null, now, zone).daily)
        assertEquals(4, calls)
    }

    @Test fun productRequiredQueriesReadBothCodingProductsAndNeverAcceptPartialPages() = runBlocking {
        val filtered = GrokBilling(jwt) { url, _ ->
            when {
                url.contains("product=cursor") -> page(row("a"))
                url.contains("product=grok-build") -> page(row("b", product = "grok-build"))
                else -> Response(400, "")
            }
        }
        filtered.checkAccess(now)
        assertEquals(mapOf(today to 106L), filtered.history(now, now, zone).daily)
        val partial = GrokBilling(jwt) { url, _ ->
            if (url.contains("cursor=")) Response(400, "") else page(row("a"), next = "next")
        }
        assertThrows(JSONException::class.java) { runBlocking { partial.history(now, now, zone) } }
        Unit
    }

    @Test fun incompleteOrAmbiguousHistoryNeverReturnsPartialTotals() {
        for (bad in listOf(
            page(row("b").put("usage", JSONObject().put("prompt-text-tokens", -1))),
            page(row("b").put("principal", JSONObject("""{"type":"user","id":"other"}"""))),
            page(row("b"), next = "repeat"),
            Response(200, """{"data":[],"pagination":{"hasMore":true}}"""),
            Response(200, """{"availability":"pending","data":[],"pagination":{"hasMore":false}}"""),
        )) {
            var calls = 0
            val billing = GrokBilling(jwt) { _, _ -> if (++calls == 1) page(row("a"), next = "repeat") else bad }
            assertThrows(JSONException::class.java) { runBlocking { billing.history(now, now, zone) } }
            assertEquals(2, calls)
        }
    }

    @Test fun authorizationFailuresAreDistinctFromEmptyUsageAndRateLimits() {
        val login = mapOf("Location" to listOf("https://cursor.com/login"))
        for (response in listOf(Response(401, ""), Response(302, "", login), Response(403, "", login))) {
            assertThrows(GrokBillingAuthRequired::class.java) { GrokBilling(jwt) { _, _ -> response }.checkAccess(now) }
        }
        // A blocked request or a redirect without a sign-in destination can be transient.
        for (response in listOf(Response(302, ""), Response(403, ""), Response(429, ""), Response(200, "<html>"))) {
            val failure = assertThrows(java.io.IOException::class.java) {
                GrokBilling(jwt) { _, _ -> response }.checkAccess(now)
            }
            assertFalse(failure is GrokBillingAuthRequired)
        }
        assertTrue(runBlocking { GrokBilling(jwt) { _, _ -> page() }.history(now, now, zone) }.daily.isEmpty())
    }
}
