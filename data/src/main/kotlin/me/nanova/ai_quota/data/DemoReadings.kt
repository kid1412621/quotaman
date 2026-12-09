package me.nanova.ai_quota.data

import me.nanova.ai_quota.domain.Allowance
import me.nanova.ai_quota.domain.Provider
import me.nanova.ai_quota.domain.Reading
import me.nanova.ai_quota.domain.UsageKind
import java.time.Duration
import java.time.Instant

internal fun demoReadings(now: Instant): Map<Provider, Reading> {
    fun limit(id: String, label: String, percent: Double, resetInHours: Long) = Allowance(
        id, label, "%", remainingPercent = percent,
        resetsAt = now.plus(Duration.ofHours(resetInHours)),
    )
    return mapOf(
        Provider.CODEX to Reading(
            listOf(limit("short", "5-hour window", 72.0, 2), limit("weekly", "Weekly limit", 85.0, 96)),
            now,
            subscriptionPlan = "Plus",
        ),
        Provider.CLAUDE to Reading(
            listOf(
                limit("session", "Current session", 18.0, 1),
                limit("weekly", "Weekly · all models", 56.0, 65),
                limit("model", "Weekly · model-specific", 41.0, 65),
            ), now.minusSeconds(240), subscriptionPlan = "Max",
        ),
        Provider.ANTIGRAVITY to Reading(
            listOf(
                limit("flash-short", "Gemini Flash · 5-hour", 92.0, 4),
                limit("flash-weekly", "Gemini Flash · weekly", 76.0, 60),
                limit("pro-short", "Gemini Pro · 5-hour", 61.0, 3),
                limit("pro-weekly", "Gemini Pro · weekly", 84.0, 60),
                limit("claude-gpt-short", "Claude and GPT · 5-hour", 43.0, 3),
                limit("claude-gpt-weekly", "Claude and GPT · weekly", 68.0, 60),
            ), now.minusSeconds(420),
        ),
        Provider.COPILOT to Reading(
            listOf(
                Allowance(
                    "included", "Included AI credits", "AI credits", used = 245.0, capacity = 300.0,
                    resetsAt = now.plus(Duration.ofDays(12)),
                ),
                Allowance("paid", "Additional paid usage", "AI credits", used = 8.0, kind = UsageKind.ADDITIONAL),
            ), now.minusSeconds(660), subscriptionPlan = "Copilot Pro",
        ),
        Provider.GROK to Reading(
            listOf(limit("build", "Coding allowance", 0.0, 8)), now.minus(Duration.ofHours(3)),
        ),
    )
}
