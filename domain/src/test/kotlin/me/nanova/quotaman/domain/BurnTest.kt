package me.nanova.quotaman.domain

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class BurnTest {
    private val zone = ZoneOffset.ofHours(8)
    private val start = Instant.parse("2026-12-12T15:50:00Z")
    private val day = start.atZone(zone).toLocalDate().plusDays(1)
    private fun snapshot(minutes: Long, left: Double, tokens: Double) = Reading(
        listOf(
            Allowance("short", "Session", "%", remainingPercent = left, resetsAt = start.plusSeconds(3600)),
            Allowance("weekly", "Weekly", "%", remainingPercent = 60.0),
            Allowance("count", "Input and output", "tokens", used = tokens),
        ),
        start.plusSeconds(minutes * 60),
    )
    private val account = Account(AccountStatus.CONNECTED, snapshot(0, 90.0, 120.0))

    @Test fun grokCalendarUsesOneDailySeriesAndPreservesActivityOnQuotaOnlyDays() {
        val yesterday = day.minusDays(1)
        val grok = Account(AccountStatus.CONNECTED, Reading(
            listOf(Allowance("build", "Weekly limit", "%", remainingPercent = 80.0)), start
        ), burn = mapOf(day to mapOf("build:%" to 20.0)))
        fun monitor(account: Account) =
            MonitorState(false, emptyMap(), mapOf(Provider.GROK to account), emptySet(), emptyMap())
        assertEquals("build:%", monitor(grok).calendarSeries(Provider.GROK, yesterday, day).single().key)
        val state = monitor(grok.withGrokTokens(mapOf(yesterday to 120L), day))
        val display = state.calendarSeries(Provider.GROK, yesterday, day)
        assertEquals(dailyTokensBurnKey, display.selectedBurnSeries("build:%").key)
        assertEquals(listOf(120.0, null), display.single().values)
        val overall = state.combinedBurn(listOf(Provider.GROK), yesterday, day)
        assertEquals(listOf(120.0, null), overall.single().values)
        assertEquals("build:%", state.calendarSeries(Provider.GROK, day, day).single().key)
        val zero = monitor(grok.withGrokTokens(mapOf(day to 0L), day))
        assertEquals(listOf(0.0), zero.calendarSeries(Provider.GROK, day, day).single().values)
    }

    @Test fun localDayAndWindowsStaySeparate() {
        val next = account.refreshed(snapshot(15, 75.0, 300.0), zone)
            .refreshed(snapshot(30, 70.0, 500.0), zone)
        val row = next.burn.getValue(day)
        assertEquals(20.0, row.getValue("short:%"), 1e-6)
        assertEquals(0.0, row.getValue("weekly:%"), 1e-6)
        assertEquals(380.0, row.getValue("count:tokens"), 1e-6)
    }

    @Test fun resetAndCounterDecreaseAreNotZeroUsage() {
        val row = account.refreshed(snapshot(60, 50.0, 1.0), zone).burn.getValue(day)
        assertEquals(setOf("weekly:%"), row.keys)
    }

    @Test fun firstSampleGapsAndDuplicateTimestampsDoNotCount() {
        assertTrue(account.copy(reading = null).refreshed(snapshot(1, 10.0, 500.0), zone).burn.isEmpty())
        assertTrue(account.refreshed(snapshot(0, 10.0, 500.0), zone).burn.isEmpty())
        assertTrue(account.refreshed(snapshot(1500, 10.0, 500.0), zone).burn.isEmpty())
    }

    @Test fun historyIsBounded() {
        val previous = account.copy(burn = mapOf(day.minusDays(91) to mapOf("weekly:%" to 1.0)))
        assertEquals(setOf(day), previous.refreshed(snapshot(15, 80.0, 130.0), zone).burn.keys)
    }

    @Test fun profileHistoryMergesCorrectionsWithoutDuplicatingOrErasingLocalQuota() {
        val first = account.refreshed(snapshot(15, 75.0, 300.0), zone,
            mapOf(day.minusDays(1) to 42L, day to 100L, day.minusDays(91) to 5L, day.plusDays(1) to 7L))
        val corrected = first.refreshed(snapshot(30, 70.0, 500.0), zone, mapOf(day to 125L))
            .refreshed(snapshot(45, 70.0, 500.0), zone)
        assertEquals(setOf(day.minusDays(1), day), corrected.burn.keys)
        assertEquals(125.0, corrected.burn.getValue(day).getValue("profile:tokens"), 0.0)
        assertEquals(42.0, corrected.burn.getValue(day.minusDays(1)).getValue("profile:tokens"), 0.0)
        assertEquals(20.0, corrected.burn.getValue(day).getValue("short:%"), 1e-6)
    }

    @Test fun sameDayResetCapturesUsageSinceNewCycleOnce() {
        val after = snapshot(75, 96.0, 120.0)
        val reading = after.copy(allowances = after.allowances.map { it.copy(resetsAt = start.plusSeconds(21600)) })
        val saved = account.refreshed(reading, zone).refreshed(reading.copy(fetchedAt = start.plusSeconds(5000)), zone)
        assertEquals(4.0, saved.burn.getValue(day).getValue("short:%"), 1e-6)
    }

    @Test fun combinedCountsOnlyReportedTokens() {
        val codex = account.copy(burn = mapOf(
            day to mapOf("profile:tokens" to 20.0, "short:%" to 30.0, "weekly:%" to 8.0),
            day.minusDays(1) to mapOf("profile:tokens" to 0.0)))
        val copilot = account.copy(burn = mapOf(day to mapOf("count:tokens" to 70.0)))
        val claude = account.copy(burn = mapOf(day to mapOf("weekly:%" to 4.0)),
            reading = account.reading!!.copy(allowances = account.reading.allowances.take(2)))
        val accounts = mapOf(Provider.CODEX to codex, Provider.COPILOT to copilot, Provider.CLAUDE to claude)
        val state = MonitorState(false, emptyMap(), accounts, emptySet(), emptyMap())
        val total = state.combinedBurn(Provider.entries, day.minusDays(2), day)
        assertEquals(listOf(null, 0.0, 90.0), total.single().values)
        assertEquals(2, total.single().sources.size)
        assertEquals(20.0, state.combinedBurn(listOf(Provider.CODEX), day, day).single().values.single()!!, 0.0)
        assertTrue(state.combinedBurn(listOf(Provider.CLAUDE), day, day).isEmpty())
    }

    @Test fun resizedCalendarAdaptsToBothAxes() {
        val tall = burnLayout(200f, 280f)
        val wide = burnLayout(344f, 180f)
        assertTrue(wide.sidePanel)
        assertFalse(tall.sidePanel)
        val minimum = burnLayout(150f, 128f)
        assertEquals(6, minimum.columns)
        assertTrue(minimum.stackedSummary)
        assertFalse(burnLayout(360f, 280f).stackedSummary)
        assertTrue(wide.stackedSummary)
        assertEquals(1, minimum.rows)
        assertEquals(20f, minimum.cellSize)
        assertTrue(burnLayout(360f, 310f).cellSize > minimum.cellSize)
        assertEquals(day.minusDays(5), minimum.startDate(day))
        assertEquals(13, burnLayout(700f, 170f).columns)
        assertEquals(7, tall.rows)
        assertEquals(1, tall.startDate(day).dayOfWeek.value)
        for (layout in listOf(tall, wide, minimum, burnLayout(200f, 210f))) {
            val last = (day.toEpochDay() - layout.startDate(day).toEpochDay()).toInt()
            assertEquals(layout.columns - 1, layout.column(last))
            assertEquals(if (layout.rows == 7) day.dayOfWeek.value - 1 else layout.rows - 1, layout.row(last))
            val cells = (0..last).map { layout.column(it) to layout.row(it) }
            assertEquals(cells.size, cells.distinct().size)
            assertTrue(cells.all { (x, y) -> x in 0 until layout.columns && y in 0 until layout.rows })
        }
    }

    @Test fun widgetReservesRoomForControlsSummaryAndCalendar() {
        for (width in 150..450) {
            for (height in 128..300) {
                val layout = burnLayout(width.toFloat(), height.toFloat())
                val contentHeight = height - 2 * layout.padding
                assertTrue(layout.chartWidth + layout.panelWidth <= width - 2 * layout.padding + .001f)
                if (layout.sidePanel) {
                    assertTrue(layout.chartHeight <= contentHeight + .001f)
                    assertTrue(BURN_CONTROL_DP * 2 + layout.summaryHeight <= contentHeight)
                } else {
                    assertTrue(layout.chartHeight + BURN_CONTROL_DP + layout.summaryHeight <= contentHeight + .001f)
                }
            }
        }
    }

    @Test fun burnKeepsAllMeasurableWindowsIndependentOfTheQuotaPreview() {
        val provider = Provider.CLAUDE
        val live = account.refreshed(snapshot(15, 80.0, 130.0), zone)
        val state = MonitorState(false, emptyMap(), mapOf(provider to live), emptySet(), emptyMap(),
            appWindows = mapOf(provider to setOf("short")))
        assertEquals("short", state.previews(provider).single().id)
        val windows = state.providerBurn(provider, day, day).associateBy { it.key }
        assertEquals(setOf("short:%", "weekly:%", "count:tokens"), windows.keys)
        assertEquals(10.0, windows.getValue("short:%").values.single()!!, 1e-6)
        assertEquals(0.0, windows.getValue("weekly:%").values.single()!!, 0.0)
        assertEquals(10.0, windows.getValue("count:tokens").values.single()!!, 0.0)
    }

    @Test fun anAccountWithoutACounterHasQuotaButNoBurnSeries() {
        val balance = Allowance("credits", "Credits", "credits", remaining = 5.0)
        val live = account.copy(reading = Reading(listOf(balance), start))
        val state = MonitorState(false, emptyMap(), mapOf(Provider.GROK to live), emptySet(), emptyMap())
        assertEquals(listOf(balance), state.previews(Provider.GROK))
        assertTrue(state.providerBurn(Provider.GROK, day, day).isEmpty())
        assertTrue(state.combinedBurn(state.monitoredProviders, day, day).isEmpty())
    }

    @Test fun overallDemoTokensIncludeDaysOffAcrossProvidersThatReportTokens() {
        val samples = Provider.entries.associateWith { snapshot(0, 90.0, 120.0) }
        val state = MonitorState(true, samples, emptyMap(), emptySet(), emptyMap())
        val tokens = state.combinedBurn(state.monitoredProviders, day.minusDays(90), day).single()
        assertEquals("tokens", tokens.key)
        assertTrue(tokens.values.distinct().size > 1)
        assertTrue(tokens.sources.values.all { days -> 0.0 in days && days.any { it != null && it > 0.0 } })
    }

    @Test fun widgetAndBurnPageShareTheSameDaysAndKeepDemoSeparate() {
        val provider = Provider.CODEX
        val live = account.refreshed(snapshot(15, 80.0, 130.0), zone)
        val state = MonitorState(false, emptyMap(), mapOf(provider to live), setOf(provider), emptyMap())
        val window = live.reading!!.burnWindows.last()
        assertEquals(listOf(null, 10.0), state.burnValues(provider, window, day.minusDays(1), day))
        val demo = state.copy(demo = true)
        val compact = demo.burnValues(provider, window, day.minusDays(42), day)
        assertEquals(compact, demo.burnValues(provider, window, day.minusDays(84), day).takeLast(43))
        assertFalse(compact.contains(null))
    }

    @Test fun modelBurnEstimatesEachCodexDayByTurnsThenRanksAllProvidersTogether() {
        val yesterday = day.minusDays(1)
        val first = day.minusDays(2)
        val codex = account.copy(
            burn = mapOf(
                first to mapOf(dailyTokensBurnKey to 45.0),
                yesterday to mapOf(dailyTokensBurnKey to 1_000.0),
                day to mapOf(dailyTokensBurnKey to 80.0),
            ),
            codexModels = CodexModelHistory(
                usage = mapOf(first to mapOf("a" to 100.0)),
                turns = mapOf(
                    first.minusDays(1) to mapOf("missing" to 50.0),
                    yesterday to mapOf("a" to 3.0, "b" to 1.0),
                    day to mapOf("a" to 1.0, "b" to 3.0),
                ),
            ),
        )
        val grok = account.copy(modelTokens = mapOf(day to mapOf("a" to 500.0)))
        val state = MonitorState(false, emptyMap(), mapOf(Provider.CODEX to codex, Provider.GROK to grok),
            emptySet(), emptyMap())
        val rows = state.modelBurn(state.monitoredProviders, first.minusDays(1), day)
        assertEquals(listOf(
            ModelBurn(Provider.CODEX, "a", 770.0, 0.5),
            ModelBurn(Provider.GROK, "a", 500.0),
            ModelBurn(Provider.CODEX, "b", 310.0, 0.5),
            ModelBurn(Provider.CODEX, "All models", 45.0),
        ), rows)
        assertEquals(1_625.0, rows.sumOf { it.tokens }, 0.0)
        assertEquals(80.0, state.modelBurn(listOf(Provider.CODEX), day).sumOf { it.tokens }, 0.0)
        assertTrue(state.copy(demo = true).modelBurn(listOf(Provider.CODEX), first, day).all { it.turnShare == null })
    }

    @Test fun codexRoundingPreservesWholeTokensAndDirectCountsTakePriority() {
        val history = CodexModelHistory(turns = mapOf(day to mapOf("b" to 1.0, "a" to 1.0, "unused" to 0.0)))
        val codex = account.copy(burn = mapOf(day to mapOf(dailyTokensBurnKey to 101.0)), codexModels = history)
        fun rows(source: Account) = MonitorState(false, emptyMap(), mapOf(Provider.CODEX to source), emptySet(), emptyMap())
            .modelBurn(listOf(Provider.CODEX), day)
        assertEquals(listOf(ModelBurn(Provider.CODEX, "a", 51.0, 0.5), ModelBurn(Provider.CODEX, "b", 50.0, 0.5)), rows(codex))
        val empty = CodexModelHistory(turns = mapOf(day to mapOf("zero" to 0.0, "invalid" to -1.0)))
        assertEquals(listOf(ModelBurn(Provider.CODEX, "All models", 101.0)), rows(codex.copy(codexModels = empty)))
        assertEquals(listOf(ModelBurn(Provider.CODEX, "a", 101.0)),
            rows(codex.copy(modelTokens = mapOf(day to mapOf("a" to 101.0)))))
    }

    @Test fun modelBurnRanksProvidersAndKeepsDemoSeparate() {
        val grok = account.copy(modelTokens = mapOf(
            day.minusDays(1) to mapOf("grok-4" to 15.0),
            day to mapOf("grok-4" to 40.0, "cursor-small" to 10.0),
        ))
        val copilot = account.copy(modelTokens = mapOf(day to mapOf("GPT-5" to 70.0)))
        val live = MonitorState(false, emptyMap(), mapOf(Provider.GROK to grok, Provider.COPILOT to copilot), emptySet(), emptyMap())
        val rows = live.modelBurn(live.monitoredProviders, day)
        assertEquals(listOf("GPT-5", "grok-4", "cursor-small"), rows.map { it.model })
        assertEquals(listOf(Provider.COPILOT, Provider.GROK, Provider.GROK), rows.map { it.provider })
        val history = live.modelBurn(live.monitoredProviders, day.minusDays(1), day)
        assertEquals(listOf("GPT-5", "grok-4", "cursor-small"), history.map { it.model })
        assertEquals(55.0, history.first { it.model == "grok-4" }.tokens, 0.0)
        val demo = live.copy(demo = true, samples = mapOf(Provider.GROK to account.reading!!))
        assertTrue(demo.modelBurn(listOf(Provider.GROK), day).all { it.provider == Provider.GROK })
        assertEquals(day, live.latestModelBurnDate(live.monitoredProviders, day.minusDays(2), day))
        val codex = account.copy(burn = mapOf(day.minusDays(1) to mapOf(dailyTokensBurnKey to 30.0), day to mapOf(dailyTokensBurnKey to 120.0)))
        val fallback = MonitorState(false, emptyMap(), mapOf(Provider.CODEX to codex), emptySet(), emptyMap())
        assertEquals(listOf("All models"), fallback.modelBurn(listOf(Provider.CODEX), day).map { it.model })
        assertEquals(150.0, fallback.modelBurn(listOf(Provider.CODEX), day.minusDays(1), day).single().tokens, 0.0)
    }
}
