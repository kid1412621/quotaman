package me.nanova.quotaman.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.DailyReport

// GitHub takes one UTC date per report. Check today after each monthly quota
// refresh and revisit the last two closed days for late billing corrections.
internal fun Account.pendingCopilotDates(now: Instant): List<LocalDate> {
    val today = now.atZone(ZoneOffset.UTC).toLocalDate()
    val refreshedAt = reading?.fetchedAt ?: return emptyList()
    return (0L..90L).map(today::minusDays).filter { date ->
        val report = dailyReports[date]
        val checked = report?.checkedAt ?: return@filter true
        if ("tokens:tokens" in report.values && date !in modelTokens) return@filter true
        if (date == today) checked < refreshedAt
        else checked.atZone(ZoneOffset.UTC).toLocalDate() < minOf(today, date.plusDays(2))
    }
}

internal fun Account.withCopilotReport(
    date: LocalDate,
    values: Map<String, Double>,
    now: Instant,
    models: Map<String, Double> = emptyMap(),
): Account {
    val today = now.atZone(ZoneOffset.UTC).toLocalDate()
    val range = today.minusDays(90)..today
    if (date !in range) return this
    val report = DailyReport(now, dailyReports[date]?.values.orEmpty() + values)
    return copy(
        dailyReports = dailyReports.filterKeys { it in range } + (date to report),
        modelTokens = modelTokens.filterKeys { it in range } + (date to models.filterValues { it.isFinite() && it >= 0 }),
    )
}
