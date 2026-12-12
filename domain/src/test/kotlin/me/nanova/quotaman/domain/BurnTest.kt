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

    @Test fun widgetAndDetailShareTheSameDaysAndKeepDemoSeparate() {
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
}
