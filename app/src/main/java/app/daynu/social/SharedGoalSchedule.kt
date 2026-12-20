package app.daynu.social

import app.daynu.data.Span
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class SharedGoalItem(
    val id: String,
    val peerId: String,
    val peerName: String,
    val peerAlias: String,
    val peerAvatar: String?,
    val status: String,
    val version: Int,
    val revision: Int,
    val title: String,
    val description: String,
    val targetDate: LocalDate?,
    val targetZone: String?,
    val targetAt: Instant?,
    val opensAt: Instant?,
    val myDone: Boolean,
    val peerDone: Boolean
) {
    val isScheduled: Boolean get() = status == "scheduled"
    val isActive: Boolean get() = status == "active"
    val isCompleted: Boolean get() = status == "completed"

    fun differsFromZone(deviceZone: ZoneId): Boolean =
        !targetZone.isNullOrBlank() && targetZone != deviceZone.id

    /**
     * Projects an agreed shared goal onto the user's current logical Daynu day [span].
     * - Never projects unagreed (pending) or future (scheduled) goals into Today.
     * - Timed goals project onto the logical day whose [start, end) contains [targetAt].
     * - Full-day dated goals project deterministically when [targetDate] matches [span.date].
     * - Undated active goals project onto Today while active.
     */
    fun appliesToToday(span: Span): Boolean {
        if (status !in setOf("active", "completed")) return false
        targetAt?.let { instant ->
            val millis = instant.toEpochMilli()
            return millis >= span.start && millis < span.end
        }
        targetDate?.let { date ->
            return date == span.date
        }
        return status == "active"
    }

    companion object {
        fun fromJson(obj: JSONObject): SharedGoalItem = SharedGoalItem(
            id = obj.getString("id"),
            peerId = obj.getString("peer_id"),
            peerName = obj.optString("peer_name"),
            peerAlias = obj.optString("peer_alias"),
            peerAvatar = obj.optNullableString("peer_avatar"),
            status = obj.optString("status"),
            version = obj.optInt("version", 1),
            revision = obj.optInt("revision", 1),
            title = obj.optString("title"),
            description = obj.optString("description"),
            targetDate = obj.optNullableString("target_date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            targetZone = obj.optNullableString("target_zone"),
            targetAt = obj.optNullableString("target_at")?.let { runCatching { Instant.parse(it) }.getOrNull() },
            opensAt = obj.optNullableString("opens_at")?.let { runCatching { Instant.parse(it) }.getOrNull() },
            myDone = obj.optBoolean("my_done"),
            peerDone = obj.optBoolean("peer_done")
        )
    }
}

internal suspend fun SocialClient.listSharedGoals(owner: String): List<SharedGoalItem> = try {
    rpc(owner, "list_shared_goals").objects().map(SharedGoalItem::fromJson)
} catch (error: SocialError) {
    if (error.status == 404) emptyList() else throw error
}
