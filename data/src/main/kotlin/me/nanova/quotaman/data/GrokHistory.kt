package me.nanova.quotaman.data

import java.time.LocalDate
import org.json.JSONObject

private val uuid = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")

// Compare complete addresses. Do not remove dots, plus tags or domain aliases.
internal fun String.normalizedEmail(): String? = trim().lowercase().takeIf { value ->
    val at = value.indexOf('@')
    at > 0 && at < value.lastIndex && at == value.lastIndexOf('@') &&
        value.none { it.isWhitespace() || it.isISOControl() || it == '*' || it == '…' }
}

internal fun String.grokIdOrNull(): String? = trim().takeIf { it.isNotEmpty() }?.let {
    if (uuid.matches(it)) it.lowercase() else it
}

internal fun isGrokCodingProduct(product: String) = product == "grok-build" || product == "cursor"

internal fun me.nanova.quotaman.domain.Account.needsModelBackfill(): Boolean {
    val tokenDates = burn.filterValues { "profile:tokens" in it }.keys + grokBillingDates
    return tokenDates.any { it !in modelTokens }
}

internal data class GrokTokenHistory(
    val daily: Map<LocalDate, Long>,
    val models: Map<LocalDate, Map<String, Long>>,
)

internal fun grokBillingModel(row: JSONObject): String {
    val extras = row.optJSONObject("displayExtras")
    val model = extras?.optString("model")?.trim().orEmpty()
        .ifBlank { row.optString("model").trim() }
    return model.ifBlank { "Unknown" }.take(80)
}

internal fun MutableMap<LocalDate, Long>.addGrokTokens(date: LocalDate, counters: JSONObject): Long {
    val values = mutableMapOf<String, Long>()
    for (key in counters.keys()) {
        val name = key.lowercase().replace(' ', '-')
        if (name !in tokenCounters) continue
        val count = counters.get(key).toString().toLong()
        require(count >= 0 && name !in values)
        values[name] = count
    }
    if (values.isEmpty()) return 0
    val added = values.values.fold(0L, Math::addExact)
    this[date] = Math.addExact(this[date] ?: 0L, added)
    return added
}

private val tokenCounters = setOf(
    "prompt-text-tokens", "cached-prompt-text-tokens", "completion-text-tokens", "cache-write-text-tokens",
)
