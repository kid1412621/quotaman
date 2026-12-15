package me.nanova.quotaman.ui

import android.app.NotificationManager
import me.nanova.quotaman.domain.AlertPreferences

// IDs persist across upgrades, including the user's Android notification settings.
enum class AlertChannel(val id: String, val label: String) {
    QUOTA("quota_alerts", "Quota alert"),
    RESET("quota_resets", "Reset reminder");

    fun enabledFor(alerts: AlertPreferences): Boolean = when (this) {
        QUOTA -> alerts.lowQuota
        RESET -> alerts.resetReminder
    }

    fun setEnabled(alerts: AlertPreferences, enabled: Boolean): AlertPreferences = when (this) {
        QUOTA -> alerts.copy(lowQuota = enabled)
        RESET -> alerts.copy(resetReminder = enabled)
    }

    fun isBlocked(manager: NotificationManager): Boolean =
        manager.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE

    companion object {
        fun activeFor(accounts: Collection<AlertPreferences>): List<AlertChannel> =
            entries.filter { channel -> accounts.any(channel::enabledFor) }
    }
}
