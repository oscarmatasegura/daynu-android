package app.daynu

import app.daynu.data.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class CalendarTest {
    private fun calendar(minute: Int, zone: String = "Europe/Madrid") =
        DayCalendar(listOf(CutRule(Long.MIN_VALUE, minute, zone)))
    @Test fun daylightSavingGapAndOverlapHaveASingleBoundary() {
        val cal = calendar(150)
        assertEquals(Instant.parse("2026-03-29T01:00:00Z").toEpochMilli(), cal.boundary(LocalDate.parse("2026-03-29")))
        assertEquals(Instant.parse("2026-10-25T00:30:00Z").toEpochMilli(), cal.boundary(LocalDate.parse("2026-10-25")))
        assertEquals("2026-10-25", cal.at(Instant.parse("2026-10-25T01:10:00Z").toEpochMilli()).key)
    }
    @Test fun proposedCutNeverBackdatesNextDay() {
        val cal = calendar(240)
        val sunday3 = ZonedDateTime.parse("2026-11-22T03:00:00+01:00[Europe/Madrid]").toInstant().toEpochMilli()
        assertEquals("2026-11-21",cal.at(sunday3).key)
        assertEquals(LocalDate.parse("2026-11-23").toEpochDay(),cal.change(sunday3,120).fromDay)
        assertEquals(LocalDate.parse("2026-11-22").toEpochDay(),cal.change(sunday3,360).fromDay)
    }
    @Test fun consecutiveIntervalsPartitionTimeThroughRuleChanges() {
        for (zone in listOf("Europe/Madrid","America/New_York","Australia/Lord_Howe","Asia/Kathmandu")) {
            val start = LocalDate.parse("2025-01-01")
            val rules = mutableListOf(CutRule(Long.MIN_VALUE,240,zone))
            for (offset in 1L..700L step 13) rules += CutRule(start.plusDays(offset).toEpochDay(), (offset*17%1440).toInt(),zone)
            val cal = DayCalendar(rules)
            repeat(730) { i ->
                val s = cal.span(start.plusDays(i.toLong()))
                assertTrue(s.end > s.start)
                assertEquals(s, cal.at(s.start))
                assertEquals(s, cal.at(s.end-1))
                assertEquals(s, cal.at((s.start+s.end)/2))
                assertEquals(s.end,cal.at(s.end).start)
            }
        }
    }
    @Test fun beforeMondayCutStillBelongsToPreviousWeekAndMonth() {
        val s = calendar(240).at(Instant.parse("2026-05-31T23:59:59Z").toEpochMilli())
        assertEquals("2026-05-31",s.key)
        assertEquals("2026-05-25",periodStart(s.date,"Semana").toString())
        assertEquals("2026-05-01",periodStart(s.date,"Mes").toString())
    }
}
