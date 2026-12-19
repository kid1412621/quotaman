package me.nanova.quotaman.data

import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CopilotHistoryTest {
    private val now = Instant.parse("2026-03-02T23:45:00Z")
    private val today = LocalDate.parse("2026-03-02")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val user = JSONObject("""{"login":"test-user","id":123}""")
    private val credential = StoredCredential("test", accountId = "123")
    private val credits = "total:AI credits"
    private val tokens = "tokens:tokens"
    private val account = Account(AccountStatus.CONNECTED, Reading(listOf(
        Allowance("total", "This month", "AI credits", used = 12.0, kind = UsageKind.TOTAL),
    ), now))

    private fun report(date: LocalDate) = JSONObject().apply {
        put("timePeriod", JSONObject().put("year", date.year).put("month", date.monthValue).put("day", date.dayOfMonth))
        put("usageItems", JSONArray("""[
            {"product":"Copilot","unitType":"credits","grossQuantity":4,"netQuantity":2,"discountQuantity":2,
             "tokenInput":12,"tokenOutput":3,"tokenCacheRead":99,"tokenImageInput":999},
            {"product":"Copilot AI Credits","unitType":"ai-credits","grossQuantity":1,"netQuantity":0,"discountQuantity":1,
             "tokenInput":2,"tokenOutput":3},
            {"product":"Other","unitType":"credits","grossQuantity":900}
        ]"""))
    }

    @Test fun deviceCodeIsPreferredWithoutConfiguration() {
        val adapter = CopilotAdapter(clock)
        assertNotNull(adapter.deviceAuth)
        assertEquals(
            listOf(ConnectionMethod.DEVICE_CODE, ConnectionMethod.PERSONAL_ACCESS_TOKEN),
            adapter.access.methods.sortedBy { it.method.preference }.map { it.method },
        )
    }
    @Test fun identifyingGitHubUserPreservesDeviceGrantForRefresh() = runBlocking {
        val adapter = CopilotAdapter(clock) { path, _ ->
            if (path == "/user") user else report(today)
        }
        val grant = StoredCredential("test", "ghr_test", now.plusSeconds(600), githubClientId = "Iv1.0123456789abcdef")
        val saved = (adapter.fetch(grant) as FetchResult.Success).credential!!
        assertEquals("123", saved.accountId)
        assertEquals(grant.githubClientId, saved.githubClientId)
        assertEquals(grant.refreshToken, saved.refreshToken)
        assertEquals(grant.expiresAt, saved.expiresAt)
    }

    @Test fun acceptsCreditLabelVariantsAndLeavesUnknownReportsPending() {
        val report = report(today)
        val rows = report.getJSONArray("usageItems")
        rows.getJSONObject(0).put("product", "GitHub Copilot").put("unitType", "AI Credits")
        rows.getJSONObject(1).put("product", "AI").put("sku", "Copilot AI Credits").put("unitType", "ai_credit")
        assertEquals(5.0, copilotAllowances(report, now).first().used!!, 0.0)
        assertEquals(5.0, copilotDailyValues(report, today)!![credits]!!, 0.0)
        rows.getJSONObject(0).put("unitType", "minutes")
        rows.getJSONObject(1).put("unitType", "requests")
        assertNull(copilotDailyValues(report, today))
    }

    @Test fun distinguishesBillingAccessFailureFromEmptyMonth() = runBlocking {
        for (code in listOf(403, 404)) {
            val adapter = CopilotAdapter(clock) { path, _ ->
                if (path == "/user") user else throw HttpFailure(code)
            }
            val result = adapter.fetch(credential) as FetchResult.Failed
            assertEquals(AccountStatus.BILLING_ACCESS_UNAVAILABLE, result.status)
        }
    }

    @Test fun requestsExactly91DaysNewestFirstAndResumesAfterAnInterruption() = runBlocking {
        val dates = account.pendingCopilotDates(now)
        assertEquals((0L..90L).map(today::minusDays), dates)
        var saved = account
        var calls = 0
        val adapter = CopilotAdapter(clock) { path, _ ->
            if (path == "/user") user else {
                val date = dates[calls++]
                assertEquals("/users/test-user/settings/billing/ai_credit/usage?year=${date.year}&month=${date.monthValue}&day=${date.dayOfMonth}", path)
                if (calls == 4) throw IOException("offline")
                report(date)
            }
        }
        try {
            adapter.importHistory(credential, dates) { date, values, models ->
                saved = saved.withCopilotReport(date, values, now, models)
                true
            }
            fail("Expected a network interruption")
        } catch (_: IOException) {
            val restored = decodeDailyReports(JSONObject(encodeDailyReports(saved.dailyReports).toString()))
            assertEquals(saved.dailyReports, restored)
            assertEquals(dates.drop(3), account.copy(dailyReports = restored, modelTokens = saved.modelTokens).pendingCopilotDates(now))
            assertEquals(mapOf(credits to 5.0, tokens to 20.0, "billed:AI credits" to 2.0,
                "discounted:AI credits" to 3.0), restored.getValue(today).values)
            assertEquals(mapOf("Unknown" to 20.0), saved.modelTokens.getValue(today))
        }
    }

    @Test fun emptyDaysAreCachedAndRecentDaysAreRecheckedOnUtcRollover() {
        var saved = account
        for (date in saved.pendingCopilotDates(now)) saved = saved.withCopilotReport(date, emptyMap(), now)
        assertTrue(saved.pendingCopilotDates(now).isEmpty())
        val fresh = saved.copy(reading = account.reading!!.copy(fetchedAt = now.plusSeconds(30)))
        assertEquals(listOf(today), fresh.pendingCopilotDates(now.plusSeconds(30)))
        val later = now.plusSeconds(3600)
        assertEquals(listOf(today.plusDays(1), today, today.minusDays(1)), fresh.pendingCopilotDates(later))
        val rolled = fresh.withCopilotReport(today.plusDays(1), emptyMap(), later)
        assertEquals(91, rolled.dailyReports.size)
        assertFalse(today.minusDays(90) in rolled.dailyReports)
        assertTrue(decodeDailyReports(null).isEmpty())
    }

    @Test fun dailyCorrectionsOverrideLocalValuesWithoutDoubleCountingOrErasingMissingMetrics() {
        val yesterday = today.minusDays(1)
        val partial = report(today)
        partial.getJSONArray("usageItems").getJSONObject(0).remove("tokenOutput")
        val updates = copilotDailyValues(partial, today)!!
        assertFalse(tokens in updates)
        val saved = account.copy(burn = mapOf(
            today to mapOf(credits to 42.0, tokens to 1000.0),
            yesterday to mapOf(credits to 1.0),
        )).withCopilotReport(today, mapOf(tokens to 20.0, credits to 3.0), now)
            .withCopilotReport(today, updates, now)
            .withCopilotReport(today, updates, now)
            .withCopilotReport(yesterday, mapOf(tokens to 0.0), now)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.COPILOT to saved), emptySet(), emptyMap())
        val series = state.providerBurn(Provider.COPILOT, today.minusDays(2), today).associateBy { it.key }
        assertEquals(listOf(null, 1.0, 5.0), series.getValue(credits).values)
        assertEquals(setOf(today), series.getValue(credits).reportedDates)
        assertEquals(listOf(null, 0.0, 20.0), series.getValue(tokens).values)
        val combined = state.combinedBurn(state.monitoredProviders, today.minusDays(2), today)
        assertEquals(listOf(null, 0.0, 20.0), combined.single().values)
        val demo = state.copy(demo = true, samples = mapOf(Provider.COPILOT to saved.reading!!))
        assertTrue(demo.providerBurn(Provider.COPILOT, today, today).single().reportedDates.isEmpty())
    }

    @Test fun missingOrMismatchedPeriodCannotBecomeADailyTotal() {
        assertNull(copilotDailyValues(report(today), today.minusDays(1)))
        assertNull(copilotDailyValues(report(today).apply { getJSONObject("timePeriod").remove("day") }, today))
        assertNull(copilotDailyValues(report(today).apply { remove("timePeriod") }, today))
        assertTrue(copilotDailyValues(report(today).put("usageItems", JSONArray()), today)!!.isEmpty())
    }

    @Test fun malformedDaysStayPendingWhileOlderDatesStillLoad() = runBlocking {
        val dates = account.pendingCopilotDates(now)
        var index = 0
        val adapter = CopilotAdapter(clock) { path, _ ->
            if (path == "/user") user else {
                val date = dates[index++]
                when (date) {
                    dates[1] -> report(today)
                    dates[2] -> report(date).apply { remove("usageItems") }
                    else -> report(date)
                }
            }
        }
        var saved = account
        adapter.importHistory(credential, dates) { date, values, models ->
            saved = saved.withCopilotReport(date, values, now, models)
            true
        }
        assertEquals(91, index)
        assertEquals(dates.subList(1, 3), saved.pendingCopilotDates(now))
        assertEquals(20.0, saved.dailyReports.getValue(dates.last()).values.getValue(tokens), 0.0)
    }

    @Test fun freeUsageAndQuotaSurviveEmptyOrForbiddenBilling() = runBlocking {
        for (denied in listOf(true, false)) {
            val adapter = CopilotAdapter(clock) { path, _ ->
                when {
                    path == "/user" -> user
                    path == "/copilot_internal/user" -> JSONObject("""{
                        "access_type_sku":"free_limited_copilot","copilot_plan":"individual",
                        "monthly_quotas":{"chat":50,"completions":2000},
                        "limited_user_quotas":{"chat":0,"completions":1750},
                        "limited_user_reset_date":"2026-03-12"}""")
                    denied -> throw HttpFailure(403)
                    else -> JSONObject("""{"usageItems":[]}""")
                }
            }
            val reading = (adapter.fetch(credential) as FetchResult.Success).reading
            assertEquals("Free", reading.subscriptionPlan)
            assertEquals(QuotaStatus.EXHAUSTED, reading.primary!!.quotaStatus)
            val completions = reading.allowances.single { it.unit == "completions" }
            assertEquals(250.0, completions.used!!, 0.0)
            assertEquals(1750.0, completions.left!!, 0.0)
            assertEquals(Instant.parse("2026-03-12T00:00:00Z"), completions.resetsAt)
        }
    }

    @Test fun freeCountersPreferSnapshotsAndRejectInvalidBalances() {
        val snapshot = JSONObject("""{"quota_snapshots":{"chat":{"entitlement":50,"remaining":42}},
            "monthly_quotas":{"chat":50,"completions":2000},
            "limited_user_quotas":{"chat":25,"completions":2001}}""")
        assertEquals(8.0, mergeCopilotQuota(emptyList(), snapshot, now).single().used!!, 0.0)
        snapshot.remove("quota_snapshots")
        snapshot.put("limited_user_reset_date", "2026-02-01")
        assertTrue(mergeCopilotQuota(emptyList(), snapshot, now).isEmpty())
    }

    @Test fun summaryRecoversEmptyMonthlyAndDailyReportsWithoutNeedingSnapshotAccess() = runBlocking {
        val adapter = CopilotAdapter(clock) { path, _ ->
            when {
                path == "/user" -> user
                path == "/copilot_internal/user" -> throw HttpFailure(403)
                "/ai_credit/" in path -> report(today).put("usageItems", JSONArray())
                "/usage/summary" in path -> report(today).put("usageItems", JSONArray("""[
                    {"product":"Copilot","sku":"copilot_ai_unit","unitType":"ai-units","grossQuantity":42},
                    {"product":"Actions","unitType":"minutes","grossQuantity":300}
                ]"""))
                else -> error(path)
            }
        }
        val result = adapter.fetch(credential) as FetchResult.Success
        assertEquals(42.0, result.reading.primary!!.used!!, 0.0)
        assertNull(result.reading.primary!!.capacity)
        var daily: Map<String, Double>? = null
        adapter.importHistory(credential, listOf(today)) { _, values, _ -> daily = values; true }
        assertEquals(mapOf(credits to 42.0), daily)
    }

    @Test fun premiumRequestsAndAccountQuotaUseTheSameWindow() = runBlocking {
        val adapter = CopilotAdapter(clock) { path, _ ->
            when {
                path == "/user" -> user
                path == "/copilot_internal/user" -> JSONObject("""{"copilot_plan":"individual",
                    "quota_reset_date":"2026-04-01","quota_snapshots":{
                    "premium_interactions":{"entitlement":300,"remaining":260},
                    "chat":{"unlimited":true,"entitlement":500,"remaining":500}}}""")
                "/premium_request/" in path -> JSONObject("""{"usageItems":[{"product":"Copilot",
                    "sku":"Copilot Premium Request","unitType":"requests","grossQuantity":40}]}""")
                else -> JSONObject("""{"usageItems":[]}""")
            }
        }
        val reading = (adapter.fetch(credential) as FetchResult.Success).reading
        val quota = reading.allowances.single()
        assertEquals("requests", quota.unit)
        assertEquals(260.0, quota.left!!, 0.0)
        assertEquals(40.0, quota.used!!, 0.0)
        assertEquals(Instant.parse("2026-04-01T00:00:00Z"), quota.resetsAt)
    }

    @Test fun ignoresContradictoryLegacyRequestQuotaAndRetriesOldEmptyCache() {
        val usage = copilotAllowances(report(today), now)
        val snapshot = JSONObject("""{"token_based_billing":true,"quota_snapshots":{
            "premium_interactions":{"entitlement":1500,"remaining":1500,"percent_remaining":100}}}""")
        assertEquals(usage, mergeCopilotQuota(usage, snapshot, now))
        snapshot.getJSONObject("quota_snapshots").getJSONObject("premium_interactions").put("percent_remaining", 75)
        val quota = mergeCopilotQuota(usage, snapshot, now).last()
        assertEquals(.75, quota.fractionLeft!!, 0.0)
        assertNull(quota.capacity)
        val cache = JSONObject("""{"2026-03-01":{"checked":123,"values":{}}}""")
        assertTrue(decodeDailyReports(cache).isEmpty())
    }

    @Test fun snapshotRecoversCreditUsageWhenBillingIsEmptyWithoutDoublingReportedCredits() {
        val snapshot = JSONObject("""{"token_based_billing":true,"quota_snapshots":{
            "premium_interactions":{"credits_used":24,"percent_remaining":70}}}""")
        val recovered = mergeCopilotQuota(emptyList(), snapshot, now)
        assertEquals(24.0, recovered.first().used!!, 0.0)
        assertEquals(.70, recovered.last().fractionLeft!!, 0.0)
        val billing = copilotAllowances(report(today), now)
        val merged = mergeCopilotQuota(billing, snapshot, now)
        assertEquals(5.0, merged.single { it.id == "total" }.used!!, 0.0)
    }

    @Test fun interruptedFallbackDoesNotCacheEmptyDay() = runBlocking {
        val adapter = CopilotAdapter(clock) { path, _ ->
            when {
                path == "/user" -> user
                "/ai_credit/" in path -> report(today).put("usageItems", JSONArray())
                else -> throw HttpFailure(503)
            }
        }
        try {
            adapter.importHistory(credential, listOf(today)) { _, _, _ -> error("Unexpected save") }
            fail("Expected a retryable failure")
        } catch (failure: HttpFailure) {
            assertEquals(503, failure.code)
        }
    }

    @Test fun emptyMonthStillAllowsHistoryAndIdentityChangesStopTheImport() = runBlocking {
        var dailyCalls = 0
        val adapter = CopilotAdapter(clock) { path, _ ->
            when {
                path == "/user" -> user
                path == "/copilot_internal/user" -> throw HttpFailure(404)
                path.endsWith("month=3") -> JSONObject("""{"usageItems":[]}""")
                else -> report(today.minusDays((dailyCalls++).toLong()))
            }
        }
        val result = adapter.fetch(StoredCredential("test")) as FetchResult.Success
        assertTrue(result.reading.allowances.isEmpty())
        assertTrue(StoredCredential("test").matchesBurnAccount(Provider.COPILOT, result.credential!!))
        assertTrue(credential.matchesBurnAccount(Provider.COPILOT, StoredCredential("rotated", accountId = "123")))
        assertFalse(credential.matchesBurnAccount(Provider.COPILOT, StoredCredential("other", accountId = "456")))
        adapter.importHistory(credential, account.pendingCopilotDates(now)) { _, _, _ -> false }
        assertEquals(1, dailyCalls)
    }
}
