package me.nanova.quotaman.data

import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GrokHistoryTest {
    private val now = Instant.parse("2026-06-03T03:00:00Z")
    private val day = LocalDate.parse("2026-06-03")
    private val zone = ZoneOffset.ofHours(8)
    private val clock = Clock.fixed(now, zone)

    private fun reading(at: Instant = now) = requireNotNull(readGrokUsage(JSONObject("""{"config":{
        "creditUsagePercent":40,
        "currentPeriod":{"type":"USAGE_PERIOD_TYPE_WEEKLY","end":"2026-06-08T00:00:00Z"}
    }}"""), at))

    @Test fun oldStoredPeriodsAreIgnoredWhenReadingCurrentQuota() {
        val current = reading()
        val old = encodeReading(current).put("billing_history", org.json.JSONArray()
            .put(JSONObject("""{"start":"2026-05-25","end":"2026-06-01","total_cents":120}""")))
        val restored = decodeReading(old)
        assertEquals(current, restored)
        assertFalse(encodeReading(restored).has("billing_history"))
        assertEquals("Weekly limit", restored.primary!!.label)
        assertEquals(Instant.parse("2026-06-08T00:00:00Z"), restored.primary!!.resetsAt)
    }

    @Test fun pastUsageAloneCannotSupplyCurrentQuota() {
        val response = JSONObject("""{"config":{"history":[{"billingCycle":{"year":2026,"month":5},
            "creditUsagePercent":75,"totalUsed":{"val":120}}]}}""")
        assertNull(readGrokUsage(response, now))
    }

    @Test fun reauthenticationRequiresBothGrokUserAndAccountToMatch() {
        fun credential(user: String, id: String, suffix: String): StoredCredential {
            val claims = JSONObject().put("sub", user).toString().toByteArray()
            val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims)
            return StoredCredential("header.$payload.$suffix", accountId = id)
        }
        val old = credential("one", "team", "old")
        assertTrue(old.matchesBurnAccount(Provider.GROK, credential("one", "team", "new")))
        assertFalse(old.matchesBurnAccount(Provider.GROK, credential("two", "team", "new")))
        assertFalse(old.matchesBurnAccount(Provider.GROK, credential("one", "other", "new")))
        assertFalse(old.matchesBurnAccount(Provider.GROK, StoredCredential("opaque", accountId = "team")))
    }

    @Test fun validCreditsOnlyRequestCurrentQuotaAndPlan() = runBlocking {
        val requests = mutableListOf<String>()
        val adapter = GrokAdapter(clock) { url, headers ->
            assertEquals("user-a", headers["x-userid"])
            val path = url.substringAfterLast('/')
            requests += path
            when (path) {
                "billing?format=credits" -> Response(200, """{"config":{"creditUsagePercent":40,"history":[]}}""")
                "settings" -> Response(200, """{"subscription_tier_display":"Pro"}""")
                else -> error("Unexpected Grok request")
            }
        }
        val result = adapter.fetch(StoredCredential("fake", accountId = "user-a")) as FetchResult.Success
        assertEquals(listOf("billing?format=credits", "settings"), requests)
        assertEquals(60.0, result.reading.primary!!.remainingPercent!!, 0.0)
        assertEquals("Pro", result.reading.subscriptionPlan)
    }

    @Test fun legacyQuotaFallbackStillWorksForAccountsWithoutCredits() = runBlocking {
        for (credits in listOf(Response(404, ""), Response(200, """{"config":{}}"""))) {
            val adapter = GrokAdapter(clock) { url, _ ->
                when (url.substringAfterLast('/')) {
                    "billing?format=credits" -> credits
                    "billing" -> Response(200, """{"config":{"monthlyLimit":{"val":1000},"used":{"val":750},
                        "billingPeriodEnd":"2026-07-01T00:00:00Z"}}""")
                    "settings" -> Response(404, "")
                    else -> error("Unexpected Grok request")
                }
            }
            val result = adapter.fetch(StoredCredential("fake")) as FetchResult.Success
            assertEquals(25.0, result.reading.primary!!.remainingPercent!!, 0.0)
            assertEquals(Instant.parse("2026-07-01T00:00:00Z"), result.reading.primary!!.resetsAt)
        }
    }

    @Test fun optionalLookupFailureKeepsQuotaAndAuthFailuresNeverRetryBilling() = runBlocking {
        val adapter = GrokAdapter(clock) { url, _ ->
            if (url.endsWith("format=credits")) Response(200, """{"config":{"creditUsagePercent":25}}""")
            else throw IOException()
        }
        val result = adapter.fetch(StoredCredential("fake")) as FetchResult.Success
        assertEquals(75.0, result.reading.primary!!.remainingPercent!!, 0.0)
        val expired = GrokAdapter(clock) { url, _ ->
            assertTrue(url.endsWith("format=credits"))
            Response(401, "")
        }
        assertEquals(FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED), expired.fetch(StoredCredential("fake")))
    }

    @Test fun billingReplacesOnlyReportedDatesAndKeepsLocalQuotaChanges() {
        val yesterday = day.minusDays(1)
        val account = Account(AccountStatus.CONNECTED, reading(), burn = mapOf(yesterday to mapOf("build:%" to 5.0)))
            .withGrokTokens(mapOf(yesterday to 15L, day to 7L), day)
            .withGrokTokens(mapOf(yesterday to 32L), day)
            .refreshed(reading(at = now.plusSeconds(60)), zone)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.GROK to account), emptySet(), emptyMap())
        val series = state.providerBurn(Provider.GROK, yesterday, day)
        assertEquals(listOf(32.0, 7.0), series.first().values)
        assertEquals(setOf(yesterday, day), series.first().reportedDates)
        assertEquals(5.0, series.last().values.first()!!, 0.0)
        val overall = state.combinedBurn(listOf(Provider.GROK), yesterday, day)
        assertEquals(listOf(32.0, 7.0), overall.first().values)
        assertEquals(listOf(1.0, 1.0), overall.last().values)
    }

    private fun billingIds(type: String?, principal: String, camelCase: Boolean = false): Set<String> {
        val claims = JSONObject().put("sub", "subject")
            .put(if (camelCase) "principalType" else "principal_type", type)
            .put(if (camelCase) "principalId" else "principal_id", principal)
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())
        return StoredCredential("header.$payload.signature", accountId = "signin").personalGrokIds()
    }

    @Test fun personalBillingIdsExcludeTeamAndOrganizationPrincipals() {
        val billing = "3894C73B-1F57-4A2B-A983-6A194671E5ED"
        for (camelCase in listOf(true, false)) {
            assertEquals(setOf("subject", "signin", billing.lowercase()), billingIds("User", billing, camelCase))
            assertTrue(billingIds("Team", billing, camelCase).isEmpty())
            assertTrue(billingIds("Organization", billing, camelCase).isEmpty())
            assertFalse(billing.lowercase() in billingIds(null, billing, camelCase))
        }
    }

    @Test fun onlyVerifiedEmailFromTheConnectedXaiProfileCanLinkBilling() {
        val connected = StoredCredential("test-token", accountId = "sign-in-id")
        fun email(response: () -> Response) = GrokAdapter(clock) { url, headers ->
            assertEquals("https://auth.x.ai/oauth2/userinfo", url)
            assertEquals(mapOf("Authorization" to "Bearer test-token"), headers)
            response()
        }.verifiedEmail(connected)
        val profile = """{"sub":"sign-in-id","email":"alice+dev@example.org","email_verified":true}"""
        assertEquals("alice+dev@example.org", email { Response(200, profile) })
        for (body in listOf(
            profile.replace("true", "false"),
            profile.replace("true", "\"true\""),
            profile.replace("sign-in-id", "another-id"),
            """{"sub":"sign-in-id","email":"alice+dev@example.org"}""",
            """{"email_verified":true,"email":"alice+dev@example.org"}""",
            "invalid JSON",
        )) assertNull(email { Response(200, body) })
        assertNull(email { throw IOException() })
        assertNull(email { Response(401, profile) })
    }

    @Test fun billingAddressesKeepAliasesAndRejectMaskedValues() {
        assertEquals("alice+dev@example.org", " Alice+Dev@EXAMPLE.ORG ".normalizedEmail())
        assertNotEquals("alice@example.org", "alice+dev@example.org".normalizedEmail())
        assertNull("ali***@example.org".normalizedEmail())
        assertNull("a…@example.org".normalizedEmail())
    }
}
