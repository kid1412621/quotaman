package me.nanova.quotaman.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import me.nanova.quotaman.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CodexHistoryTest {
    private val zone = ZoneOffset.ofHours(8)
    private val today = LocalDate.parse("2026-12-13")
    private val midnight = today.atStartOfDay().toInstant(zone)

    private fun quota(hour: Long, resetHour: Long, used: Int) = readCodexUsage(JSONObject("""
        {"rate_limit":{"primary_window":{"used_percent":$used,"limit_window_seconds":18000,
        "reset_at":${midnight.plusSeconds(resetHour * 3600).epochSecond}}}}
    """), midnight.plusSeconds(hour * 3600))

    @Test fun fiveHourBurnIsAvailableWhileTodaysTokenReportIsMissing() {
        val tokens = readCodexDailyTokens(JSONObject("""
            {"stats":{"daily_usage_buckets":[{"start_date":"2026-12-12","tokens":123}]}}
        """))
        val account = Account(AccountStatus.CONNECTED, quota(8, 12, 7))
            .refreshed(quota(9, 12, 20), zone, tokens)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.CODEX to account), emptySet(), emptyMap())
        val charts = state.providerBurn(Provider.CODEX, today.minusDays(1), today)
        assertEquals("codex/primary:%", charts.selectedBurnSeries(null).key)
        assertEquals(13.0, charts.selectedBurnSeries(null).values.last()!!, 1e-6)
        val quotaOnly = charts.daysWithQuotaOnly()
        assertEquals(setOf(1), quotaOnly.keys)
        assertEquals("5-hour window", quotaOnly.getValue(1).single().first)
        assertEquals(13.0, quotaOnly.getValue(1).single().second, 1e-6)
        assertEquals(listOf(123.0, null), charts.selectedBurnSeries(dailyTokensBurnKey).values)
        val overall = state.combinedBurn(state.monitoredProviders, today.minusDays(1), today)
        assertEquals("activity", overall.selectedBurnSeries(null).key)
        assertEquals(1.0, overall.selectedBurnSeries(null).values.last()!!, 0.0)
        assertNull(overall.selectedBurnSeries("tokens").values.last())

        val updated = account.refreshed(quota(10, 12, 23), zone, mapOf(today to 0L))
        val later = state.copy(accounts = mapOf(Provider.CODEX to updated)).providerBurn(Provider.CODEX, today, today)
        assertEquals(dailyTokensBurnKey, later.selectedBurnSeries(null).key)
        assertTrue(later.daysWithQuotaOnly().isEmpty())
        assertEquals(0.0, later.selectedBurnSeries(null).values.single()!!, 0.0)
        assertEquals(16.0, later.selectedBurnSeries("codex/primary:%").values.single()!!, 1e-6)
    }

    @Test fun distinguishesAReportMissingTodayFromAFailedRefreshAndAcceptsLaterTotalsOnce() {
        val previous = Account(AccountStatus.CONNECTED, quota(8, 12, 7))
        val report = quota(9, 12, 20).withCodexProfile(Response(200, """
            {"stats":{"daily_usage_buckets":[{"start_date":"2026-12-12","tokens":123}]}}
        """))
        assertEquals(TokenReportStatus.RECEIVED, decodeReading(encodeReading(report.reading)).tokenReportStatus)
        val saved = previous.refreshed(report.reading, zone, report.dailyTokens)
        assertNull(saved.burn[today]?.get(dailyTokensBurnKey))
        val failed = quota(10, 12, 22).withCodexProfile(Response(503, ""))
        assertEquals(TokenReportStatus.UNAVAILABLE, failed.reading.tokenReportStatus)
        val afterFailure = saved.refreshed(failed.reading, zone, failed.dailyTokens)
        assertEquals(123.0, afterFailure.burn.getValue(today.minusDays(1)).getValue(dailyTokensBurnKey), 0.0)
        assertEquals(15.0, afterFailure.burn.getValue(today).getValue("codex/primary:%"), 1e-6)
        val later = quota(11, 12, 25).withCodexProfile(Response(200, """
            {"stats":{"daily_usage_buckets":[{"start_date":"2026-12-13T00:00:00Z","tokens":456}]}}
        """))
        val final = afterFailure.refreshed(later.reading, zone, later.dailyTokens)
            .refreshed(later.reading, zone, later.dailyTokens)
        assertEquals(456.0, final.burn.getValue(today).getValue(dailyTokensBurnKey), 0.0)
        assertEquals(18.0, final.burn.getValue(today).getValue("codex/primary:%"), 1e-6)
    }

    @Test fun failedEmptyAndMalformedProfilesPreserveQuotaAndNeverCreateZeroTokens() {
        val reading = quota(9, 12, 20)
        for ((response, status) in listOf(
            null to TokenReportStatus.UNAVAILABLE,
            Response(200, """{"stats":{"daily_usage_buckets":[]}}""") to TokenReportStatus.EMPTY,
            Response(200, "bad json") to TokenReportStatus.UNREADABLE,
            Response(200, """{"stats":{"daily_usage_buckets":[{}]}}""") to TokenReportStatus.UNREADABLE,
        )) {
            val result = reading.withCodexProfile(response)
            assertEquals(status, result.reading.tokenReportStatus)
            assertEquals(reading.allowances, result.reading.allowances)
            assertTrue(result.dailyTokens.isEmpty())
        }
    }

    @Test fun overnightResetCountsOnlyAWindowKnownToHaveStartedToday() {
        val before = decodeReading(encodeReading(quota(-3, -1, 80)))
        assertEquals(18000L, before.allowances.single().windowSeconds)
        val account = Account(AccountStatus.CONNECTED, before)
        val morning = quota(9, 13, 8)
        val saved = account.refreshed(morning, zone).refreshed(quota(10, 13, 11), zone)
        assertEquals(11.0, saved.burn.getValue(today).getValue("codex/primary:%"), 1e-6)
        assertTrue(account.refreshed(quota(1, 4, 12), zone).burn.isEmpty())
        assertTrue(account.refreshed(quota(1, 7, 12), zone).burn.isEmpty())
        val unknown = morning.copy(allowances = morning.allowances.map { it.copy(windowSeconds = null) })
        assertTrue(account.refreshed(unknown, zone).burn.isEmpty())
    }

    @Test fun profileBucketsPreserveZeroAndIgnoreInvalidAndLifetimeTotals() {
        val profile = JSONObject("""{"stats":{"lifetime_tokens":9000,"daily_usage_buckets":[
            {"start_date":"2026-12-12","tokens":4000000000},
            {"start_date":"2026-12-13","tokens":0},
            {"start_date":"invalid","tokens":8},
            {"start_date":"2026-12-10","tokens":-1},
            {"start_date":"2026-12-11","credits":10}
        ]}}""")
        assertEquals(mapOf(LocalDate.parse("2026-12-12") to 4000000000L,
            LocalDate.parse("2026-12-13") to 0L), readCodexDailyTokens(profile))
        assertTrue(readCodexDailyTokens(JSONObject()).isEmpty())
    }

    @Test fun sameWorkspaceDoesNotMergeDifferentCodexUsers() {
        fun credential(user: String, workspace: String, suffix: String): StoredCredential {
            val claims = JSONObject().put("sub", user).toString().toByteArray()
            val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims)
            return StoredCredential("header.$payload.$suffix", accountId = workspace)
        }
        val old = credential("one", "team", "old")
        assertTrue(old.matchesBurnAccount(Provider.CODEX, credential("one", "team", "new")))
        assertFalse(old.matchesBurnAccount(Provider.CODEX, credential("two", "team", "new")))
        assertFalse(old.matchesBurnAccount(Provider.CODEX, credential("one", "other", "new")))
        assertFalse(StoredCredential("").matchesBurnAccount(Provider.GEMINI, StoredCredential("")))
    }
}
