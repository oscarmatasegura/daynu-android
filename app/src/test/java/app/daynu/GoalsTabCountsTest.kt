package app.daynu

import app.daynu.data.PeriodGoal
import app.daynu.data.periodStart
import app.daynu.social.SharedGoalItem
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class GoalsTabCountsTest {

    private fun shared(id: String, status: String) = SharedGoalItem(
        id = id,
        peerId = "peer-1",
        peerName = "Alex",
        peerAlias = "alex",
        peerAvatar = null,
        status = status,
        version = 1,
        revision = 1,
        title = "Shared $id",
        description = "",
        targetDate = null,
        targetZone = null,
        targetAt = null,
        opensAt = null,
        myDone = false,
        peerDone = false
    )

    @Test
    fun countsOnlyPendingGoalsInCurrentWeekAndMonthAndAllPendingSharedGoals() {
        val today = LocalDate.of(2026, 12, 2) // Wednesday
        val thisWeek = periodStart(today, "Semana").toString()
        val nextWeek = periodStart(today.plusWeeks(1), "Semana").toString()
        val lastWeek = periodStart(today.minusWeeks(1), "Semana").toString()
        val thisMonth = periodStart(today, "Mes").toString()
        val nextMonth = periodStart(today.plusMonths(1), "Mes").toString()
        val lastMonth = periodStart(today.minusMonths(1), "Mes").toString()

        val periods = listOf(
            // Current week: 2 pending, 1 completed
            PeriodGoal("w1", "Semana", thisWeek, "Run", "km", target = 3, value = 1),
            PeriodGoal("w2", "Semana", thisWeek, "Read", "", target = 1, value = 0),
            PeriodGoal("w3", "Semana", thisWeek, "Done week", "", target = 2, value = 2),
            // Upcoming & past weeks: must NOT be counted
            PeriodGoal("w4", "Semana", nextWeek, "Next week", "", target = 1, value = 0),
            PeriodGoal("w5", "Semana", lastWeek, "Past week", "", target = 1, value = 0),
            // Current month: 1 pending, 1 completed
            PeriodGoal("m1", "Mes", thisMonth, "Books", "", target = 2, value = 1),
            PeriodGoal("m2", "Mes", thisMonth, "Done month", "", target = 1, value = 1),
            // Upcoming & past months: must NOT be counted
            PeriodGoal("m3", "Mes", nextMonth, "Next month", "", target = 1, value = 0),
            PeriodGoal("m4", "Mes", lastMonth, "Past month", "", target = 1, value = 0)
        )

        val sharedGoals = listOf(
            shared("s1", "active"),
            shared("s2", "active"),
            shared("s3", "scheduled"),
            shared("s4", "completed"),
            shared("s5", "cancelled")
        )

        val counts = computeGoalsTabCounts(periods, today, sharedGoals)
        assertEquals(2, counts.pendingWeek)
        assertEquals(1, counts.pendingMonth)
        assertEquals(3, counts.pendingShared)
    }

    @Test
    fun returnsZerosWhenEverythingIsCompletedOrEmpty() {
        val today = LocalDate.of(2026, 12, 2)
        val thisWeek = periodStart(today, "Semana").toString()
        val thisMonth = periodStart(today, "Mes").toString()

        val counts = computeGoalsTabCounts(
            periods = listOf(
                PeriodGoal("w1", "Semana", thisWeek, "Done", "", target = 1, value = 1),
                PeriodGoal("m1", "Mes", thisMonth, "Done", "", target = 3, value = 3)
            ),
            today = today,
            sharedGoals = listOf(shared("s1", "completed"))
        )

        assertEquals(GoalsTabCounts(pendingWeek = 0, pendingMonth = 0, pendingShared = 0), counts)
    }

    @Test
    fun mapsAllEightPendingCombinationsToConcentricRingColors() {
        val today = LocalDate.of(2026, 12, 2)
        val thisWeek = periodStart(today, "Semana").toString()
        val thisMonth = periodStart(today, "Mes").toString()
        val expectedInactive = Muted.copy(alpha = 0.45f)

        val combinations = listOf(
            Triple(false, false, false),
            Triple(true, false, false),
            Triple(false, true, false),
            Triple(false, false, true),
            Triple(true, true, false),
            Triple(true, false, true),
            Triple(false, true, true),
            Triple(true, true, true)
        )

        combinations.forEach { (hasWeek, hasMonth, hasShared) ->
            val periods = buildList {
                if (hasWeek) add(PeriodGoal("w1", "Semana", thisWeek, "Weekly", "", target = 1, value = 0))
                if (hasMonth) add(PeriodGoal("m1", "Mes", thisMonth, "Monthly", "", target = 1, value = 0))
            }
            val sharedGoals = if (hasShared) listOf(shared("s1", "scheduled")) else emptyList()

            val rings = computeGoalsTabCounts(periods, today, sharedGoals).toIconRings()
            assertEquals(GoalsIconRings(hasWeek, hasMonth, hasShared), rings)
            assertEquals(if (hasWeek) Gold else expectedInactive, rings.innerColor())
            assertEquals(if (hasMonth) Gold else expectedInactive, rings.middleColor())
            assertEquals(if (hasShared) Gold else expectedInactive, rings.outerColor())
        }
    }
}
