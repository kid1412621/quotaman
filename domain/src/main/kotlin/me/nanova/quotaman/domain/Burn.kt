package me.nanova.quotaman.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Each window has its own counter. Adding session and weekly changes would count work twice.
typealias BurnHistory = Map<LocalDate, Map<String, Double>>

// An empty report records a successful lookup without claiming zero usage.
data class DailyReport(val checkedAt: Instant, val values: Map<String, Double>)

enum class CopilotMetric(val id: String, val dailyLabel: String, val monthlyLabel: String, val kind: UsageKind) {
    CREDITS("total", "AI credits", "AI credits reported this month", UsageKind.TOTAL),
    TOKENS("tokens", "Input + output tokens", "Input + output this month", UsageKind.TOTAL),
    BILLED("billed", "Billed AI credits", "Billed AI credits", UsageKind.ADDITIONAL),
    DISCOUNTED("discounted", "Discounted AI credits", "Discounted AI credits", UsageKind.DISCOUNTED),
    REQUESTS("premium", "Premium requests", "Monthly premium requests", UsageKind.TOTAL);

    val window get() = Allowance(id, dailyLabel, when (this) {
        TOKENS -> "tokens"
        REQUESTS -> "requests"
        else -> "AI credits"
    }, kind = kind)
}

// Provider-reported periods are distinct from daily changes measured by refreshes.
data class BillingPeriodUsage(
    val start: LocalDate,
    val endExclusive: LocalDate,
    val includedCents: Long? = null,
    val onDemandCents: Long? = null,
    val totalCents: Long? = null,
    val creditUsagePercent: Double? = null,
    // Set only for a quota snapshot. A completed period reported by Grok has no observation date.
    val observedOn: LocalDate? = null,
)

private fun BillingPeriodUsage.withOlderFields(older: BillingPeriodUsage): BillingPeriodUsage {
    val useOlderPercent = creditUsagePercent == null ||
        (observedOn != null && older.observedOn == null && older.creditUsagePercent != null)
    return copy(
        includedCents = includedCents ?: older.includedCents,
        onDemandCents = onDemandCents ?: older.onDemandCents,
        totalCents = totalCents ?: older.totalCents,
        creditUsagePercent = if (useOlderPercent) older.creditUsagePercent else creditUsagePercent,
        observedOn = if (useOlderPercent) older.observedOn else observedOn,
    )
}

val Allowance.burnKey: String get() = "$id:$unit"

val Reading.burnWindows: List<Allowance>
    get() = allowances.filter { it.counter != null }

fun MonitorState.burnValues(provider: Provider, window: Allowance, start: LocalDate, today: LocalDate): List<Double?> {
    val history = accounts[provider]?.burn.orEmpty()
    return (start.toEpochDay()..today.toEpochDay()).map { epoch ->
        if (!demo) {
            val date = LocalDate.ofEpochDay(epoch)
            return@map accounts[provider]?.dailyReports?.get(date)?.values?.get(window.burnKey)
                ?: history[date]?.get(window.burnKey)
        }
        // A day off applies to all windows for that account, including its token count.
        if (kotlin.random.Random(epoch * 31 + provider.ordinal).nextInt(3) == 0) return@map 0.0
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

fun Account.refreshed(next: Reading, zone: ZoneId, dailyTokens: Map<LocalDate, Long> = emptyMap()): Account {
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
            if (before.windowSeconds != null && window.windowSeconds != null &&
                before.windowSeconds != window.windowSeconds) continue
            if (window.id == "build" && before.label != window.label) continue
            val reset = before.resetsAt
            val current = window.counter ?: continue
            val delta = if (reset != null && reset <= next.fetchedAt) {
                val nextReset = window.resetsAt ?: continue
                if (reset <= previous.fetchedAt || nextReset <= next.fetchedAt) continue
                if (reset.atZone(zone).toLocalDate() != day) {
                    // After an overnight gap, count only a known short window
                    // that started on this local date, before the new reading.
                    val seconds = window.windowSeconds?.takeIf { it in 1..86400L } ?: continue
                    val started = nextReset.minusSeconds(seconds)
                    if (started > next.fetchedAt || started.atZone(zone).toLocalDate() != day) continue
                }
                current
            } else current - (before.counter ?: continue)
            if (!delta.isFinite() || delta < 0) continue
            totals[window.burnKey] = (totals[window.burnKey] ?: 0.0) + delta
        }
        if (totals.isNotEmpty()) recent[day] = totals
    }
    val periods = (next.billingHistory + previous?.billingHistory.orEmpty())
        .filter { it.endExclusive > day.minusDays(90) && it.start <= day }
        .groupBy { it.start to it.endExclusive }
        .values.map { it.reduce(BillingPeriodUsage::withOlderFields) }
        .sortedByDescending { it.start }
    if (next.allowances.isEmpty() && next.billingHistory.isNotEmpty() && previous != null) {
        // History alone cannot refresh the timestamp on a cached quota.
        return copy(status = AccountStatus.METRICS_UNAVAILABLE,
            reading = previous.copy(billingHistory = periods), burn = recent)
    }
    return copy(status = AccountStatus.CONNECTED, reading = next.copy(billingHistory = periods),
        burn = recent.withDailyTokens(dailyTokens, day))
}

private val profileTokens = Allowance("profile", "Daily tokens", "tokens")
val dailyTokensBurnKey = profileTokens.burnKey

// Absolute totals replace the supplied dates only. Keep locally measured allowance changes.
private fun BurnHistory.withDailyTokens(dailyTokens: Map<LocalDate, Long>, today: LocalDate): BurnHistory {
    if (dailyTokens.isEmpty()) return this
    val recent = filterKeys { it in today.minusDays(90)..today }.toMutableMap()
    for ((date, tokens) in dailyTokens) {
        if (date in today.minusDays(90)..today && tokens >= 0) {
            recent[date] = recent[date].orEmpty() + (profileTokens.burnKey to tokens.toDouble())
        }
    }
    return recent
}

fun Account.withGrokTokens(dailyTokens: Map<LocalDate, Long>, today: LocalDate): Account =
    copy(burn = burn.withDailyTokens(dailyTokens, today))

data class BurnSeries(
    val key: String,
    val label: String,
    val unit: String,
    val values: List<Double?>,
    val sources: Map<Provider, List<Double?>> = emptyMap(),
    val reportedDates: Set<LocalDate> = emptySet(),
)

// Use the same default in the app and widget. Preserve a deliberate selection
// even on days when that metric has no reading. Zero is a real observation.
fun List<BurnSeries>.selectedBurnSeries(key: String?): BurnSeries =
    firstOrNull { it.key == key }
        ?: firstOrNull { it.unit == "providers" }
        ?: firstOrNull { it.values.lastOrNull() != null }
        ?: first()

// Quota changes describe activity on the selected day even when the separate
// token report is absent. Never mix these units into the token history.
fun List<BurnSeries>.daysWithQuotaOnly(): Map<Int, List<Pair<String, Double>>> {
    val tokens = firstOrNull { it.key == dailyTokensBurnKey } ?: return emptyMap()
    val limits = filter { it.unit == "%" }
    return buildMap {
        tokens.values.forEachIndexed { index, value ->
            if (value != null) return@forEachIndexed
            val changes = limits.mapNotNull { series -> series.values[index]?.let { series.label to it } }
            if (changes.isNotEmpty()) put(index, changes)
        }
    }
}

fun MonitorState.burnWindows(provider: Provider): List<Allowance> {
    val windows = reading(provider)?.burnWindows.orEmpty()
    val account = accounts[provider].takeUnless { demo }
    if (provider == Provider.COPILOT) {
        // A daily report may include tokens even when the monthly report omits them.
        val metrics = CopilotMetric.entries.map { it.window }.filter { metric ->
            windows.any { it.burnKey == metric.burnKey } ||
                account?.dailyReports?.values?.any { metric.burnKey in it.values } == true ||
                account?.burn?.values?.any { metric.burnKey in it } == true
        }
        return metrics + windows.filter { window -> metrics.none { it.burnKey == window.burnKey } }
    }
    return buildList {
        if (provider == Provider.CODEX || provider == Provider.GROK) {
            val hasTokens = account?.burn?.values?.any { profileTokens.burnKey in it } == true
            if (hasTokens || demo && provider == Provider.CODEX) add(profileTokens)
        }
        if (provider == Provider.GROK && windows.isEmpty() &&
            account?.burn?.values?.any { "build:%" in it } == true
        ) add(Allowance("build", "Included usage", "%"))
        addAll(windows)
    }
}

fun MonitorState.providerBurn(provider: Provider, start: LocalDate, today: LocalDate): List<BurnSeries> {
    val account = accounts[provider].takeUnless { demo }
    return burnWindows(provider).sortedByDescending { it.unit == "tokens" }.map { window ->
        val reported = when {
            account == null -> emptySet()
            window == profileTokens -> account.burn.filterValues { window.burnKey in it }.keys
            else -> account.dailyReports.filterValues { window.burnKey in it.values }.keys
        }
        BurnSeries(window.burnKey, window.label, window.displayUnit, burnValues(provider, window, start, today),
            reportedDates = reported)
    }
}

// Keep quota observations for Overall activity, even when the Grok calendar
// has a daily token series and no longer needs separate quota controls.
fun MonitorState.calendarSeries(provider: Provider, start: LocalDate, today: LocalDate): List<BurnSeries> {
    val series = providerBurn(provider, start, today)
    if (provider != Provider.GROK) return series
    val tokens = series.firstOrNull { it.key == dailyTokensBurnKey } ?: return series
    if (tokens.values.any { it != null }) return listOf(tokens)
    return series.filterNot { it.key == dailyTokensBurnKey }.ifEmpty { listOf(tokens) }
}

// Count each provider once even if a session and a weekly limit move together.
// A missing observation stays null, including when every provider is missing.
fun MonitorState.combinedBurn(providers: List<Provider>, start: LocalDate, today: LocalDate): List<BurnSeries> {
    val series = providers.associateWith { providerBurn(it, start, today) }.filterValues { it.isNotEmpty() }
    if (series.isEmpty()) return emptyList()
    val days = series.values.first().first().values.indices
    fun total(key: String, label: String, unit: String, sources: Map<Provider, List<Double?>>): BurnSeries {
        val values = days.map { day ->
            sources.values.mapNotNull { it[day] }.takeIf { it.isNotEmpty() }?.sum()
        }
        return BurnSeries(key, label, unit, values, sources)
    }
    val tokens = series.mapNotNull { (provider, windows) ->
        windows.firstOrNull { it.unit == "tokens" }?.let { provider to it.values }
    }.toMap()
    val activity = series.mapValues { (_, windows) ->
        days.map { day ->
            windows.mapNotNull { it.values[day] }.maxOrNull()?.let { if (it > 0) 1.0 else 0.0 }
        }
    }
    return buildList {
        if (tokens.isNotEmpty()) add(total("tokens", "Total tokens", "tokens", tokens))
        add(total("activity", "Active providers", "providers", activity))
    }
}
