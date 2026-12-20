package app.daynu.reminders

import android.content.Context
import app.daynu.R
import kotlin.random.Random

internal data class ReminderMessage(val key: String, val title: String, val text: String)

internal fun reminderMessage(
    context: Context, type: ReminderKind, tone: Tone, goal: String?, previous: String, random: Random = Random.Default
): ReminderMessage {
    val (prefix, catalog) = when {
        type == ReminderKind.Start -> "inicio" to R.array.reminder_copy_opening
        tone == Tone.Playful -> "vacile" to R.array.reminder_copy_playful
        tone == Tone.Wry -> "sarcasmo" to R.array.reminder_copy_wry
        else -> "amable" to R.array.reminder_copy_kind
    }
    val copy = context.resources.getStringArray(catalog)
    val index = (0 until copy.size / 3).filterNot { "$prefix-$it" == previous }.random(random)
    val base = index * 3
    val named = copy[base + 2]
    val text = if (goal != null && named.isNotBlank()) named.replace("%1\$s", goal.take(85)) else copy[base + 1]
    return ReminderMessage("$prefix-$index", copy[base], text)
}

internal fun sharedGoalReminderMessage(
    context: Context,
    goal: ScheduledSharedGoalReminder,
    includeTitles: Boolean
): ReminderMessage {
    val title = context.getString(R.string.reminders_shared_goal_title)
    val cleanTitle = goal.title.trim().take(85)
    val peer = goal.participantDisplay.take(40)
    val text = if (includeTitles && cleanTitle.isNotEmpty() && peer.isNotEmpty()) {
        context.getString(R.string.reminders_shared_goal_body_named, cleanTitle, peer)
    } else {
        context.getString(R.string.reminders_shared_goal_body_private)
    }
    return ReminderMessage("shared-goal-${goal.goalId}", title, text)
}
