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

internal fun MutableMap<LocalDate, Long>.addGrokTokens(date: LocalDate, counters: JSONObject) {
    val values = mutableMapOf<String, Long>()
    for (key in counters.keys()) {
        val name = key.lowercase().replace(' ', '-')
        if (name !in tokenCounters) continue
        val count = counters.get(key).toString().toLong()
        require(count >= 0 && name !in values)
        values[name] = count
    }
    if (values.isNotEmpty()) this[date] = values.values.fold(this[date] ?: 0L, Math::addExact)
}

private val tokenCounters = setOf(
    "prompt-text-tokens", "cached-prompt-text-tokens", "completion-text-tokens", "cache-write-text-tokens",
)
