package me.nanova.quotaman.ui

import me.nanova.quotaman.domain.AlertPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertChannelTest {
    @Test fun enablingOnlyResetAfterAllOffRegistersOnlyReset() {
        val off = AlertPreferences()
        assertTrue(AlertChannel.activeFor(listOf(off)).isEmpty())
        val reset = AlertChannel.RESET.setEnabled(off, true)
        assertEquals(listOf("quota_resets"), AlertChannel.activeFor(listOf(off, reset)).map { it.id })
    }

    @Test fun sharedCategoriesRemainUntilTheLastAccountDisablesThem() {
        val quota = AlertPreferences(lowQuota = true)
        val both = quota.copy(resetReminder = true)
        assertEquals(AlertChannel.entries, AlertChannel.activeFor(listOf(quota, both)))
        assertEquals(listOf(AlertChannel.QUOTA), AlertChannel.activeFor(listOf(quota, quota)))
        assertTrue(AlertChannel.activeFor(emptyList()).isEmpty())
    }

    @Test fun resetReminderKeepsItsChannelAndAccountPreferenceIndependent() {
        val reset = AlertChannel.RESET
        assertEquals("quota_resets", reset.id)
        assertEquals("Reset reminder", reset.label)
        val reminders = reset.setEnabled(AlertPreferences(), true)
        assertEquals(AlertPreferences(resetReminder = true), reminders)
        assertTrue(reset.enabledFor(reminders))
        assertFalse(AlertChannel.QUOTA.enabledFor(reminders))
        val both = AlertChannel.QUOTA.setEnabled(reminders, true)
        assertEquals(AlertPreferences(lowQuota = true), reset.setEnabled(both, false))
    }
}
