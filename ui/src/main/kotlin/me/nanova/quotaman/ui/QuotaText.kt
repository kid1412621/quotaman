package me.nanova.quotaman.ui

import androidx.compose.ui.text.TextStyle
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.AccountStatus
import me.nanova.quotaman.domain.Allowance
import me.nanova.quotaman.domain.AppSettings
import me.nanova.quotaman.domain.CopilotMetric
import me.nanova.quotaman.domain.QuotaDateFormat
import me.nanova.quotaman.domain.QuotaStatus
import me.nanova.quotaman.domain.QuotaValueMode
import me.nanova.quotaman.domain.Reading
import me.nanova.quotaman.domain.UsageKind
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val Allowance.isCopilotQuota: Boolean
    get() = kind == UsageKind.INCLUDED && (id.startsWith("copilot_") || id == CopilotMetric.REQUESTS.id)

fun Allowance.valueText(mode: QuotaValueMode = QuotaValueMode.REMAINING): String {
    val showUsed = valueLabel(mode) == "used"
    val count = if (showUsed) used ?: left?.let { count -> capacity?.minus(count) } else left
    val fraction = if (showUsed) fractionUsed else fractionLeft
    return when {
        isCopilotQuota && fraction != null ->
            NumberFormat.getPercentInstance().apply { maximumFractionDigits = 2 }.format(fraction)
        id == "copilot_chat" && count != null -> number(count)
        unit != "%" && count != null -> "${number(count)} $unit"
        fraction != null -> number(fraction * 100) + "%"
        count != null -> number(count) + if (unit == "%") "%" else " $unit"
        else -> "Unavailable"
    }
}

internal fun Allowance.quotaBreakdown(): String? {
    val limit = capacity?.takeIf { it > 0 } ?: return null
    if (!isCopilotQuota || unit == "%" || fractionLeft == null) return null
    val consumed = used ?: left?.let { limit - it }
    return listOfNotNull(
        consumed?.let { "${number(it)} used" },
        left?.let { "${number(it)} remaining" },
        "${number(limit)} total",
    ).joinToString(" · ")
}

internal fun Allowance.valueLabel(mode: QuotaValueMode): String = when {
    mode == QuotaValueMode.USED && (used != null || fractionUsed != null) -> "used"
    left != null || fractionLeft != null -> "remaining"
    used != null -> "used"
    else -> ""
}

fun Allowance.displayedFraction(mode: QuotaValueMode): Double? = when (mode) {
    QuotaValueMode.REMAINING -> fractionLeft
    QuotaValueMode.USED -> fractionUsed
}

fun Allowance.displayLabel(): String {
    // Older cached Codex readings have capitalized quota window names after the model name.
    val window = label.substringAfterLast(" · ", "")
    return when (window) {
        "Weekly limit", "Primary limit", "Secondary limit" -> label.dropLast(window.length) + window.lowercase()
        else -> label
    }
}

fun Allowance.resetText(now: Instant, format: QuotaDateFormat): String = resetsAt?.let { reset ->
    if (format == QuotaDateFormat.RELATIVE) {
        val duration = Duration.between(now, reset).abs()
        val time = when {
            duration.toDays() > 0 -> "${duration.toDays()} d"
            duration.toHours() > 0 -> "${duration.toHours()} hr"
            duration.toMinutes() > 0 -> "${duration.toMinutes()} min"
            else -> "less than a minute"
        }
        if (reset > now) "Resets in $time" else "Reset was $time ago"
    } else {
        val date = localTime(reset, format)
        if (reset > now) "Resets $date" else "Reset time passed · $date"
    }
} ?: "Reset unavailable"

fun Allowance.widgetSummary(now: Instant, settings: AppSettings): String {
    val mode = settings.quotaValueMode
    val value = listOf(valueText(mode), valueLabel(mode)).filter(String::isNotEmpty).joinToString(" ")
    return "$value · ${resetText(now, settings.quotaDateFormat)}"
}

internal fun TextStyle.scaleQuotaText(settings: AppSettings): TextStyle {
    val scale = settings.quotaTextSize.scale
    return copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale)
}

fun Account.connectionText(): String = when {
    updatesDelayed -> "Updates delayed"
    showingCache -> "Cached"
    else -> status.statusText()
}

fun Account.refreshSummary(now: Instant, intervalMinutes: Int): String {
    val last = reading ?: return if (status == AccountStatus.CONNECTED) "No successful refresh" else status.statusText()
    if (showingCache) {
        val prefix = if (updatesDelayed) "Updates delayed · " else ""
        return "${prefix}Cached · updated ${last.ageText(now)}"
    }
    val updated = last.updatedText(now, intervalMinutes)
    return if (status == AccountStatus.CONNECTED) updated else "$updated · ${status.statusText()}"
}

private fun Reading.ageText(now: Instant): String {
    val minutes = Duration.between(fetchedAt, now).toMinutes().coerceAtLeast(0)
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 1440 -> "${minutes / 60} hr ago"
        else -> "${minutes / 1440} d ago"
    }
}

fun Reading.updatedText(now: Instant, intervalMinutes: Int = 30): String {
    val age = ageText(now)
    return if (isStale(now, intervalMinutes)) "Stale · updated $age" else "Updated $age"
}

internal fun localTime(instant: Instant, format: QuotaDateFormat): String = DateTimeFormatter
    .ofLocalizedDateTime(if (format == QuotaDateFormat.NUMERIC) FormatStyle.SHORT else FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault())
    .format(instant)

fun allowanceStatusTag(status: QuotaStatus, stale: Boolean): String? = when {
    stale && status == QuotaStatus.AVAILABLE -> "Stale"
    status == QuotaStatus.AVAILABLE || status == QuotaStatus.LOW || status == QuotaStatus.EXHAUSTED -> status.label
    else -> null
}

fun AccountStatus.compactStatusText(): String = when (this) {
    AccountStatus.DISCONNECTED -> "Disconnected"
    AccountStatus.CONNECTED -> "Connected"
    AccountStatus.SIGN_IN_EXPIRED -> "Sign-in expired"
    AccountStatus.REFRESH_FAILED -> "Refresh failed"
    AccountStatus.METRICS_UNAVAILABLE -> "Unavailable"
    AccountStatus.BILLING_ACCESS_UNAVAILABLE -> "Billing unavailable"
}

fun widgetTrailingValue(value: String, account: Account?, stale: Boolean, demo: Boolean): String = when {
    demo || !stale -> value
    account?.updatesDelayed == true -> "$value · Delayed"
    account?.showingCache == true -> "$value · Cached"
    account != null && account.status != AccountStatus.CONNECTED -> account.status.compactStatusText()
    else -> "$value · Stale"
}

fun AccountStatus.statusText(): String = when (this) {
    AccountStatus.DISCONNECTED -> "Disconnected"
    AccountStatus.CONNECTED -> "Connected"
    AccountStatus.SIGN_IN_EXPIRED -> "Sign-in expired"
    AccountStatus.REFRESH_FAILED -> "Refresh failed"
    AccountStatus.METRICS_UNAVAILABLE -> "Metrics unavailable"
    AccountStatus.BILLING_ACCESS_UNAVAILABLE -> "Billing unavailable · Check Plan read access"
}

internal fun number(value: Double): String =
    if (value > 0 && value < 0.1) "<0.1"
    else NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value)
