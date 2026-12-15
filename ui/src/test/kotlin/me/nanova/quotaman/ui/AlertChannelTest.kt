package me.nanova.quotaman.ui

import me.nanova.quotaman.domain.AlertPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertChannelTest {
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
