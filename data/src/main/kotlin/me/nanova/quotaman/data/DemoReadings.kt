package me.nanova.quotaman.data

import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.BillingPeriodUsage
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.UsageKind
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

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
        Provider.GEMINI to Reading(
            listOf(
                limit("five-hour", "5-hour window", 64.0, 3),
                limit("weekly", "Weekly limit", 81.0, 80),
            ),
            now.minusSeconds(180),
            subscriptionPlan = "Pro",
        ),
        Provider.ANTIGRAVITY to Reading(
            listOf(
                limit("gemini-5h", "Gemini · 5-hour", 92.0, 4),
                limit("gemini-weekly", "Gemini · weekly", 76.0, 60),
                limit("claude-gpt-short", "Claude and GPT · 5-hour", 43.0, 3),
                limit("claude-gpt-weekly", "Claude and GPT · weekly", 68.0, 60),
            ), now.minusSeconds(420),
        ),
        Provider.COPILOT to Reading(
            listOf(
                Allowance(
                    "total", "AI credits reported this month", "AI credits", used = 245.0,
                    resetsAt = now.plus(Duration.ofDays(12)), kind = UsageKind.TOTAL,
                ),
                Allowance("tokens", "Input + output this month", "tokens", used = 860420.0,
                    resetsAt = now.plus(Duration.ofDays(12)), kind = UsageKind.TOTAL),
                Allowance("billed", "Billed AI credits", "AI credits", used = 8.0,
                    resetsAt = now.plus(Duration.ofDays(12)), kind = UsageKind.ADDITIONAL),
            ), now.minusSeconds(660),
        ),
        Provider.GROK to Reading(
            listOf(limit("build", "Coding allowance", 0.0, 8)), now.minus(Duration.ofHours(3)),
            billingHistory = listOf(120L, 0L, 50L, 220L).mapIndexed { index, cents ->
                val end = now.atZone(ZoneId.systemDefault()).toLocalDate().minusWeeks(index.toLong())
                BillingPeriodUsage(end.minusWeeks(1), end, onDemandCents = cents)
            },
        ),
    )
}
