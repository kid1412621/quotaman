package me.nanova.quotaman.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.CopilotMetric
import org.json.JSONObject

// The optional Copilot account snapshot is independent of GitHub's billing reports.
// In particular, premium request entitlements aren't AI credit limits.
internal fun mergeCopilotQuota(billing: List<Allowance>, account: JSONObject?, now: Instant): List<Allowance> {
    if (account == null) return billing
    val snapshots = account.optJSONObject("quota_snapshots") ?: JSONObject()
    val date = account.optString("quota_reset_date_utc").ifBlank { account.optString("quota_reset_date") }
    val reset = runCatching { Instant.parse(date) }.getOrNull()
        ?: runCatching { LocalDate.parse(date).atStartOfDay().toInstant(ZoneOffset.UTC) }.getOrNull()
    val freeDate = account.optString("limited_user_reset_date")
    val freeReset = runCatching { Instant.parse(freeDate) }.getOrNull()
        ?: runCatching { LocalDate.parse(freeDate).atStartOfDay().toInstant(ZoneOffset.UTC) }.getOrNull()
        ?: reset
    val current = reset == null || reset > now
    val result = billing.toMutableList()
    val premium = snapshots.optJSONObject("premium_interactions")
    val tokenBilled = account.optBoolean("token_based_billing") ||
        premium?.optBoolean("token_based_billing") == true || billing.any { it.unit == "AI credits" }
    if (current && tokenBilled && billing.none { it.id == CopilotMetric.CREDITS.id }) {
        val credits = premium?.optDouble("credits_used")
        if (credits != null && credits.isFinite() && credits > 0) {
            result.add(CopilotMetric.CREDITS.window.copy(label = "Copilot credits used", used = credits, resetsAt = reset))
        }
    }
    fun addQuota(key: String, id: String, label: String, unit: String) {
        if (!current) return
        val row = snapshots.optJSONObject(key) ?: return
        if (row.optBoolean("unlimited")) return
        val percent = row.optDouble("percent_remaining").takeIf { it in 0.0..100.0 }
        if (key == "premium_interactions" && tokenBilled) {
            // Some seats return an unused legacy request counter alongside real credit spending.
            if (percent == null || row.optDouble("entitlement") == 0.0) return
            val spent = row.optDouble("overage_count") > 0 ||
                result.any { it.unit == "AI credits" && (it.used ?: 0.0) > 0 }
            if (percent == 100.0 && spent) return
            result.add(Allowance("copilot_percent", "Copilot allowance", "%", remainingPercent = percent, resetsAt = reset))
            return
        }
        val capacity = row.optDouble("entitlement").takeIf { it.isFinite() && it > 0 } ?: return
        val remaining = row.optDouble("quota_remaining").takeIf { it in 0.0..capacity }
            ?: row.optDouble("remaining").takeIf { it in 0.0..capacity }
        if (remaining == null && percent == null) return
        val used = remaining?.let { capacity - it }
        val reported = billing.find { it.id == id }
        if (reported != null && (reported.used ?: 0.0) > (used ?: capacity) && remaining != 0.0) return
        result.removeAll { it.id == id }
        result.add(Allowance(id, label, unit, used = reported?.used ?: used, remaining = remaining,
            capacity = capacity, remainingPercent = if (remaining == null) percent else null,
            resetsAt = reset ?: reported?.resetsAt))
    }
    addQuota("premium_interactions", CopilotMetric.REQUESTS.id, "Premium requests", "requests")
    fun addLimitedQuota(key: String, label: String, unit: String) {
        val id = "copilot_$key"
        addQuota(key, id, label, unit)
        if (result.any { it.id == id } || snapshots.optJSONObject(key)?.optBoolean("unlimited") == true) return
        if (freeReset != null && freeReset <= now) return
        val limit = account.optJSONObject("monthly_quotas")?.optDouble(key)
            ?.takeIf { it.isFinite() && it > 0 } ?: return
        val left = account.optJSONObject("limited_user_quotas")?.optDouble(key)
            ?.takeIf { it in 0.0..limit } ?: return
        result.add(Allowance(id, label, unit, used = limit - left, remaining = left,
            capacity = limit, resetsAt = freeReset))
    }
    addLimitedQuota("chat", "Copilot Chat", "chats")
    addLimitedQuota("completions", "Code completions", "completions")
    return result
}
