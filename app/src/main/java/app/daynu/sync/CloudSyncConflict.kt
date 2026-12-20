package app.daynu.sync

import app.daynu.data.*
import app.daynu.reminders.ReminderSettings

/**
 * Deterministic, data-preserving conflict resolution for Daynu offline-first cloud sync.
 * Priorities:
 * 1. Never lose user data or regress monotonic progress (latestDay, celebrated, goal completion).
 * 2. On first merge (cursor == 0), preserve non-blank notes, profiles, and higher progress.
 * 3. On concurrent incremental edits, resolve deterministically by revision / timestamp.
 */
internal object CloudSyncConflict {

    fun mergePreferences(local: Preferences, remote: Preferences, localTs: Long, remoteTs: Long): Preferences {
        val remoteWins = remoteTs >= localTs
        val winner = if (remoteWins) remote else local
        val maxLatestDay = maxOf(local.latestDay, remote.latestDay)
        val dismissed = listOfNotNull(local.memoryPromptDismissedDay, remote.memoryPromptDismissedDay).maxOrNull()
        return winner.copy(
            id = 1,
            latestDay = maxLatestDay,
            memoryPromptDismissedDay = dismissed
        )
    }

    fun mergeProfile(
        local: PersonalProfile,
        remote: PersonalProfile,
        localTs: Long,
        remoteTs: Long,
        isInitialMerge: Boolean
    ): PersonalProfile {
        val remoteWins = remoteTs >= localTs
        if (!isInitialMerge) return if (remoteWins) remote.copy(id = 1) else local.copy(id = 1)
        val primary = if (remoteWins) remote else local
        val secondary = if (remoteWins) local else remote
        return PersonalProfile(
            id = 1,
            name = primary.name.ifBlank { secondary.name },
            bio = primary.bio.ifBlank { secondary.bio },
            avatar = primary.avatar.ifBlank { secondary.avatar }
        )
    }

    fun mergeReminderSettings(
        local: ReminderSettings,
        remote: ReminderSettings,
        localTs: Long,
        remoteTs: Long
    ): ReminderSettings {
        val winner = if (remoteTs >= localTs) remote else local
        // Notification master enablement remains device-local (depends on OS permission).
        return winner.copy(enabled = local.enabled)
    }

    fun mergeDay(local: Day, remote: Day, localTs: Long, remoteTs: Long): Day {
        val remoteWins = remoteTs >= localTs
        val note = when {
            local.note.isBlank() -> remote.note
            remote.note.isBlank() -> local.note
            remoteWins -> remote.note
            else -> local.note
        }
        return Day(
            date = local.date,
            start = if (remoteWins) remote.start else local.start,
            end = if (remoteWins) remote.end else local.end,
            removed = maxOf(local.removed, remote.removed),
            celebrated = local.celebrated || remote.celebrated,
            edited = local.edited || remote.edited,
            note = note
        )
    }

    fun mergeGoal(local: Goal, remote: Goal, localTs: Long, remoteTs: Long): Goal = when {
        remote.revision > local.revision -> remote
        local.revision > remote.revision -> local
        remote.status == DONE && local.status == PENDING -> remote
        local.status == DONE && remote.status == PENDING -> local
        remoteTs >= localTs -> remote
        else -> local
    }

    fun mergePeriodGoal(
        local: PeriodGoal,
        remote: PeriodGoal,
        localTs: Long,
        remoteTs: Long,
        isInitialMerge: Boolean
    ): PeriodGoal {
        if (isInitialMerge && remote.value != local.value) {
            return if (remote.value > local.value) remote else local
        }
        return if (remoteTs >= localTs) remote else local
    }

    fun mergePhoto(local: Photo, remote: Photo, localTs: Long, remoteTs: Long): Photo {
        val remoteWins = remoteTs >= localTs
        val primary = if (remoteWins) remote else local
        val secondary = if (remoteWins) local else remote
        return primary.copy(
            note = primary.note.ifBlank { secondary.note }
        )
    }
}
