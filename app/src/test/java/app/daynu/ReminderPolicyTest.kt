package app.daynu

import app.daynu.data.*
import app.daynu.reminders.*
import java.time.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class ReminderPolicyTest {
    private val utc = ZoneOffset.UTC
    private val day = LocalDate.parse("2026-11-23")
    private fun time(hour: Int) = day.atStartOfDay(utc).plusHours(hour.toLong()).toInstant().toEpochMilli()
    private val span = Span(day,time(4),time(28))
    private val defaults = ReminderSettings(enabled=true, pending=true)
    private fun goal(id: String, status: String = PENDING) = Goal(id=id, day=span.key, title="Meta $id", status=status, created=time(8))
    private fun state(vararg goals: Goal) = ReminderDay(span, goals.toList(), 0, true)

    @Test fun openingWaitsForWallClockSilenceAndRespectsJourneyAndExistingGoals() {
        assertEquals(ReminderPlan(time(8)),planReminder(state(),defaults,time(4),utc,Delivery()))
        assertEquals(ReminderKind.Start,planReminder(state(),defaults,time(8),utc,Delivery()).kind)
        assertEquals(ReminderPlan(span.end),planReminder(state(),defaults,time(8),utc,Delivery(span.key,greeted=true)))
        assertEquals(ReminderPlan(span.end),planReminder(state(goal("a",DONE)),defaults,time(8),utc,Delivery()))
        assertEquals(ReminderPlan(span.end),planReminder(state().copy(removed=1),defaults,time(8),utc,Delivery()))
        assertEquals(ReminderPlan(span.end),planReminder(state().copy(open=false),defaults,time(8),utc,Delivery()))
        assertEquals(ReminderPlan(null),planReminder(state(),defaults.copy(enabled=false),time(8),utc,Delivery()))
        assertEquals(ReminderPlan(time(7)),planReminder(state(),defaults,time(4),ZoneOffset.ofHours(1),Delivery()))
    }

    @Test fun remindersRespectSpacingCapQuietTimeAndActualPendingState() {
        val today=state(goal("a"),goal("b"))
        assertEquals(ReminderPlan(time(10)),planReminder(today,defaults,time(8),utc,Delivery()))
        assertEquals(ReminderKind.Pending,planReminder(today,defaults,time(10),utc,Delivery()).kind)
        assertEquals(ReminderPlan(time(12)),planReminder(today,defaults,time(10),utc,Delivery(span.key,count=1,lastAt=time(10))))
        assertEquals(ReminderKind.Pending,planReminder(today,defaults,time(22),utc,Delivery()).kind)
        assertEquals(ReminderPlan(span.end),planReminder(today,defaults,time(23),utc,Delivery()))
        assertEquals(ReminderPlan(span.end),planReminder(today,defaults,time(15),utc,Delivery(span.key,count=3)))
        assertEquals(ReminderPlan(span.end),planReminder(state(goal("a",DONE),goal("b",CANCELLED)),
            defaults,time(15),utc,Delivery()))
        assertEquals("b",pickGoal(today,"a")?.id)
        assertEquals("a",pickGoal(state(goal("a")),"a")?.id)
        assertEquals(null,pickGoal(state(goal("a",DONE)),"a"))
    }

    @Test fun handlesDstAndDifferentLocalCutWithoutSchedulingDuringQuietTime() {
        val madrid=ZoneId.of("Europe/Madrid")
        val date=LocalDate.parse("2026-03-29")
        val initial=Instant.parse("2026-03-29T00:15:00Z").toEpochMilli()
        val afterGap=Instant.parse("2026-03-29T01:00:00Z").toEpochMilli()
        val dstDay=ReminderDay(Span(date,initial,initial+86_400_000), emptyList(),0,true)
        val quiet=defaults.copy(quietStart=23*60,quietEnd=150)
        assertEquals(ReminderPlan(afterGap),planReminder(dstDay,quiet,initial,madrid,Delivery()))
        val sameStartAndEnd=defaults.copy(quietStart=22*60,quietEnd=22*60)
        assertEquals(ReminderKind.Start,planReminder(state(),sameStartAndEnd,time(4),utc,Delivery()).kind)
    }

    @Test fun humorProgressionAndPrivacyAndNoRepeatedTemplates() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val sarcastic = defaults.copy(tone = Tone.Wry)
        assertEquals(Tone.Kind,messageTone(sarcastic,span,time(8),utc))
        assertEquals(Tone.Playful,messageTone(sarcastic,span,time(14),utc))
        assertEquals(Tone.Wry,messageTone(sarcastic,span,time(19),utc))
        assertEquals(Tone.Playful,messageTone(defaults.copy(tone=Tone.Playful),span,time(21),utc))
        assertEquals(Tone.Kind,messageTone(defaults,span,time(21),utc))
        for (tone in Tone.entries) {
            val keys=mutableSetOf<String>()
            var previous=""
            val random=Random(42)
            repeat(200) {
                val message=reminderMessage(context, ReminderKind.Pending,tone,null,previous,random)
                assertNotEquals(previous,message.key)
                assertFalse(message.text.contains("%s"))
                keys += message.key
                previous=message.key
            }
            assertEquals(12,keys.size)
        }
        assertTrue((0..100).any { reminderMessage(context, ReminderKind.Pending,Tone.Kind,"SECRETO","",Random(it)).text.contains("SECRETO") })
    }

    @Test fun newUserDefaultsAndExistingPreferencesArePreserved() {
        val fresh = ReminderSettings()
        assertTrue(fresh.enabled)
        assertTrue(fresh.newDay)
        assertTrue(fresh.pending)
        assertEquals(23 * 60, fresh.quietStart)
        assertEquals(8 * 60, fresh.quietEnd)
        assertEquals(Tone.Kind, fresh.tone)
        assertFalse(fresh.titles)
        assertTrue(fresh.quiet(23 * 60))
        assertTrue(fresh.quiet(7 * 60 + 59))
        assertFalse(fresh.quiet(8 * 60))
        assertFalse(fresh.quiet(22 * 60 + 59))

        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val store = ReminderStore(context, PersonalSpace.Account("11111111-1111-4111-8111-111111111111"))
        assertEquals(fresh, store.settings())

        // Voluntary disable and custom quiet hours must be preserved even if onboarding default helper runs.
        val custom = fresh.copy(enabled = false, pending = false, quietStart = 21 * 60, quietEnd = 9 * 60)
        store.restore(custom)
        store.enableDefaultsForNewUser()
        assertEquals(custom, store.settings())
        assertFalse(store.showInvitation())
    }
}
