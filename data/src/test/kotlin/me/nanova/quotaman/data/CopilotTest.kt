package me.nanova.quotaman.data

import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CopilotTest {
    private val reset = Instant.parse("2027-01-01T00:00:00Z")
    private val report = """{"usageItems":[
        {"product":"Copilot AI Credits","unitType":"ai-credits","grossQuantity":8,"tokenInput":300,"tokenOutput":120,"tokenCacheRead":80},
        {"product":"Copilot","unitType":"credits","grossQuantity":2,"tokenInput":1,"tokenOutput":2},
        {"product":"Other","unitType":"credits","grossQuantity":99}
    ]}"""

    @Test fun aggregatesCompleteCountersWithoutAssumingCapacity() {
        val metrics = copilotAllowances(JSONObject(report), reset)
        assertEquals(10.0, metrics.first().used!!, 0.0)
        assertEquals(423.0, metrics.single { it.unit == "tokens" }.used!!, 0.0)
        assertTrue(metrics.all { it.resetsAt == reset && it.fractionLeft == null })
    }

    @Test fun incompleteTokenDataLeavesCreditsIntact() {
        val partial = JSONObject(report)
        partial.getJSONArray("usageItems").getJSONObject(1).remove("tokenInput")
        assertEquals("total", copilotAllowances(partial, reset).single().id)
        assertTrue(copilotAllowances(JSONObject("""{"usageItems":[]}"""), reset).isEmpty())
    }

    @Test fun oldAndNewHistoryFormats() {
        assertTrue(decodeBurn(null).isEmpty())
        val history = mapOf(LocalDate.of(2026, 12, 12) to mapOf("tokens:tokens" to 100.0, "short:%" to 0.0))
        assertEquals(history, decodeBurn(JSONObject(encodeBurn(history).toString())))
    }
}
