package me.nanova.quotaman.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BurnCalendarTest {
    private val grid = IntSize(390, 210)

    @Test fun daysRunDownEachWeekThenAcross() {
        for (day in 0..90) {
            val center = Offset((day / 7) * 30f + 15, (day % 7) * 30f + 15)
            assertEquals(day, grid.burnDayAt(center, 90))
        }
    }

    @Test fun draggingOutsideOrPastTodayDoesNotWrapToAnotherDay() {
        assertNull(grid.burnDayAt(Offset(-1f, 15f), 90))
        assertNull(grid.burnDayAt(Offset(45f, -1f), 90))
        assertNull(grid.burnDayAt(Offset(390f, 15f), 90))
        assertNull(grid.burnDayAt(Offset(15f, 210f), 90))
        assertEquals(84, grid.burnDayAt(Offset(375f, 15f), 84))
        assertNull(grid.burnDayAt(Offset(375f, 45f), 84))
    }
}
