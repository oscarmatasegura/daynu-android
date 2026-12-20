package app.daynu.social

import app.daynu.data.Span
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class SharedGoalScheduleTest {
    private fun item(
        status: String = "active",
        targetDate: LocalDate? = null,
        targetZone: String? = null,
        targetAt: Instant? = null,
        myDone: Boolean = false,
        peerDone: Boolean = false
    ) = SharedGoalItem(
        id = "goal-1",
        peerId = "peer-1",
        peerName = "Alex",
        peerAlias = "alex",
        peerAvatar = null,
        status = status,
        version = 2,
        revision = 1,
        title = "Sunrise hike",
        description = "",
        targetDate = targetDate,
        targetZone = targetZone,
        targetAt = targetAt,
        opensAt = targetAt,
        myDone = myDone,
        peerDone = peerDone
    )

    @Test
    fun projectsFullDayTimedAndUndatedGoalsDeterministically() {
        val madrid = ZoneId.of("Europe/Madrid")
        val dayDate = LocalDate.of(2026, 12, 5)
        // Logical Daynu day with 04:00 cutoff: [2026-12-05 04:00, 2026-12-06 04:00)
        val start = ZonedDateTime.of(2026, 12, 5, 4, 0, 0, 0, madrid).toInstant().toEpochMilli()
        val end = ZonedDateTime.of(2026, 12, 6, 4, 0, 0, 0, madrid).toInstant().toEpochMilli()
        val span = Span(dayDate, start, end)

        // Pending and scheduled goals never project into Today.
        assertFalse(item(status = "pending", targetDate = dayDate, targetZone = "Europe/Madrid").appliesToToday(span))
        assertFalse(item(status = "scheduled", targetDate = dayDate.plusDays(1), targetZone = "Europe/Madrid").appliesToToday(span))

        // Full-day dated goal projects strictly on matching logical date.
        assertTrue(item(status = "active", targetDate = dayDate, targetZone = "Europe/Madrid").appliesToToday(span))
        assertFalse(item(status = "active", targetDate = dayDate.minusDays(1), targetZone = "Europe/Madrid").appliesToToday(span))

        // Timed goal at 01:30 on Dec 6 Madrid still belongs to Dec 5 logical day (before 04:00 cutoff).
        val lateNight = ZonedDateTime.of(2026, 12, 6, 1, 30, 0, 0, madrid).toInstant()
        assertTrue(item(status = "active", targetDate = dayDate.plusDays(1), targetZone = "Europe/Madrid", targetAt = lateNight).appliesToToday(span))

        // Undated active goal projects into Today; undated completed goal drops out of Today.
        assertTrue(item(status = "active").appliesToToday(span))
        assertFalse(item(status = "completed", myDone = true, peerDone = true).appliesToToday(span))
    }

    @Test
    fun detectsTimezoneDifferenceForDisplay() {
        val madrid = ZoneId.of("Europe/Madrid")
        val ny = ZoneId.of("America/New_York")
        val goal = item(targetDate = LocalDate.of(2026, 12, 5), targetZone = "Europe/Madrid")
        assertFalse(goal.differsFromZone(madrid))
        assertTrue(goal.differsFromZone(ny))
    }
}
