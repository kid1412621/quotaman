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
            val adapter = CopilotAdapter(clock, "") { path, _ ->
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
        val adapter = CopilotAdapter(clock, "") { path, _ ->
            if (path == "/user") user else {
                val date = dates[calls++]
                assertEquals("/users/test-user/settings/billing/ai_credit/usage?year=${date.year}&month=${date.monthValue}&day=${date.dayOfMonth}", path)
                if (calls == 4) throw IOException("offline")
                report(date)
            }
        }
        try {
            adapter.importHistory(credential, dates) { date, values ->
                saved = saved.withCopilotReport(date, values, now)
                true
            }
            fail("Expected a network interruption")
        } catch (_: IOException) {
            val restored = decodeDailyReports(JSONObject(encodeDailyReports(saved.dailyReports).toString()))
            assertEquals(saved.dailyReports, restored)
            assertEquals(dates.drop(3), account.copy(dailyReports = restored).pendingCopilotDates(now))
            assertEquals(mapOf(credits to 5.0, tokens to 20.0, "billed:AI credits" to 2.0,
                "discounted:AI credits" to 3.0), restored.getValue(today).values)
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
        assertEquals(listOf(null, 0.0, 20.0), combined.first().values)
        assertEquals(listOf(null, 1.0, 1.0), combined.last().values)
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
        val adapter = CopilotAdapter(clock, "") { path, _ ->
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
        adapter.importHistory(credential, dates) { date, values ->
            saved = saved.withCopilotReport(date, values, now)
            true
        }
        assertEquals(91, index)
        assertEquals(dates.subList(1, 3), saved.pendingCopilotDates(now))
        assertEquals(20.0, saved.dailyReports.getValue(dates.last()).values.getValue(tokens), 0.0)
    }

    @Test fun emptyMonthStillAllowsHistoryAndIdentityChangesStopTheImport() = runBlocking {
        var dailyCalls = 0
        val adapter = CopilotAdapter(clock, "") { path, _ ->
            when {
                path == "/user" -> user
                path.endsWith("month=3") -> JSONObject("""{"usageItems":[]}""")
                else -> report(today.minusDays((dailyCalls++).toLong()))
            }
        }
        val result = adapter.fetch(StoredCredential("test")) as FetchResult.Success
        assertTrue(result.reading.allowances.isEmpty())
        assertTrue(StoredCredential("test").matchesBurnAccount(Provider.COPILOT, result.credential!!))
        assertTrue(credential.matchesBurnAccount(Provider.COPILOT, StoredCredential("rotated", accountId = "123")))
        assertFalse(credential.matchesBurnAccount(Provider.COPILOT, StoredCredential("other", accountId = "456")))
        adapter.importHistory(credential, account.pendingCopilotDates(now)) { _, _ -> false }
        assertEquals(1, dailyCalls)
    }
}
