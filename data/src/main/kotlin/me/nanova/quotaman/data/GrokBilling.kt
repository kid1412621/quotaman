package me.nanova.quotaman.data

import java.io.IOException
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject

internal class GrokBillingAuthRequired : IOException()

// Personal Billing V2 is a Cursor web service. Keep its session separate from xAI OAuth.
internal class GrokBilling(
    cursorToken: String,
    private val get: (String, Map<String, String>) -> Response = { url, headers -> requestJson(url, headers) },
) {
    private val subject = dashboardSubject(cursorToken)
    private val user = subject.removePrefix("cursor:").substringAfterLast('|')
    private val headers: Map<String, String>

    init {
        if (!user.matches(Regex("[a-zA-Z0-9_-]{1,200}")) ||
            !cursorToken.matches(Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))
        ) throw GrokBillingAuthRequired()
        headers = mapOf(
            "Cookie" to "WorkosCursorSessionToken=$user%3A%3A$cursorToken",
            "Origin" to ORIGIN,
            "Referer" to "$ORIGIN/dashboard/usage",
            "x-cursor-dashboard-surface" to "v2",
        )
    }

    private fun read(path: String): JSONObject {
        val response = get(ORIGIN + path, headers)
        if (response.status == 400 || response.status == 422) throw InvalidQuery()
        when (sessionFailure(response)) {
            null -> return response.json
            me.nanova.quotaman.domain.AccountStatus.SIGN_IN_EXPIRED -> throw GrokBillingAuthRequired()
            else -> throw IOException("Billing V2 request failed")
        }
    }

    // The two providers can issue unrelated subject IDs. Verify the signed-in profiles
    // at link time; never send the xAI token or email to Cursor.
    fun matches(credential: StoredCredential, verifiedXaiEmail: () -> String?): Boolean {
        if (credential.grokDashboardKey != null) {
            return credential.accountId?.removePrefix("cursor:")?.substringAfterLast('|') == user
        }
        val ids = credential.personalGrokIds()
        if (ids.isEmpty()) return false
        if (user in ids) return true
        val email = verifiedXaiEmail()?.normalizedEmail() ?: return false
        val profile = read("/api/auth/me")
        if (profile.opt("email_verified") == false || profile.opt("emailVerified") == false) return false
        return (profile.opt("email") as? String)?.normalizedEmail() == email
    }

    fun checkAccess(now: Instant) {
        val start = now.minusSeconds(3600)
        try {
            page(start, now, null)
        } catch (_: InvalidQuery) {
            page(start, now, null, "cursor")
        }
    }

    private class InvalidQuery : JSONException("Unsupported billing query")

    private fun page(start: Instant, end: Instant, cursor: String?, product: String? = null): JSONObject {
        fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
        val url = "/api/dashboard/v2/query-billing-items?scope=user&pageSize=100" +
            "&startTime=${encode(start.toString())}&endTime=${encode(end.toString())}" +
            (product?.let { "&product=$it" } ?: "") +
            (cursor?.let { "&cursor=${encode(it)}" } ?: "")
        val body = read(url)
        if (body.has("error") || body.has("availability") && body.optString("availability") != "available" ||
            body.optJSONArray("data") == null || body.optJSONObject("pagination")?.opt("hasMore") !is Boolean
        ) throw JSONException("Billing V2 unavailable")
        return body
    }

    suspend fun history(previous: Instant?, now: Instant, zone: ZoneId): GrokTokenHistory {
        val earliest = now.atZone(zone).toLocalDate().minusDays(90)
        val first = previous?.takeIf { it <= now }?.atZone(zone)?.toLocalDate()?.minusDays(2)
            ?.coerceAtLeast(earliest) ?: earliest
        val start = first.atStartOfDay(zone).toInstant()
        val totals = mutableMapOf<LocalDate, Long>()
        val models = mutableMapOf<LocalDate, MutableMap<String, Long>>()
        val seen = mutableSetOf<String>()
        var owner: String? = null
        var pages = 0
        suspend fun collect(product: String?) {
            var end = now
            // The dashboard caps a query at 31 days. Keep one ID set across all windows
            // because the service may repeat an item at an inclusive time boundary.
            while (end > start) {
                val from = maxOf(start, end.minus(Duration.ofDays(30)))
                val cursors = mutableSetOf<String>()
                var cursor: String? = null
                do {
                    currentCoroutineContext().ensureActive()
                    if (++pages > 1500) throw JSONException("Too many billing pages")
                    val body = page(from, end, cursor, product)
                    val items = body.getJSONArray("data")
                    for (index in 0 until items.length()) {
                        val row = items.getJSONObject(index)
                        if (row.getString("chargeCategory") != "usage" || !isGrokCodingProduct(row.getString("product"))) continue
                        val principal = row.getJSONObject("principal")
                        if (!principal.getString("type").equals("user", ignoreCase = true)) continue
                        val id = (principal.opt("id") as? String)?.grokIdOrNull() ?: throw JSONException("Missing owner")
                        if (owner != null && owner != id) throw JSONException("Mixed billing accounts")
                        owner = id
                        val at = try {
                            OffsetDateTime.parse(row.getString("eventTime")).toInstant()
                        } catch (_: DateTimeParseException) {
                            throw JSONException("Invalid billing date")
                        }
                        if (at < from || at > end) throw JSONException("Event outside requested dates")
                        val item = row.opt("billingItemId") as? String ?: throw JSONException("Missing item ID")
                        if (item.isBlank() || item.length > 128) throw JSONException("Invalid item ID")
                        if (!seen.add(item)) continue
                        if (row.opt("hasTokenMeters") == false) continue
                        try {
                            val date = at.atZone(zone).toLocalDate()
                            val added = totals.addGrokTokens(date, row.getJSONObject("usage"))
                            if (added > 0) {
                                val day = models.getOrPut(date) { mutableMapOf() }
                                val model = grokBillingModel(row)
                                day[model] = Math.addExact(day[model] ?: 0L, added)
                            }
                        } catch (_: IllegalArgumentException) {
                            throw JSONException("Invalid billing counters")
                        } catch (_: ArithmeticException) {
                            throw JSONException("Billing total overflow")
                        }
                    }
                    val pagination = body.getJSONObject("pagination")
                    val next = (pagination.opt("nextCursor") as? String)?.takeIf(String::isNotBlank)
                    if (pagination.getBoolean("hasMore") != (next != null) ||
                        next != null && (next.length > 4096 || !cursors.add(next))
                    ) throw JSONException("Invalid billing cursor")
                    cursor = next
                } while (cursor != null)
                end = from
            }
        }
        try {
            collect(null)
        } catch (rejected: InvalidQuery) {
            // Some dashboards require a product. Never fall back mid-page or
            // commit a partially read product after a rejected continuation.
            if (pages != 1) throw rejected
            collect("cursor")
            val before = pages
            try {
                collect("grok-build")
            } catch (unsupported: InvalidQuery) {
                if (pages != before + 1) throw unsupported
            }
        }
        return GrokTokenHistory(totals, models.mapValues { it.value.toMap() })
    }

    private companion object {
        const val ORIGIN = "https://cursor.com"
    }
}
