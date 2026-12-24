package me.nanova.quotaman.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BurnCalendarTest {
    @Test fun burnLinksTargetRowsAcrossWidthsAndWhenProvidersAreCollapsed() {
        val providers = listOf(Provider.CODEX, Provider.ANTIGRAVITY, Provider.COPILOT, Provider.GROK)
        val models = MonitorLink.Burn(null, "models")
        val grok = MonitorLink.Burn(Provider.GROK)
        assertEquals(5, burnTargetIndex(grok, providers.chunked(1), true))
        assertEquals(3, burnTargetIndex(grok, providers.chunked(2), true))
        assertEquals(2, burnTargetIndex(grok, providers.chunked(4), true))
        assertEquals(6, burnTargetIndex(models, providers.chunked(1), true))
        assertEquals(4, burnTargetIndex(models, providers.chunked(2), true))
        assertEquals(2, burnTargetIndex(models, providers.chunked(2), false))
        assertEquals(1, burnTargetIndex(models, listOf(listOf(Provider.CODEX)), false))
        assertEquals(0, burnTargetIndex(MonitorLink.Burn(null), providers.chunked(2), true))
    }

    private val grid = IntSize(390, 210)

    @Test fun daysRunDownEachWeekThenAcross() {
        for (day in 0..90) {
            val center = Offset((day / 7) * 30f + 15, (day % 7) * 30f + 15)
            assertEquals(day, grid.burnDayAt(center, 90))
        }
    }

    @Test fun draggingOutsideOrPastTodayDoesNotWrapToAnotherDay() {
        assertNull(grid.burnDayAt(Offset(-1f, 15f), 90))
        assertNull(grid.burnDayAt(Offset(45f, -1f), 90))
        assertNull(grid.burnDayAt(Offset(390f, 15f), 90))
        assertNull(grid.burnDayAt(Offset(15f, 210f), 90))
        assertEquals(84, grid.burnDayAt(Offset(375f, 15f), 84))
        assertNull(grid.burnDayAt(Offset(375f, 45f), 84))
    }

    @Test fun cachedGrokCanUnlinkButCannotStartBillingLink() {
        val offline = Account(AccountStatus.REFRESH_FAILED)
        assertEquals(GrokBillingAction.NONE, grokBillingAction(offline, needsHelp = true))
        assertEquals(GrokBillingAction.MANAGE, grokBillingAction(offline.copy(grokBillingLinked = true), needsHelp = true))
        val online = Account(AccountStatus.CONNECTED)
        assertEquals(GrokBillingAction.LINK, grokBillingAction(online, needsHelp = true))
        assertEquals(GrokBillingAction.NONE, grokBillingAction(online, needsHelp = false))
        assertEquals(GrokBillingAction.NONE, grokBillingAction(Account(AccountStatus.SIGN_IN_EXPIRED), needsHelp = true))
        val cached = Account(AccountStatus.REFRESH_FAILED, grokBillingLinked = true)
        assertEquals(GrokBillingAction.MANAGE, grokBillingAction(cached, needsHelp = true))
        assertEquals(false, canLinkGrokBilling(cached))
        assertEquals(true, canLinkGrokBilling(online))
    }
}
