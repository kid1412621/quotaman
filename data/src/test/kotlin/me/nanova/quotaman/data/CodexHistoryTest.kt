package me.nanova.quotaman.data

import java.time.Instant
import java.time.Clock
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CodexHistoryTest {
    private val zone = ZoneOffset.ofHours(8)
    private val today = LocalDate.parse("2026-12-13")
    private val midnight = today.atStartOfDay().toInstant(zone)

    @Test fun modelSharesCombineSpeedsAndUseOnlyThatDaysReportedWeights() {
        val usage = readCodexModels(Response(200, """
            {"group_by":"day","units":"percent","data":[
                {"date":"2026-12-12","models":[{"model":"other","credits":88}]},
                {"date":"2026-12-13","models":[
                    {"model":"astra","speed":"standard","credits":12},
                    {"model":"astra","speed":"fast","credits":3},
                    {"model":"image","credits":5},{"model":"unused","credits":0},
                    {"model":"invalid","credits":-1},{"model":null,"credits":8}
                ]}
            ]}
        """), percentages = true)
        val turns = readCodexModels(Response(200, """
            {"group_by":"day","data":[{"date":"2026-12-13","models":[
                {"model":"astra","turns":13,"credits":0},{"model":"astra","text_total_tokens":900},
                {"model":"sol","turns":1},{"model":"invalid","turns":0.5}
            ]}]}
        """), percentages = false)
        val history = CodexModelHistory(usage, turns)
        assertEquals(listOf(
            CodexModelUsage("astra", 0.75, 13),
            CodexModelUsage("image", 0.25, null),
            CodexModelUsage("sol", null, 1),
        ), history.rows(today))
        val account = Account(AccountStatus.CONNECTED, codexModels = history)
            .refreshed(quota(8, 12, 7), zone, mapOf(today to 456L))
        val state = MonitorState(false, emptyMap(), mapOf(Provider.CODEX to account), emptySet(), emptyMap())
        assertEquals(listOf(
            ModelBurn(Provider.CODEX, "astra", 423.0, 13.0 / 14),
            ModelBurn(Provider.CODEX, "sol", 33.0, 1.0 / 14),
        ), state.modelBurn(listOf(Provider.CODEX), today))
        assertTrue(state.modelBurn(listOf(Provider.CODEX), today.minusDays(1)).isEmpty())
    }

    @Test fun failedOrEmptyReportsPreserveCachedMetricsIndependently() {
        val weights = mapOf("a" to 42.0)
        val history = CodexModelHistory(mapOf(today to weights, today.minusDays(91) to weights),
            mapOf(today to mapOf("a" to 2.0)))
        for (response in listOf(null, Response(403, ""), Response(200, "bad json"),
            Response(200, """{"group_by":"day","units":"credits","data":[{"date":"2026-12-13","models":[{"model":"a","credits":4}]}]}"""),
            Response(200, """{"group_by":"day","units":"percent","data":[{"date":"2026-12-13","models":[{"model":"a","credits":0}]}]}"""),
        )) {
            val update = CodexModelHistory(readCodexModels(response, true), mapOf(today to mapOf("a" to 4.0)))
            val refreshed = history.updated(update, today).updated(update, today)
            assertEquals(mapOf(today to weights), refreshed.usage)
            assertEquals(listOf(CodexModelUsage("a", 1.0, 4)), refreshed.rows(today))
        }
    }

    @Test fun quotaProfileAndTurnsSurviveAnUnavailableBreakdown() = runBlocking {
        val clock = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC)
        val adapter = CodexAdapter(clock) { url, _, _, credential, _, _, revalidate ->
            assertEquals("access", credential?.accessToken)
            when {
                url.endsWith("/wham/usage") -> Response(200, """{"rate_limit":{"primary_window":{"used_percent":25}}}""")
                url.endsWith("/profiles/me") -> Response(200, """{"stats":{"daily_usage_buckets":[{"start_date":"2026-12-13","tokens":123}]}}""")
                url.contains("daily-token-usage-breakdown") -> {
                    assertTrue(revalidate && url.contains("end_date=2026-12-13") && url.contains("units=percent"))
                    throw IOException()
                }
                url.contains("daily-workspace-usage-counts") -> {
                    assertTrue(revalidate && url.contains("end_date=2026-12-14") && url.contains("workspace_user=true"))
                    Response(200, """{"group_by":"day","data":[{"date":"2026-12-13","models":[{"model":"a","turns":3}]}]}""")
                }
                else -> error(url)
            }
        }
        val result = adapter.fetch(StoredCredential("access")) as FetchResult.Success
        assertEquals(75.0, result.reading.allowances.single().remainingPercent!!, 0.0)
        assertEquals(mapOf(today to 123L), result.dailyTokens)
        assertEquals(listOf(CodexModelUsage("a", null, 3)), result.codexModels.rows(today))
    }

    private fun quota(hour: Long, resetHour: Long, used: Int) = readCodexUsage(JSONObject("""
        {"rate_limit":{"primary_window":{"used_percent":$used,"limit_window_seconds":18000,
        "reset_at":${midnight.plusSeconds(resetHour * 3600).epochSecond}}}}
    """), midnight.plusSeconds(hour * 3600))

    @Test fun dailyCalendarKeepsMissingDatesBlankWhileOverallSumsReportedTokens() {
        val tokens = readCodexDailyTokens(JSONObject("""
            {"stats":{"daily_usage_buckets":[{"start_date":"2026-12-12","tokens":123}]}}
        """))
        val account = Account(AccountStatus.CONNECTED, quota(8, 12, 7))
            .refreshed(quota(9, 12, 20), zone, tokens)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.CODEX to account), emptySet(), emptyMap())
        val charts = state.calendarSeries(Provider.CODEX, today.minusDays(1), today)
        assertEquals(dailyTokensBurnKey, charts.single().key)
        assertEquals(listOf(123.0, null), charts.selectedBurnSeries("codex/primary:%").values)
        val fallback = state.calendarSeries(Provider.CODEX, today, today)
        assertEquals("codex/primary:%", fallback.single().key)
        assertEquals(13.0, fallback.single().values.single()!!, 1e-6)
        val overall = state.combinedBurn(state.monitoredProviders, today.minusDays(1), today)
        assertEquals("tokens", overall.selectedBurnSeries(null).key)
        assertEquals(listOf(123.0, null), overall.selectedBurnSeries(null).values)

        val updated = account.refreshed(quota(10, 12, 23), zone, mapOf(today to 0L))
        val later = state.copy(accounts = mapOf(Provider.CODEX to updated)).calendarSeries(Provider.CODEX, today, today)
        assertEquals(dailyTokensBurnKey, later.single().key)
        assertEquals(0.0, later.single().values.single()!!, 0.0)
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
