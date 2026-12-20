package app.daynu.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentationTest {
    @Test
    fun longestStreakHandlesEmptySingleGapsAndUnsortedDates() {
        assertEquals(0, longestStreak(emptySet()))
        assertEquals(1, longestStreak(setOf("2026-11-10")))
        assertEquals(
            4,
            longestStreak(
                setOf(
                    "2026-11-05",
                    "2026-11-03",
                    "2026-11-04",
                    "2026-11-02",
                    "2026-11-10",
                    "2026-11-11",
                    "invalid-date"
                )
            )
        )
    }
}
