package me.nanova.quotaman.domain

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

// Each window has its own counter. Adding session and weekly changes would count work twice.
typealias BurnHistory = Map<LocalDate, Map<String, Double>>

val Allowance.burnKey: String get() = "$id:$unit"

val Reading.burnWindows: List<Allowance>
    get() = allowances.filter { it.used != null || it.fractionUsed != null }

fun MonitorState.burnValues(provider: Provider, window: Allowance, start: LocalDate, today: LocalDate): List<Double?> {
    val history = accounts[provider]?.burn.orEmpty()
    return (start.toEpochDay()..today.toEpochDay()).map { epoch ->
        if (!demo) return@map history[LocalDate.ofEpochDay(epoch)]?.get(window.burnKey)
        val random = kotlin.random.Random(epoch + window.burnKey.hashCode() + provider.ordinal)
        val scale = when (window.unit) {
            "tokens" -> 120000
            "%" -> if (window.label.contains("weekly", true)) 24 else 90
            else -> 18
        }
        if (random.nextInt(5) == 0) 0.0 else random.nextInt(scale).toDouble()
    }
}

private val Allowance.counter: Double?
    get() = if (unit == "%") fractionUsed?.times(100) else used

fun Account.refreshed(next: Reading, zone: ZoneId): Account {
    val day = next.fetchedAt.atZone(zone).toLocalDate()
    val recent = burn.filterKeys { it in day.minusDays(90)..day }.toMutableMap()
    val previous = reading
    if (previous != null && previous.fetchedAt < next.fetchedAt &&
        Duration.between(previous.fetchedAt, next.fetchedAt) <= Duration.ofHours(24) &&
        previous.subscriptionPlan == next.subscriptionPlan
    ) {
        val totals = recent[day].orEmpty().toMutableMap()
        for (window in next.allowances) {
            val before = previous.allowances.firstOrNull { it.burnKey == window.burnKey } ?: continue
            if (before.capacity != window.capacity || before.kind != window.kind) continue
            val reset = before.resetsAt
            if (reset != null && reset <= next.fetchedAt) continue
            val delta = (window.counter ?: continue) - (before.counter ?: continue)
            if (!delta.isFinite() || delta < 0) continue
            totals[window.burnKey] = (totals[window.burnKey] ?: 0.0) + delta
        }
        if (totals.isNotEmpty()) recent[day] = totals
    }
    return copy(status = AccountStatus.CONNECTED, reading = next, burn = recent)
}
