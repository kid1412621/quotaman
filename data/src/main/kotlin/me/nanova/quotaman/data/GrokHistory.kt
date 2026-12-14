package me.nanova.quotaman.data

import java.io.Reader
import java.security.MessageDigest
import java.util.Base64
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import me.nanova.quotaman.domain.GrokImportResult
import org.json.JSONObject

private val uuid = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")

// Compare complete addresses. Do not remove dots, plus tags or domain aliases.
private fun String.normalizedEmail(): String? = trim().lowercase().takeIf { value ->
    val at = value.indexOf('@')
    at > 0 && at < value.lastIndex && at == value.lastIndexOf('@') &&
        value.none { it.isWhitespace() || it.isISOControl() || it == '*' || it == '…' }
}

internal fun String.grokIdOrNull(): String? = trim().takeIf { it.isNotEmpty() }?.let {
    if (uuid.matches(it)) it.lowercase() else it
}

// Bind the export to this exact set of sign-in IDs. Never compare masked suffixes.
private fun csvLink(ids: Set<String>, fileId: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (id in ids.sorted() + fileId) {
        digest.update("${id.length}:$id".toByteArray(Charsets.UTF_8))
    }
    return Base64.getEncoder().encodeToString(digest.digest())
}

internal class GrokTokenImport(
    val days: Map<LocalDate, Long>,
    val unmatchedIdHint: String? = null,
    private val link: String? = null,
    private val csvEmail: String? = null,
) {
    suspend fun importOrReview(
        connectedIdHint: String,
        rememberedLink: String?,
        verifiedEmail: suspend () -> String? = { null },
        save: suspend (Map<LocalDate, Long>, String?) -> GrokImportResult,
    ): GrokImportResult {
        if (days.isEmpty()) return GrokImportResult.NoMatchingRows
        if (unmatchedIdHint == null || (link != null && link == rememberedLink)) return save(days, null)
        val address = if (csvEmail != null) verifiedEmail()?.normalizedEmail() else null
        val check = when {
            csvEmail == null -> GrokImportResult.EmailCheck.NO_SINGLE_ADDRESS
            address == null -> GrokImportResult.EmailCheck.UNVERIFIED
            address != csvEmail -> GrokImportResult.EmailCheck.DIFFERENT
            else -> return save(days, null)
        }
        val totals = days
        val candidateLink = link
        return GrokImportResult.Review(
            connectedIdHint, unmatchedIdHint, days.size, days.keys.min(), days.keys.max(), check,
        ) { remember -> save(totals, candidateLink.takeIf { remember }) }
    }
}

// xAI unified usage export. A billing item is an aggregate and can contain
// several token categories. Keep neither the item IDs nor the raw export.
internal fun readGrokTokens(
    reader: Reader, accountIds: Set<String>, today: LocalDate, zone: ZoneId,
): GrokTokenImport {
    require(accountIds.isNotEmpty())
    val rows = reader.buffered()
    val lines = sequence {
        val line = StringBuilder()
        while (true) {
            val next = rows.read()
            if (next == -1 || next == 10) {
                yield(line.toString().removeSuffix("\r"))
                if (next == -1) break
                line.clear()
            } else {
                require(line.length < 64 * 1024)
                line.append(next.toChar())
            }
        }
    }.iterator()
    val columns = lines.next().removePrefix("\uFEFF").csvFields()
    fun index(name: String) = columns.indexOf(name).also { require(it >= 0) }
    val id = index("Billing Item ID")
    val timestamp = index("Event Time")
    val product = index("Product")
    val category = index("Charge Category")
    val principal = index("Principal ID")
    val type = index("Principal Type")
    val usage = index("Usage")
    val emailColumn = columns.indexOf("User Email").takeIf { it >= 0 && it == columns.lastIndexOf("User Email") }
    var csvEmail: String? = null
    var consistentEmail = emailColumn != null
    val seen = mutableSetOf<String>()
    val totals = mutableMapOf<LocalDate, Long>()
    var selectedId: String? = null
    var mixed = false
    val range = today.minusDays(90)..today
    lines.forEach { line ->
        if (line.isBlank()) return@forEach
        val row = line.csvFields()
        require(row.size == columns.size)
        if (row[category] != "usage") return@forEach
        val userId = row[principal].grokIdOrNull()
        if (!row[type].trim().equals("user", ignoreCase = true) || userId == null) {
            mixed = true
            return@forEach
        }
        if (consistentEmail && emailColumn != null) {
            val email = row[emailColumn].normalizedEmail()
            if (email == null || (csvEmail != null && csvEmail != email)) consistentEmail = false
            else csvEmail = email
        }
        // Hold one user's totals at a time. An exact match takes precedence
        // even if the first rows belonged to someone else.
        if (selectedId != null && selectedId != userId) {
            mixed = true
            if (userId !in accountIds) return@forEach
            if (selectedId in accountIds) throw GrokAccountMismatch()
            totals.clear()
            seen.clear()
        }
        selectedId = userId
        // The personal dashboard still labels editor usage "cursor" after the Grok Build rebrand.
        if (row[product] != "grok-build" && row[product] != "cursor") return@forEach
        val date = OffsetDateTime.parse(row[timestamp]).atZoneSameInstant(zone).toLocalDate()
        if (date !in range) return@forEach
        require(row[id].length in 1..128 && seen.size < 100_000)
        if (!seen.add(row[id])) return@forEach
        val counters = JSONObject(row[usage])
        val values = mutableMapOf<String, Long>()
        for (key in counters.keys()) {
            val name = key.lowercase().replace(' ', '-')
            if (name !in tokenCounters) continue
            val count = counters.get(key).toString().toLong()
            require(count >= 0 && name !in values)
            values[name] = count
        }
        if (values.isNotEmpty()) {
            totals[date] = values.values.fold(totals[date] ?: 0L, Math::addExact)
        }
    }
    val selected = selectedId
    if (selected !in accountIds && mixed) throw GrokAccountMismatch()
    val unmatched = selected?.takeUnless { it in accountIds }
    return GrokTokenImport(
        totals, unmatched?.maskedGrokId(), unmatched?.let { csvLink(accountIds, it) },
        csvEmail.takeIf { consistentEmail && !mixed && unmatched != null },
    )
}

internal fun String.maskedGrokId(): String = "…" + takeLast(4).filter { it.isLetterOrDigit() }

internal class GrokAccountMismatch : IllegalArgumentException()

private val tokenCounters = setOf(
    "prompt-text-tokens", "cached-prompt-text-tokens", "completion-text-tokens", "cache-write-text-tokens",
)

// Export records occupy one line. Quoted columns (especially Usage JSON)
// may contain commas and doubled quotes. Reject incomplete rows atomically.
private fun String.csvFields(): List<String> = buildList {
    val field = StringBuilder()
    var quoted = false
    var closed = false
    var i = 0
    while (i < length) {
        val ch = this@csvFields[i++]
        when {
            quoted && ch == '"' && this@csvFields.getOrNull(i) == '"' -> {
                field.append('"')
                i++
            }
            quoted && ch == '"' -> {
                quoted = false
                closed = true
            }
            quoted -> field.append(ch)
            ch == ',' -> {
                add(field.toString())
                field.clear()
                closed = false
            }
            closed -> error("Unexpected character after closing quote")
            ch == '"' -> {
                require(field.isEmpty())
                quoted = true
            }
            else -> field.append(ch)
        }
    }
    require(!quoted)
    add(field.toString())
}
