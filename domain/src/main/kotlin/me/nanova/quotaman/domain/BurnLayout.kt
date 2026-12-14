package me.nanova.quotaman.domain

import java.time.LocalDate

const val BURN_CELL_DP = 24
const val BURN_CONTROL_DP = 48
const val BURN_SUMMARY_DP = 20

data class BurnLayout(
    val columns: Int,
    val rows: Int,
    val compact: Boolean,
    val panelWidth: Float,
    val padding: Int,
) {
    val sidePanel get() = panelWidth > 0
    val chartWidth get() = columns * BURN_CELL_DP
    val chartHeight get() = rows * BURN_CELL_DP

    // Keep Monday-first columns when a whole week fits. Short grids show
    // consecutive days in reading order, ending with today at bottom right.
    fun startDate(today: LocalDate): LocalDate {
        val trailing = if (rows == 7) 7 - today.dayOfWeek.value else 0
        return today.minusDays(columns * rows - 1L - trailing)
    }

    fun column(index: Int) = if (rows == 7) index / 7 else index % columns
    fun row(index: Int) = if (rows == 7) index % 7 else index / columns
}

/** All measurements are dp. Only whole cells can be added or removed. */
fun burnLayout(width: Float, height: Float): BurnLayout {
    val side = width >= 260 && height >= 156 && height < 280 && width >= height * 1.45f
    val panel = if (side) (width * .32f).coerceIn(108f, 160f) else 0f
    val compact = !side && height < 280
    val padding = if (compact) 6 else 8
    val controls = when {
        side -> 0
        compact -> BURN_CONTROL_DP + BURN_SUMMARY_DP
        else -> BURN_CONTROL_DP * 2
    }
    val columns = ((width - 2 * padding - panel) / BURN_CELL_DP).toInt().coerceIn(1, 13)
    val rows = ((height - 2 * padding - controls) / BURN_CELL_DP).toInt().coerceIn(1, 7)
    return BurnLayout(columns, rows, compact, panel, padding)
}
