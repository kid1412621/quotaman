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
    private val weekly = """{
        "period":{"type":"USAGE_PERIOD_TYPE_WEEKLY","start":"2026-05-25T00:00:00+08:00","end":"2026-06-01T00:00:00+08:00"},
        "onDemandUsed":{"val":"-120"}
    }"""

    private fun reading(history: String, usage: Double = 40.0, at: Instant = now) =
        requireNotNull(readGrokUsage(JSONObject("""{"config":{
            "creditUsagePercent":$usage,
            "currentPeriod":{"type":"USAGE_PERIOD_TYPE_WEEKLY","end":"2026-06-08T00:00:00Z"},
            "history":[$history]
        }}"""), at))

    @Test fun weeklyAndMonthlyPeriodsSurviveStorageWithoutInventingDailyValues() {
        val result = reading("""$weekly,
            {"billingCycle":{"year":2026,"month":4},"includedUsed":{"val":1800},
             "onDemandUsed":{},"totalUsed":{"val":"1800"}}""")
        val saved = decodeReading(JSONObject(encodeReading(result).toString()))
        assertEquals(result, saved)
        assertEquals(listOf(
            BillingPeriodUsage(LocalDate.parse("2026-05-25"), LocalDate.parse("2026-06-01"), onDemandCents = 120),
            BillingPeriodUsage(LocalDate.parse("2026-04-01"), LocalDate.parse("2026-05-01"), 1800, 0, 1800),
        ), saved.billingHistory)
        val baseline = Account(AccountStatus.CONNECTED).refreshed(saved, zone)
        assertTrue(baseline.burn.isEmpty())
        val updated = baseline.refreshed(reading("", 47.5, now.plusSeconds(600)), zone)
        assertEquals(result.billingHistory, updated.reading!!.billingHistory)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.GROK to updated), emptySet(), emptyMap())
        val days = state.providerBurn(Provider.GROK, day.minusDays(30), day).single()
        assertEquals("%", days.unit)
        assertTrue(days.values.dropLast(1).all { it == null })
        assertEquals(7.5, days.values.last()!!, 1e-6)
        assertEquals(1.0, state.combinedBurn(listOf(Provider.GROK), day, day).single().values.single()!!, 0.0)
    }

    @Test fun correctionsReplaceThePeriodAndIgnoreBadOrExpiredRows() {
        val baseline = Account(AccountStatus.CONNECTED).refreshed(reading(weekly), zone)
        val next = reading("""${weekly.replace("-120", "80")},
            {"period":{"start":"bad","end":"2026-06-01T00:00:00Z"},"totalUsed":{}},
            {"billingCycle":{"year":2026,"month":15},"totalUsed":{}},
            {"billingCycle":{"year":2026,"month":4},"totalUsed":{"val":"bad"}},
            {"billingCycle":{"year":2025,"month":4},"totalUsed":{}},
            {"billingCycle":{"year":2027,"month":4},"totalUsed":{}}
        """, at = now.plusSeconds(60))
        val period = baseline.refreshed(next, zone).reading!!.billingHistory.single()
        assertEquals(80L, period.onDemandCents)
        assertNull(period.totalCents)
        val legacy = encodeReading(next).apply { remove("billing_history") }
        assertTrue(decodeReading(legacy).billingHistory.isEmpty())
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

    @Test fun emptyCreditsHistoryLoadsEarlierCyclesWithoutChangingTheLiveQuota() = runBlocking {
        val adapter = GrokAdapter(clock) { url, headers ->
            assertEquals("user-a", headers["x-userid"])
            when (url.substringAfterLast('/')) {
                "billing?format=credits" -> Response(200, """{"config":{"creditUsagePercent":40,"history":[]}}""")
                "billing" -> Response(200, """{"config":{"monthlyLimit":{"val":1000},"used":{"val":980},
                    "history":[{"period":{},"billingCycle":{"year":2026,"month":5},"includedUsed":{"val":320}}]}}""")
                "settings" -> Response(200, """{"subscription_tier_display":"Pro"}""")
                else -> error("Unexpected Grok request")
            }
        }
        val result = adapter.fetch(StoredCredential("fake", accountId = "user-a")) as FetchResult.Success
        assertEquals(60.0, result.reading.primary!!.remainingPercent!!, 0.0)
        assertEquals("Pro", result.reading.subscriptionPlan)
        assertEquals(320L, result.reading.billingHistory.single().includedCents)
    }

    @Test fun currentWeeklySnapshotsSurviveZeroDollarMonthsAndResetWithoutInflatingDailyBurn() = runBlocking {
        var percent = 37
        val adapter = GrokAdapter(clock) { url, _ ->
            when (url.substringAfterLast('/')) {
                "billing?format=credits" -> Response(200, """{"config":{"creditUsagePercent":$percent,
                    "currentPeriod":{"type":"USAGE_PERIOD_TYPE_WEEKLY","start":"2026-06-01T00:00:00Z",
                    "end":"2026-06-08T00:00:00Z"}}}""")
                "billing" -> Response(200, """{"config":{"history":[{"billingCycle":{"year":2026,"month":5},
                    "includedUsed":{},"onDemandUsed":{},"totalUsed":{}}]}}""")
                else -> Response(404, "")
            }
        }
        suspend fun fetch() = (adapter.fetch(StoredCredential("fake")) as FetchResult.Success).reading
        val baseline = Account(AccountStatus.CONNECTED).refreshed(fetch(), zone)
        assertTrue(baseline.burn.isEmpty())
        percent = 41
        val updated = baseline.refreshed(fetch().copy(fetchedAt = now.plusSeconds(60)), zone)
        val saved = decodeReading(JSONObject(encodeReading(updated.reading!!).toString()))
        assertEquals(2, saved.billingHistory.size)
        assertEquals(day, saved.billingHistory.first().observedOn)
        assertEquals(41.0, saved.billingHistory.first().creditUsagePercent!!, 0.0)
        assertEquals(0L, saved.billingHistory.last().totalCents)
        assertEquals(4.0, updated.burn.getValue(day).getValue("build:%"), 1e-6)
        val prior = weekly.replace("2026-06-01", "2026-06-08").replace("2026-05-25", "2026-06-01")
        val later = updated.refreshed(reading(prior, 1.0, Instant.parse("2026-06-09T00:00:00Z")), zone)
        val merged = later.reading!!.billingHistory.first()
        assertEquals(120L, merged.onDemandCents)
        assertEquals(day, merged.observedOn)
        assertEquals(41.0, merged.creditUsagePercent!!, 0.0)
        val final = prior.replace("\"onDemandUsed\"", "\"creditUsagePercent\":52,\"onDemandUsed\"")
        val corrected = later.refreshed(reading(final, at = Instant.parse("2026-06-10T00:00:00Z")), zone)
        assertEquals(52.0, corrected.reading!!.billingHistory.first().creditUsagePercent!!, 0.0)
        assertNull(corrected.reading!!.billingHistory.first().observedOn)
    }

    @Test fun historyWithoutCurrentCounterPreservesCachedQuotaAge() = runBlocking {
        val adapter = GrokAdapter(clock) { url, _ ->
            when (url.substringAfterLast('/')) {
                "billing?format=credits" -> Response(200, """{"config":{"history":[$weekly]}}""")
                "settings" -> Response(404, "")
                else -> error("A complete history needs no second lookup")
            }
        }
        val history = (adapter.fetch(StoredCredential("fake")) as FetchResult.Success).reading
        assertTrue(history.allowances.isEmpty())
        assertEquals(120L, history.billingHistory.single().onDemandCents)
        val previous = reading("", at = now.minusSeconds(60))
        val saved = Account(AccountStatus.CONNECTED).refreshed(previous, zone).refreshed(history, zone)
        assertEquals(previous.fetchedAt, saved.reading!!.fetchedAt)
        assertEquals(history.billingHistory, saved.reading!!.billingHistory)
        assertTrue(saved.burn.isEmpty())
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
        val account = Account(AccountStatus.CONNECTED, reading(""), burn = mapOf(yesterday to mapOf("build:%" to 5.0)))
            .withGrokTokens(mapOf(yesterday to 15L, day to 7L), day)
            .withGrokTokens(mapOf(yesterday to 32L), day)
            .refreshed(reading("", at = now.plusSeconds(60)), zone)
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
