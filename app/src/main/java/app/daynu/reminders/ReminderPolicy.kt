package app.daynu.reminders

import app.daynu.data.DayCalendar
import app.daynu.data.Goal
import app.daynu.data.PENDING
import app.daynu.data.Span
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

enum class Tone(val label: String) { Kind("Amable"), Playful("Con vacile"), Wry("Sarcástico") }

data class ReminderSettings(
    val enabled: Boolean = true,
    val newDay: Boolean = true,
    val pending: Boolean = true,
    val hours: Int = 2,
    val quietStart: Int = 23 * 60,
    val quietEnd: Int = 8 * 60,
    val tone: Tone = Tone.Kind,
    val titles: Boolean = false,
    val sharedGoalStart: Boolean = true
) {
    fun quiet(minute: Int) = when {
        quietStart == quietEnd -> false
        quietStart < quietEnd -> minute in quietStart until quietEnd
        else -> minute >= quietStart || minute < quietEnd
    }
}

data class ReminderDay(val span: Span, val goals: List<Goal>, val removed: Int, val open: Boolean)

internal data class Delivery(
    val day: String = "",
    val greeted: Boolean = false,
    val count: Int = 0,
    val lastAt: Long = 0,
    val lastGoal: String = "",
    val lastMessage: String = ""
) {
    fun forDay(key: String) = if (day == key) this else Delivery(key, lastGoal = lastGoal, lastMessage = lastMessage)
}

internal enum class ReminderKind { Start, Pending }
internal data class ReminderPlan(val next: Long?, val kind: ReminderKind? = null)

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE

internal fun ReminderSettings.allowed(at: Long, zone: ZoneId): Boolean {
    val local = Instant.ofEpochMilli(at).atZone(zone)
    return !quiet(local.hour * 60 + local.minute)
}

internal fun planReminder(
    day: ReminderDay?, settings: ReminderSettings, now: Long, zone: ZoneId, state: Delivery
): ReminderPlan {
    if (!settings.enabled || day == null || (!settings.newDay && !settings.pending)) return ReminderPlan(null)
    val span = day.span
    if (!day.open || state.day > span.key) return ReminderPlan(span.end)
    val current = state.forDay(span.key)
    val pending = day.goals.filter { it.status == PENDING }
    val (kind, due) = when {
        settings.newDay && !current.greeted && day.goals.isEmpty() && day.removed == 0 ->
            ReminderKind.Start to span.start
        settings.pending && current.count < 3 && pending.isNotEmpty() -> {
            val baseline = maxOf(pending.minOf { it.created }, span.start, current.lastAt)
            ReminderKind.Pending to baseline + settings.hours * HOUR
        }
        else -> return ReminderPlan(span.end)
    }
    var eligible = maxOf(now, due)
    // Advance by actual instants across DST gaps and repeated wall-clock minutes.
    while (eligible < span.end && !settings.allowed(eligible, zone)) {
        eligible = eligible - Math.floorMod(eligible, MINUTE) + MINUTE
    }
    return if (eligible >= span.end) ReminderPlan(span.end)
    else if (eligible <= now) ReminderPlan(now, kind)
    else ReminderPlan(eligible)
}

internal fun messageTone(settings: ReminderSettings, span: Span, now: Long, zone: ZoneId): Tone {
    if (settings.tone == Tone.Kind) return Tone.Kind
    var active = 0
    var elapsed = 0
    var tick = span.start
    while (tick < span.end) {
        if (settings.allowed(tick, zone)) {
            active++
            if (tick <= now) elapsed++
        }
        tick += MINUTE
    }
    val progress = if (active == 0) 0.0 else elapsed.toDouble() / active
    return when {
        progress < .25 -> Tone.Kind
        progress >= .65 && settings.tone == Tone.Wry -> Tone.Wry
        else -> Tone.Playful
    }
}

internal fun pickGoal(day: ReminderDay, last: String, random: Random = Random.Default): Goal? {
    val goals = day.goals.filter { it.status == PENDING }
    return goals.filterNot { it.id == last }.ifEmpty { goals }.randomOrNull(random)
}

internal data class ScheduledSharedGoalReminder(
    val goalId: String,
    val peerId: String,
    val peerName: String,
    val peerAlias: String,
    val title: String,
    val targetDate: LocalDate?,
    val targetAtMillis: Long?,
    val status: String,
    val myDone: Boolean
) {
    val isEligible: Boolean
        get() = status in setOf("scheduled", "active") && !myDone && (targetDate != null || targetAtMillis != null)

    val participantDisplay: String
        get() = peerName.trim().ifEmpty {
            peerAlias.trim().takeIf { it.isNotEmpty() }?.let { "@$it" }.orEmpty()
        }
}

internal data class DueSharedGoalReminder(
    val goal: ScheduledSharedGoalReminder,
    val dayKey: String,
    val deliveryKey: String
)

internal data class SharedGoalReminderPlan(
    val due: List<DueSharedGoalReminder>,
    val nextAt: Long?,
    val activeDeliveryKeys: Map<String, String>
)

internal fun sharedGoalReminderKey(goalId: String, dayKey: String): String = "$goalId:$dayKey"

internal fun sharedGoalSpan(goal: ScheduledSharedGoalReminder, calendar: DayCalendar): Span? = runCatching {
    when {
        goal.targetAtMillis != null -> calendar.at(goal.targetAtMillis)
        goal.targetDate != null -> calendar.span(goal.targetDate)
        else -> null
    }
}.getOrNull()

internal fun planSharedGoalReminders(
    goals: List<ScheduledSharedGoalReminder>,
    calendar: DayCalendar?,
    settings: ReminderSettings,
    now: Long,
    zone: ZoneId,
    deliveredKeys: Set<String>
): SharedGoalReminderPlan {
    if (!settings.enabled || !settings.sharedGoalStart || calendar == null || goals.isEmpty()) {
        return SharedGoalReminderPlan(emptyList(), null, emptyMap())
    }
    val due = mutableListOf<DueSharedGoalReminder>()
    val activeKeys = linkedMapOf<String, String>()
    var nextAt: Long? = null

    for (goal in goals) {
        if (!goal.isEligible) continue
        val span = sharedGoalSpan(goal, calendar) ?: continue
        if (span.end <= now) continue
        val key = sharedGoalReminderKey(goal.goalId, span.key)
        activeKeys[goal.goalId] = key
        if (key in deliveredKeys) continue

        var eligible = maxOf(now, span.start)
        // Advance by actual instants across DST gaps and repeated wall-clock minutes.
        while (eligible < span.end && !settings.allowed(eligible, zone)) {
            eligible = eligible - Math.floorMod(eligible, MINUTE) + MINUTE
        }
        if (eligible >= span.end) continue
        if (eligible <= now) {
            due += DueSharedGoalReminder(goal, span.key, key)
        } else {
            nextAt = if (nextAt == null) eligible else minOf(nextAt, eligible)
        }
    }
    return SharedGoalReminderPlan(due, nextAt, activeKeys)
}
