package app.daynu.reminders

import app.daynu.data.CutRule
import app.daynu.data.DayCalendar
import app.daynu.data.PersonalSpace
import app.daynu.social.SharedGoalItem
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SharedGoalReminderPolicyTest {

    private fun calendar(minute: Int, zone: String): DayCalendar =
        DayCalendar(listOf(CutRule(fromDay = LocalDate.of(2026, 1, 1).toEpochDay(), minute = minute, zone = zone)))

    private fun scheduledGoal(
        id: String = "goal-1",
        targetDate: LocalDate? = LocalDate.of(2026, 12, 5),
        targetAtMillis: Long? = null,
        status: String = "scheduled",
        myDone: Boolean = false,
        title: String = "Correr 5 km",
        peerName: String = "Marta",
        peerAlias: String = "marta"
    ) = ScheduledSharedGoalReminder(
        goalId = id,
        peerId = "peer-1",
        peerName = peerName,
        peerAlias = peerAlias,
        title = title,
        targetDate = targetDate,
        targetAtMillis = targetAtMillis,
        status = status,
        myDone = myDone
    )

    @Test
    fun schedulesForPersonalizedDayStartTimezoneAndQuietHours() {
        val madrid = ZoneId.of("Europe/Madrid")
        val calMadrid = calendar(minute = 4 * 60, zone = madrid.id)
        val settings = ReminderSettings(enabled = true, sharedGoalStart = true, quietStart = 23 * 60, quietEnd = 8 * 60)
        val goal = scheduledGoal(targetDate = LocalDate.of(2026, 12, 5))

        // Day before: scheduled for 08:00 Europe/Madrid (04:00 day start pushed out of quiet hours)
        val dayBefore = LocalDate.of(2026, 12, 4).atTime(18, 0).atZone(madrid).toInstant().toEpochMilli()
        val expectedMadridWakeup = LocalDate.of(2026, 12, 5).atTime(8, 0).atZone(madrid).toInstant().toEpochMilli()
        val beforePlan = planSharedGoalReminders(listOf(goal), calMadrid, settings, dayBefore, madrid, emptySet())
        assertTrue(beforePlan.due.isEmpty())
        assertEquals(expectedMadridWakeup, beforePlan.nextAt)

        // At 08:00 Europe/Madrid: due immediately
        val duePlan = planSharedGoalReminders(listOf(goal), calMadrid, settings, expectedMadridWakeup, madrid, emptySet())
        assertEquals(1, duePlan.due.size)
        assertEquals("goal-1:2026-12-05", duePlan.due.first().deliveryKey)

        // With quiet hours disabled, fires right at custom day start (06:30 in America/New_York)
        val ny = ZoneId.of("America/New_York")
        val calNy = calendar(minute = 6 * 60 + 30, zone = ny.id)
        val noQuiet = settings.copy(quietStart = 0, quietEnd = 0)
        val nyBefore = LocalDate.of(2026, 12, 5).atTime(6, 0).atZone(ny).toInstant().toEpochMilli()
        val nyStart = LocalDate.of(2026, 12, 5).atTime(6, 30).atZone(ny).toInstant().toEpochMilli()
        assertEquals(nyStart, planSharedGoalReminders(listOf(goal), calNy, noQuiet, nyBefore, ny, emptySet()).nextAt)
        assertEquals(1, planSharedGoalReminders(listOf(goal), calNy, noQuiet, nyStart, ny, emptySet()).due.size)
    }

    @Test
    fun avoidsDuplicatesAndHandlesRescheduleCancelCompleteAndPreferences() {
        val utc = ZoneOffset.UTC
        val cal = calendar(minute = 4 * 60, zone = "UTC")
        val settings = ReminderSettings(enabled = true, sharedGoalStart = true, quietStart = 0, quietEnd = 0)
        val dec5Start = LocalDate.of(2026, 12, 5).atTime(4, 0).atZone(utc).toInstant().toEpochMilli()
        val dec10Start = LocalDate.of(2026, 12, 10).atTime(4, 0).atZone(utc).toInstant().toEpochMilli()
        val goalDec5 = scheduledGoal(targetDate = LocalDate.of(2026, 12, 5))

        // Already delivered for Dec 5 -> no duplicate
        val delivered = setOf("goal-1:2026-12-05")
        val dupPlan = planSharedGoalReminders(listOf(goalDec5), cal, settings, dec5Start, utc, delivered)
        assertTrue(dupPlan.due.isEmpty())
        assertNull(dupPlan.nextAt)
        assertEquals("goal-1:2026-12-05", dupPlan.activeDeliveryKeys["goal-1"])

        // Rescheduled to Dec 10 -> new delivery key & future wakeup
        val goalDec10 = goalDec5.copy(targetDate = LocalDate.of(2026, 12, 10))
        val movedPlan = planSharedGoalReminders(listOf(goalDec10), cal, settings, dec5Start, utc, delivered)
        assertTrue(movedPlan.due.isEmpty())
        assertEquals(dec10Start, movedPlan.nextAt)
        assertEquals("goal-1:2026-12-10", movedPlan.activeDeliveryKeys["goal-1"])

        // Completed or myDone -> excluded so active notification is cancelled
        val completedPlan = planSharedGoalReminders(listOf(goalDec5.copy(status = "completed")), cal, settings, dec5Start, utc, emptySet())
        assertTrue(completedPlan.due.isEmpty())
        assertTrue(completedPlan.activeDeliveryKeys.isEmpty())
        val myDonePlan = planSharedGoalReminders(listOf(goalDec5.copy(myDone = true)), cal, settings, dec5Start, utc, emptySet())
        assertTrue(myDonePlan.due.isEmpty())
        assertTrue(myDonePlan.activeDeliveryKeys.isEmpty())

        // Disabled preference -> excluded
        val offPlan = planSharedGoalReminders(listOf(goalDec5), cal, settings.copy(sharedGoalStart = false), dec5Start, utc, emptySet())
        assertTrue(offPlan.due.isEmpty())
        assertNull(offPlan.nextAt)
    }

    @Test
    fun respectsPrivacyPreferenceForGoalTitleAndParticipantName() {
        val context = RuntimeEnvironment.getApplication()
        val goal = scheduledGoal(title = "Leer 20 páginas", peerName = "Sofía")

        val privateMsg = sharedGoalReminderMessage(context, goal, includeTitles = false)
        assertFalse(privateMsg.text.contains("Leer 20 páginas"))
        assertFalse(privateMsg.text.contains("Sofía"))

        val namedMsg = sharedGoalReminderMessage(context, goal, includeTitles = true)
        assertTrue(namedMsg.text.contains("Leer 20 páginas"))
        assertTrue(namedMsg.text.contains("Sofía"))
    }

    @Test
    fun storeSyncIsIdempotentAndBackupPreservesDefault() {
        val context = RuntimeEnvironment.getApplication()
        val space = PersonalSpace.Account("22222222-2222-4222-8222-222222222222")
        val store = ReminderStore(context, space)
        assertTrue(store.settings().sharedGoalStart)

        val item = SharedGoalItem(
            id = "g-1",
            peerId = "p-1",
            peerName = "Alex",
            peerAlias = "alex",
            peerAvatar = null,
            status = "scheduled",
            version = 1,
            revision = 1,
            title = "Paseo matutino",
            description = "",
            targetDate = LocalDate.of(2026, 12, 8),
            targetZone = "Europe/Madrid",
            targetAt = null,
            opensAt = Instant.parse("2026-12-08T00:00:00Z"),
            myDone = false,
            peerDone = false
        )
        assertTrue(store.syncSharedGoals(listOf(item)))
        assertFalse(store.syncSharedGoals(listOf(item))) // No change -> no extra work
        assertEquals(1, store.scheduledSharedGoals().size)

        // Removing or completing triggers a change
        assertTrue(store.syncSharedGoals(listOf(item.copy(status = "completed"))))
        assertTrue(store.scheduledSharedGoals().isEmpty())

        // Backup roundtrip & backward compatibility
        val json = ReminderSettings(sharedGoalStart = false).toBackup()
        assertFalse(reminderSettingsFromBackup(json).sharedGoalStart)
        val legacyJson = JSONObject(json.toString()).apply { remove("sharedGoalStart") }
        assertTrue(reminderSettingsFromBackup(legacyJson).sharedGoalStart)
    }
}
