package me.nanova.quotaman.ui

import java.util.Locale
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.QuotaValueMode
import me.nanova.quotaman.domain.burnKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuotaTextTest {
    @Test fun copilotBreakdownPreservesFractionalBalancesAndCachedHistory() {
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val chat = Allowance("copilot_chat", "Copilot Chat", "chats", remaining = 198.5, capacity = 200.0)
            assertEquals("copilot_chat:chats", chat.burnKey)
            assertEquals("198.5 units", chat.valueText())
            assertEquals("1.5 used · 200 total · 99.25% remaining", chat.quotaBreakdown(QuotaValueMode.REMAINING))
            assertEquals("198.5 remaining · 200 total · 0.75% used", chat.quotaBreakdown(QuotaValueMode.USED))
            assertNull(chat.copy(capacity = null).quotaBreakdown(QuotaValueMode.REMAINING))
            val completions = Allowance("copilot_completions", "Code completions", "completions",
                remaining = 2000.0, capacity = 2000.0)
            assertEquals("0 used · 2,000 total · 100% remaining", completions.quotaBreakdown(QuotaValueMode.REMAINING))
        } finally {
            Locale.setDefault(locale)
        }
    }
}
