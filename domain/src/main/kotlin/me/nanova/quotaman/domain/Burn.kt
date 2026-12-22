package me.nanova.quotaman.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.floor

// Each window has its own counter. Adding session and weekly changes would count work twice.
typealias BurnHistory = Map<LocalDate, Map<String, Double>>
typealias ModelTokenHistory = Map<LocalDate, Map<String, Double>>

data class CodexModelUsage(val model: String, val share: Double?, val turns: Long?)

// The reports have independent coverage. Neither metric is a token count.
data class CodexModelHistory(
    val usage: BurnHistory = emptyMap(),
    val turns: BurnHistory = emptyMap(),
) {
    fun updated(report: CodexModelHistory, today: LocalDate): CodexModelHistory {
        val range = today.minusDays(90)..today
        return CodexModelHistory(
            (usage + report.usage).filterKeys { it in range },
            (turns + report.turns).filterKeys { it in range },
        )
    }

    fun rows(date: LocalDate): List<CodexModelUsage> {
        val weights = usage[date].orEmpty()
        val counts = turns[date].orEmpty()
        // The server scales percentages over the requested period. Compare models within one day.
        val total = weights.values.sum().takeIf { it.isFinite() && it > 0 }
        return (weights.keys + counts.keys).mapNotNull { model ->
            val share = total?.let { weights[model]?.div(it) }
            val count = counts[model]?.toLong()
            if ((share ?: 0.0) == 0.0 && (count ?: 0) == 0L) return@mapNotNull null
            CodexModelUsage(model, share, count)
        }.sortedWith(compareByDescending<CodexModelUsage> { it.share }.thenByDescending { it.turns }.thenBy { it.model })
    }
}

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
    return copy(status = AccountStatus.CONNECTED, reading = next, consecutiveFailures = 0,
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

fun Account.withGrokTokens(
    dailyTokens: Map<LocalDate, Long>,
    today: LocalDate,
    modelTokens: ModelTokenHistory = emptyMap(),
): Account = copy(
    burn = burn.withDailyTokens(dailyTokens, today),
    modelTokens = this.modelTokens.withModelTokens(modelTokens, today),
)

fun ModelTokenHistory.withModelTokens(update: ModelTokenHistory, today: LocalDate): ModelTokenHistory {
    if (update.isEmpty()) return filterKeys { it in today.minusDays(90)..today }
    val recent = filterKeys { it in today.minusDays(90)..today }.toMutableMap()
    for ((date, models) in update) {
        if (date in today.minusDays(90)..today) {
            recent[date] = models.filterValues { it.isFinite() && it >= 0 }
        }
    }
    return recent
}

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
        ?: firstOrNull { it.values.lastOrNull() != null }
        ?: first()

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

// Keep quota observations on a provider calendar when no daily token
// series is available in the visible range.
fun MonitorState.calendarSeries(provider: Provider, start: LocalDate, today: LocalDate): List<BurnSeries> {
    val series = providerBurn(provider, start, today)
    if (provider != Provider.GROK && provider != Provider.CODEX) return series
    val tokens = series.firstOrNull { it.key == dailyTokensBurnKey } ?: return series
    if (tokens.values.any { it != null }) return listOf(tokens)
    return series.filterNot { it.key == dailyTokensBurnKey }.ifEmpty { listOf(tokens) }
}

// Overall burn sums reported token totals. Quota-only providers stay on
// their own calendars because percentage and credit units cannot be added.
fun MonitorState.combinedBurn(providers: List<Provider>, start: LocalDate, today: LocalDate): List<BurnSeries> {
    val series = providers.associateWith { providerBurn(it, start, today) }.filterValues { it.isNotEmpty() }
    if (series.isEmpty()) return emptyList()
    val days = series.values.first().first().values.indices
    val tokens = series.mapNotNull { (provider, windows) ->
        windows.firstOrNull { it.unit == "tokens" }?.let { provider to it.values }
    }.toMap()
    if (tokens.isEmpty()) return emptyList()
    val values = days.map { day ->
        tokens.values.mapNotNull { it[day] }.takeIf { it.isNotEmpty() }?.sum()
    }
    return listOf(BurnSeries("tokens", "Total tokens", "tokens", values, tokens))
}

data class ModelBurn(
    val provider: Provider,
    val model: String,
    val tokens: Double,
    // Only present when some tokens were estimated from this model's reported Codex turns.
    val turnShare: Double? = null,
) {
    val key get() = "${provider.name}/$model"
}

fun MonitorState.modelBurn(providers: List<Provider>, date: LocalDate): List<ModelBurn> =
    modelBurn(providers, date, date)

fun MonitorState.modelBurn(providers: List<Provider>, start: LocalDate, today: LocalDate): List<ModelBurn> {
    val totals = mutableMapOf<Pair<Provider, String>, Double>()
    val codexTurns = mutableMapOf<String, Double>()
    for (epoch in start.toEpochDay()..today.toEpochDay()) {
        val date = LocalDate.ofEpochDay(epoch)
        for (provider in providers) {
            val reported = modelTokens(provider, date)
            val models = if (!demo && reported.isEmpty()) {
                val daily = dailyTokenTotal(provider, date)?.takeIf { it > 0 } ?: continue
                val turns = if (provider == Provider.CODEX) {
                    accounts[provider]?.codexModels?.turns?.get(date).orEmpty()
                        .filter { (model, count) -> model.isNotBlank() && count > 0 && count % 1.0 == 0.0 }
                } else emptyMap()
                if (turns.isEmpty()) mapOf("All models" to daily)
                else {
                    for ((model, count) in turns) codexTurns[model] = (codexTurns[model] ?: 0.0) + count
                    estimateByTurns(daily, turns)
                }
            } else reported
            for ((model, tokens) in models) {
                if (tokens > 0) totals[provider to model] = (totals[provider to model] ?: 0.0) + tokens
            }
        }
    }
    val totalTurns = codexTurns.values.sum()
    return totals.map { (key, tokens) ->
        val (provider, model) = key
        val share = if (provider == Provider.CODEX) codexTurns[model]?.div(totalTurns) else null
        ModelBurn(provider, model, tokens, share)
    }.sortedWith(compareByDescending<ModelBurn> { it.tokens }.thenBy { it.key })
}

// Split each day's whole tokens before summing the range. Assign leftover tokens to
// the largest fractional remainders so the displayed counts preserve the daily total.
private fun estimateByTurns(tokens: Double, turns: Map<String, Double>): Map<String, Double> {
    val total = turns.values.sum()
    val shares = turns.mapValues { (_, count) -> tokens * count / total }
    val amounts = shares.mapValuesTo(mutableMapOf()) { floor(it.value) }
    val remaining = (tokens - amounts.values.sum()).toInt()
    val order = shares.keys.sortedWith(
        compareByDescending<String> { shares.getValue(it) - amounts.getValue(it) }.thenBy { it },
    )
    for (model in order.take(remaining)) amounts[model] = amounts.getValue(model) + 1
    return amounts
}

fun MonitorState.latestModelBurnDate(providers: List<Provider>, start: LocalDate, today: LocalDate): LocalDate? =
    (today.toEpochDay() downTo start.toEpochDay()).map(LocalDate::ofEpochDay)
        .firstOrNull { date -> modelBurn(providers, date).isNotEmpty() }

private fun MonitorState.modelTokens(provider: Provider, date: LocalDate): Map<String, Double> {
    if (!demo) {
        return accounts[provider]?.modelTokens?.get(date).orEmpty().filterValues { it > 0 }
    }
    if (kotlin.random.Random(date.toEpochDay() * 31 + provider.ordinal).nextInt(3) == 0) return emptyMap()
    return demoModels(provider).mapIndexed { index, model ->
        val random = kotlin.random.Random(date.toEpochDay() + provider.ordinal * 17L + index * 13L + model.hashCode())
        model to if (random.nextInt(5) == 0) 0.0 else random.nextInt(if (index == 0) 90000 else 40000).toDouble()
    }.toMap()
}

private fun MonitorState.dailyTokenTotal(provider: Provider, date: LocalDate): Double? {
    val account = accounts[provider] ?: return null
    account.modelTokens[date]?.values?.sum()?.takeIf { it > 0 }?.let { return it }
    account.dailyReports[date]?.values?.get(CopilotMetric.TOKENS.window.burnKey)?.let { return it }
    return account.burn[date]?.get(dailyTokensBurnKey)
        ?: account.burn[date]?.entries?.firstOrNull { it.key.endsWith(":tokens") }?.value
}

private fun demoModels(provider: Provider) = when (provider) {
    Provider.CODEX -> listOf("gpt-5.4", "gpt-5.4-mini")
    Provider.CLAUDE -> listOf("claude-opus-4.6", "claude-sonnet-4.6")
    Provider.GEMINI -> listOf("gemini-3.8-pro", "gemini-3.8-flash")
    Provider.ANTIGRAVITY -> listOf("gemini-3.8-flash", "claude-sonnet-4.6")
    Provider.COPILOT -> listOf("GPT-5", "claude-sonnet-4.6")
    Provider.GROK -> listOf("grok-4", "cursor-small")
}
