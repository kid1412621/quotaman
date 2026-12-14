package me.nanova.quotaman.data

import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.UsageKind
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import org.json.JSONArray
import org.json.JSONObject

internal fun cookieValue(header: String, name: String): String? =
    header.split(';').firstNotNullOfOrNull { part ->
        val key = part.substringBefore('=').trim()
        val value = part.substringAfter('=', "").trim()
        if (key == name && value.isNotEmpty()) value else null
    }

internal fun mergeSessionCookies(current: String, setCookies: List<String>, accept: (String) -> Boolean): String {
    val cookies = linkedMapOf<String, String>()
    current.split(';').forEach { part ->
        val name = part.substringBefore('=').trim()
        val value = part.substringAfter('=', "").trim()
        if (name.isNotEmpty() && value.isNotEmpty() && accept(name)) cookies[name] = value
    }
    val replacements = setCookies.mapNotNull { header ->
        val pair = header.substringBefore(';').trim()
        val name = pair.substringBefore('=').trim()
        val value = pair.substringAfter('=', "").trim()
        if (name.isEmpty() || value.isEmpty() || !accept(name)) null else name to value
    }
    if (replacements.any { it.first.startsWith("__Secure-next-auth.session-token") }) {
        cookies.keys.filter { it.startsWith("__Secure-next-auth.session-token") }.toList().forEach(cookies::remove)
    }
    replacements.forEach { (name, value) -> cookies[name] = value }
    return cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" }
}

internal fun claudeChatOrganization(body: String, preferred: String? = null): Pair<String, String?>? {
    val trimmed = body.trim()
    val array = when {
        trimmed.startsWith("[") -> JSONArray(trimmed)
        trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("data") ?: return null
        else -> return null
    }
    var first: Pair<String, String?>? = null
    for (index in 0 until array.length()) {
        val org = array.optJSONObject(index) ?: continue
        val uuid = org.optString("uuid").takeIf { it.matches(ORG_UUID) } ?: continue
        val capabilities = org.optJSONArray("capabilities") ?: continue
        val names = (0 until capabilities.length()).map { capabilities.optString(it) }
        if (names.none { it.equals("chat", ignoreCase = true) }) continue
        val match = uuid to claudePlan(names)
        if (uuid == preferred) return match
        if (first == null) first = match
    }
    return first
}

internal fun readClaudeUsage(body: JSONObject, fetchedAt: Instant, plan: String? = null): Reading {
    val allowances = buildList {
        usageWindow(body.optJSONObject("five_hour"), "session", "5-hour window", Duration.ofHours(5))?.let(::add)
        usageWindow(body.optJSONObject("seven_day"), "weekly", "Weekly limit")?.let(::add)
        usageWindow(body.optJSONObject("seven_day_opus"), "opus", "Weekly · Opus")?.let(::add)
        usageWindow(body.optJSONObject("seven_day_sonnet"), "sonnet", "Weekly · Sonnet")?.let(::add)
        val limits = body.optJSONArray("limits")
        for (index in 0 until (limits?.length() ?: 0)) {
            val row = limits?.optJSONObject(index) ?: continue
            if (row.optString("kind") != "weekly_scoped") continue
            val model = row.optJSONObject("scope")?.optJSONObject("model")?.optString("display_name").orEmpty().trim()
            if (model.isEmpty()) continue
            val used = row.optDouble("percent").takeIf { it.isFinite() && it >= 0 } ?: continue
            val id = "model/" + model.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            add(Allowance(
                id = id.ifEmpty { "model/$index" },
                label = "Weekly · $model",
                unit = "%",
                remainingPercent = (100.0 - used).coerceAtLeast(0.0),
                resetsAt = instantOrNull(row, "resets_at"),
            ))
        }
        val extra = body.optJSONObject("extra_usage")
        val extraUsed = extra?.optDouble("utilization")?.takeIf { it.isFinite() && it >= 0 }
        if (extra?.optBoolean("is_enabled") == true && extraUsed != null) {
            add(Allowance(
                id = "extra",
                label = "Extra usage",
                unit = "%",
                remainingPercent = (100.0 - extraUsed).coerceAtLeast(0.0),
                kind = UsageKind.ADDITIONAL,
            ))
        }
    }.distinctBy(Allowance::id)
    return Reading(allowances, fetchedAt, plan)
}

internal sealed interface GeminiRead {
    data class Ready(val reading: Reading) : GeminiRead
    data object Denied : GeminiRead
    data object Unreadable : GeminiRead
}

internal fun readGeminiUsage(body: String, fetchedAt: Instant): GeminiRead {
    val cleaned = body.trim().removePrefix(")]}'").trim()
    val results = runCatching { JSONArray(cleaned) }.getOrNull() ?: return GeminiRead.Unreadable
    var denied = false
    for (index in 0 until results.length()) {
        val entry = results.optJSONObject(index) ?: continue
        val data = entry.opt("data")
        if (data == null || data == JSONObject.NULL) {
            if (permissionDenied(entry)) denied = true
            continue
        }
        val viewerValue = (data as? JSONObject)?.opt("viewer") ?: continue
        if (viewerValue == JSONObject.NULL) {
            if (permissionDenied(entry)) denied = true
            continue
        }
        val viewer = viewerValue as? JSONObject ?: return GeminiRead.Unreadable
        if (viewer.has("if_can_see_usage_limits") && viewer.isNull("if_can_see_usage_limits") && permissionDenied(entry)) {
            denied = true
            continue
        }
        val usage = viewer.optJSONObject("if_can_see_usage_limits")?.optJSONObject("rpcs")?.optJSONObject("getUsageInfo")
            ?: viewer.optJSONObject("rpcs")?.optJSONObject("getUsageInfo")
            ?: continue
        val pools = usage.optJSONArray("pools") ?: return GeminiRead.Unreadable
        val allowances = buildList {
            geminiPool(pools, "GXU_FIVE_HOURLY", "five-hour", "5-hour window")?.let(::add)
            geminiPool(pools, "GXU_WEEKLY", "weekly", "Weekly limit")?.let(::add)
        }
        val plan = when (usage.optString("subscriptionTier")) {
            "TIER1" -> "Pro"
            else -> null
        }
        return GeminiRead.Ready(Reading(allowances, fetchedAt, plan))
    }
    return if (denied) GeminiRead.Denied else GeminiRead.Unreadable
}

internal fun antigravityPlan(body: JSONObject): String? {
    val paid = tierFields(body, "paidTier")
    val current = tierFields(body, "currentTier")
    return aiPlan(paid) ?: aiPlan(current) ?: productPlan(paid ?: current)
}

private fun tierFields(body: JSONObject, key: String): Pair<String, String>? {
    if (!body.has(key) || body.isNull(key)) return null
    return when (val value = body.opt(key)) {
        is String -> value to ""
        is JSONObject -> value.optString("id") to value.optString("name")
        else -> null
    }
}

private fun aiPlan(tier: Pair<String, String>?): String? {
    val (id, name) = tier ?: return null
    val blob = "$id $name".lowercase()
    return when {
        id == "g1-ultra-tier" || "20x" in blob -> "AI Ultra 20x"
        id == "g1-ultra-lite-tier" || "ultra-lite" in blob || "5x" in blob -> "AI Ultra 5x"
        "ultra" in blob || "helium" in blob -> "AI Ultra"
        id == "g1-pro-tier" || "g1-pro" in blob || "ai pro" in blob -> "AI Pro"
        id == "g1-plus-tier" || "g1-plus" in blob || "ai plus" in blob -> "AI Plus"
        else -> null
    }
}

private fun productPlan(tier: Pair<String, String>?): String? {
    val (id, name) = tier ?: return null
    val blob = "$id $name".lowercase()
    return when {
        "free" in blob || "starter" in blob -> "Starter"
        id == "standard-tier" -> "Standard"
        else -> name.takeIf { it.isNotBlank() && !it.contains("antigravity", ignoreCase = true) }
    }
}

internal fun readAntigravityQuota(body: JSONObject, fetchedAt: Instant, plan: String?): Reading {
    val groups = body.optJSONArray("groups")
    val allowances = buildList {
        for (groupIndex in 0 until (groups?.length() ?: 0)) {
            val group = groups?.optJSONObject(groupIndex) ?: continue
            val groupName = group.optString("displayName").trim()
                .removeSuffix(" models").removeSuffix(" Models").ifBlank { "Quota" }
            val buckets = group.optJSONArray("buckets")
            for (bucketIndex in 0 until (buckets?.length() ?: 0)) {
                val bucket = buckets?.optJSONObject(bucketIndex) ?: continue
                if (bucket.optBoolean("disabled")) continue
                val fraction = remainingFraction(bucket) ?: continue
                val cadence = cadenceLabel(bucket)
                val id = bucket.optString("bucketId").takeIf { it.isNotBlank() } ?: "$groupName/$cadence/$bucketIndex"
                add(Allowance(
                    id = id,
                    label = "$groupName · $cadence",
                    unit = "%",
                    remainingPercent = (fraction * 100.0).coerceIn(0.0, 100.0),
                    resetsAt = instantOrNull(bucket, "resetTime")?.takeIf { it.isAfter(Instant.EPOCH) },
                ))
            }
        }
    }.distinctBy(Allowance::id)
    return Reading(allowances, fetchedAt, plan)
}

internal fun claudeAuthorizationCode(callback: String, expectedState: String): String? {
    val trimmed = callback.trim()
    val hash = trimmed.indexOf('#')
    if (hash > 0 && !trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
        val code = trimmed.substring(0, hash)
        val state = trimmed.substring(hash + 1)
        if (state.isNotEmpty() && state != expectedState) return null
        if (code.isBlank() || code.length > 2048 || code.any { it.isWhitespace() }) return null
        return code
    }
    return authorizationCode(trimmed, expectedState)
}

internal fun authorizationCode(callback: String, expectedState: String): String? {
    val trimmed = callback.trim()
    if (trimmed.isEmpty() || trimmed.length > 4096) return null
    if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
        val query = runCatching { URI(trimmed).rawQuery }.getOrNull() ?: return null
        val params = query.split('&').mapNotNull { part ->
            val name = decodeQuery(part.substringBefore('='))
            val value = decodeQuery(part.substringAfter('=', ""))
            if (name.isEmpty()) null else name to value
        }.toMap()
        val state = params["state"]
        if (state.isNullOrEmpty() || state != expectedState) return null
        return params["code"]?.takeIf { it.isNotBlank() && it.length <= 2048 }
    }
    if (trimmed.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it !in "-._~+/=" }) return null
    return trimmed
}

@Suppress("DEPRECATION")
private fun decodeQuery(value: String): String = URLDecoder.decode(value, "UTF-8")

private fun claudePlan(capabilities: List<String>): String? = when {
    capabilities.any { it.contains("max", ignoreCase = true) } -> "Max"
    capabilities.any { it.contains("enterprise", ignoreCase = true) } -> "Enterprise"
    capabilities.any { it.contains("team", ignoreCase = true) } -> "Team"
    capabilities.any { it.contains("pro", ignoreCase = true) } -> "Pro"
    else -> null
}

private fun usageWindow(window: JSONObject?, id: String, label: String, duration: Duration? = null): Allowance? {
    val used = window?.optDouble("utilization")?.takeIf { it.isFinite() && it >= 0 } ?: return null
    return Allowance(
        id = id,
        label = label,
        unit = "%",
        remainingPercent = (100.0 - used).coerceAtLeast(0.0),
        resetsAt = instantOrNull(window, "resets_at"),
        windowSeconds = duration?.seconds,
    )
}

private fun geminiPool(pools: JSONArray, type: String, id: String, label: String): Allowance? {
    for (index in 0 until pools.length()) {
        val pool = pools.optJSONObject(index) ?: continue
        if (pool.optString("poolType") != type) continue
        val reported = pool.optDouble("percentageUsed").takeIf { it.isFinite() && it >= 0 } ?: return null
        val usedFraction = if (reported > 1.0) reported / 100.0 else reported
        return Allowance(
            id = id,
            label = label,
            unit = "%",
            remainingPercent = ((1.0 - usedFraction) * 100.0).coerceIn(0.0, 100.0),
            resetsAt = instantOrNull(pool.optJSONObject("gxu"), "windowRefreshesAt"),
            windowSeconds = if (type == "GXU_FIVE_HOURLY") Duration.ofHours(5).seconds else null,
        )
    }
    return null
}

private fun remainingFraction(bucket: JSONObject): Double? {
    val direct = bucket.takeIf { it.has("remainingFraction") && !it.isNull("remainingFraction") }?.optDouble("remainingFraction")
    val nested = bucket.optJSONObject("remaining")
        ?.takeIf { it.has("remainingFraction") && !it.isNull("remainingFraction") }
        ?.optDouble("remainingFraction")
    val fraction = direct?.takeIf(Double::isFinite) ?: nested?.takeIf(Double::isFinite) ?: 0.0
    return fraction.takeIf { it in 0.0..1.0 }
}

private fun cadenceLabel(bucket: JSONObject): String {
    val text = "${bucket.optString("window")} ${bucket.optString("displayName")}".lowercase()
    return when {
        "week" in text -> "weekly"
        "five" in text || "5" in text || "hour" in text -> "5-hour"
        bucket.optString("displayName").isNotBlank() -> bucket.optString("displayName")
        else -> "limit"
    }
}

private fun permissionDenied(entry: JSONObject): Boolean {
    val errors = entry.optJSONArray("errors") ?: return false
    for (index in 0 until errors.length()) {
        val code = errors.optJSONObject(index)?.optJSONObject("extensions")?.optJSONObject("status")?.optInt("code")
        if (code == 7 || code == 16) return true
    }
    return false
}

private fun instantOrNull(source: JSONObject?, key: String): Instant? {
    if (source == null || !source.has(key) || source.isNull(key)) return null
    return try {
        Instant.parse(source.getString(key))
    } catch (_: DateTimeParseException) {
        null
    }
}

private val ORG_UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
