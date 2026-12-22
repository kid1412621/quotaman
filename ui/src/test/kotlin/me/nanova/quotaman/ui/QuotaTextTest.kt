package me.nanova.quotaman.ui

import java.util.Locale
import java.time.Instant
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.CopilotMetric
import me.nanova.quotaman.domain.UsageKind
import me.nanova.quotaman.domain.QuotaValueMode
import me.nanova.quotaman.domain.burnKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaTextTest {
    @Test fun cachedValuesRemainVisibleAsRefreshesFail() {
        val now = Instant.parse("2026-01-01T12:00:00Z")
        val reading = Reading(listOf(Allowance("session", "Session", "%", remainingPercent = 75.0)), now.minusSeconds(3600))
        val first = Account(AccountStatus.CONNECTED, reading).refreshFailed()
        val second = first.refreshFailed(AccountStatus.METRICS_UNAVAILABLE)
        for (account in listOf(first, second)) {
            assertEquals("Cached · updated 1 hr ago", account.refreshSummary(now, 30))
            assertEquals("75% · Cached", widgetTrailingValue("75%", account, true, false))
        }
        val third = second.refreshFailed()
        assertEquals("Updates delayed · Cached · updated 1 hr ago", third.refreshSummary(now, 30))
        assertEquals("75% · Delayed", widgetTrailingValue("75%", third, true, false))
        assertEquals("Refresh failed", Account(AccountStatus.REFRESH_FAILED).refreshSummary(now, 30))
    }

    @Test fun staleAllowanceDropsTheHealthyTag() {
        assertEquals("Stale", allowanceStatusTag(QuotaStatus.AVAILABLE, stale = true))
        assertEquals("Available", allowanceStatusTag(QuotaStatus.AVAILABLE, stale = false))
        assertEquals("Low quota", allowanceStatusTag(QuotaStatus.LOW, stale = true))
        assertEquals("Exhausted", allowanceStatusTag(QuotaStatus.EXHAUSTED, stale = true))
        assertNull(allowanceStatusTag(QuotaStatus.UNKNOWN, stale = true))
        assertEquals("Sign-in expired", widgetTrailingValue("75%", Account(AccountStatus.SIGN_IN_EXPIRED), stale = true, demo = false))
        assertEquals("75% · Stale", widgetTrailingValue("75%", Account(AccountStatus.CONNECTED), stale = true, demo = false))
        assertEquals("75%", widgetTrailingValue("75%", Account(AccountStatus.SIGN_IN_EXPIRED), stale = true, demo = true))
    }

    @Test fun copilotFreeDistinguishesMissingReadingsFromMeasuredZero() {
        assertTrue(copilotBurnNote("Free", false, null, true).contains("baseline"))
        assertTrue(copilotBurnNote("Free", false, null, false).contains("blank day"))
        assertTrue(copilotBurnNote("Free", false, 0.0, true).contains("Zero means"))
        assertTrue(copilotBurnNote("Free", false, 1.5, true).contains("before the first reading"))
    }

    @Test fun copilotBurnRespectsReportedDaysAndOtherPlans() {
        assertTrue(copilotBurnNote("Free", true, 0.0, false).contains("UTC"))
        assertTrue(copilotBurnNote("Pro", false, null, true).contains("GitHub reports"))
    }

    @Test fun copilotBreakdownPreservesFractionalBalancesAndCachedHistory() {
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val chat = Allowance("copilot_chat", "Copilot Chat", "chats", remaining = 198.5, capacity = 200.0)
            assertEquals("copilot_chat:chats", chat.burnKey)
            assertEquals("99.25%", chat.valueText())
            assertEquals("0.75%", chat.valueText(QuotaValueMode.USED))
            assertEquals("1.5 used · 198.5 remaining · 200 total", chat.quotaBreakdown())
            assertEquals("99.25% remaining · Reset unavailable", chat.widgetSummary(Instant.EPOCH, AppSettings()))
            assertEquals("0.75% used · Reset unavailable", chat.widgetSummary(Instant.EPOCH,
                AppSettings(quotaValueMode = QuotaValueMode.USED)))
            assertNull(chat.copy(capacity = null).quotaBreakdown())
            val completions = Allowance("copilot_completions", "Code completions", "completions",
                remaining = 2000.0, capacity = 2000.0)
            assertEquals("100%", completions.valueText())
            assertEquals("0%", completions.valueText(QuotaValueMode.USED))
            assertEquals("0 used · 2,000 remaining · 2,000 total", completions.quotaBreakdown())
            val requests = CopilotMetric.REQUESTS.window.copy(used = 30.0)
            assertEquals("30 requests", requests.valueText())
            assertEquals("90%", requests.copy(capacity = 300.0, kind = UsageKind.INCLUDED).valueText())
            assertEquals("245 AI credits", CopilotMetric.CREDITS.window.copy(used = 245.0).valueText())
            assertEquals("100 tokens", CopilotMetric.TOKENS.window.copy(used = 100.0).valueText())
        } finally {
            Locale.setDefault(locale)
        }
    }
}
