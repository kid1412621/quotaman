package me.nanova.quotaman.domain

import java.time.LocalDate

private const val MIN_BURN_CELL_DP = 20
private const val MAX_BURN_CELL_DP = 26
private const val STACKED_SUMMARY_DP = 44
private const val INLINE_SUMMARY_DP = 36
const val BURN_CONTROL_DP = 48

data class BurnLayout(
    val columns: Int,
    val rows: Int,
    val stackedSummary: Boolean,
    val panelWidth: Float,
    val padding: Int,
    val cellSize: Float,
) {
    val sidePanel get() = panelWidth > 0
    val summaryHeight get() = if (stackedSummary) STACKED_SUMMARY_DP else INLINE_SUMMARY_DP
    val chartWidth get() = columns * cellSize
    val chartHeight get() = rows * cellSize

    // Keep Monday-first columns when a whole week fits. Short grids show
    // consecutive days in reading order, ending with today at bottom right.
    fun startDate(today: LocalDate): LocalDate {
        val trailing = if (rows == 7) 7 - today.dayOfWeek.value else 0
        return today.minusDays(columns * rows - 1L - trailing)
    }

    fun column(index: Int) = if (rows == 7) index / 7 else index % columns
    fun row(index: Int) = if (rows == 7) index % 7 else index / columns
}

/** Fit whole cells, then use spare room to enlarge the chart within the widget. */
fun burnLayout(width: Float, height: Float): BurnLayout {
    val side = width >= 260 && height >= 156 && height < 280 && width >= height * 1.45f
    val panel = if (side) (width * .36f).coerceIn(126f, 160f) else 0f
    val padding = 8
    val stackedSummary = side || width < 240 || height < 156
    val summaryHeight = if (stackedSummary) STACKED_SUMMARY_DP else INLINE_SUMMARY_DP
    val controls = if (side) 0 else BURN_CONTROL_DP + summaryHeight
    val chartWidth = width - 2 * padding - panel
    val chartHeight = height - 2 * padding - controls
    val columns = (chartWidth / MIN_BURN_CELL_DP).toInt().coerceIn(1, 13)
    val rows = (chartHeight / MIN_BURN_CELL_DP).toInt().coerceIn(1, 7)
    val cellSize = minOf(chartWidth / columns, chartHeight / rows, MAX_BURN_CELL_DP.toFloat())
        .coerceAtLeast(MIN_BURN_CELL_DP.toFloat())
    return BurnLayout(columns, rows, stackedSummary, panel, padding, cellSize)
}
