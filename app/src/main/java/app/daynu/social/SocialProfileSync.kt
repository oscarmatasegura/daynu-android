package app.daynu.social

import android.content.Context
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Coordinates lightweight, per-account automatic synchronization of:
 * 1. Personal Nu Avatar -> Social profile avatar (linked by default unless unlinked/removed by user).
 * 2. Local aggregate stats -> Social friend-visible stats (only when sharing is enabled & values changed).
 *
 * Designed for zero polling, minimal network calls, strict account isolation, and offline resilience.
 */
internal object SocialProfileSync {
    private const val AVATAR_PREFS = "daynu_social_avatar"
    private const val SYNC_PREFS = "daynu_social_profile_sync"

    fun isAvatarLinked(context: Context, owner: String): Boolean =
        !context.applicationContext.getSharedPreferences(AVATAR_PREFS, Context.MODE_PRIVATE)
            .getBoolean(owner, false)

    fun setAvatarLinked(context: Context, owner: String, linked: Boolean) {
        val editor = context.applicationContext.getSharedPreferences(AVATAR_PREFS, Context.MODE_PRIVATE).edit()
        if (linked) editor.remove(owner) else editor.putBoolean(owner, true)
        editor.apply()
    }

    internal fun lastSyncedAvatar(context: Context, owner: String): String? =
        context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .getString("avatar:$owner", null)

    fun recordSyncedAvatar(context: Context, owner: String, avatar: String?) {
        val editor = context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).edit()
        if (avatar.isNullOrBlank()) editor.remove("avatar:$owner") else editor.putString("avatar:$owner", avatar)
        editor.apply()
    }

    internal fun statsSignature(stats: LocalProfileStats): String =
        "${stats.currentStreak}:${stats.bestStreak}:${stats.activeDays}:${stats.completedGoals}"

    internal fun lastSyncedStats(context: Context, owner: String): String? =
        context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .getString("stats:$owner", null)

    fun recordSyncedStats(context: Context, owner: String, stats: LocalProfileStats) {
        context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("stats:$owner", statsSignature(stats))
            .apply()
    }

    fun clearSyncedStats(context: Context, owner: String) {
        context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove("stats:$owner")
            .apply()
    }

    /**
     * Caches whether the server profile has at least one friend-visible stat enabled.
     * Null means unknown yet (e.g. fresh install before first profile read), so we avoid
     * blind writes until profile state is known or created.
     */
    fun recordSharingFlags(
        context: Context,
        owner: String,
        shareStreak: Boolean,
        shareActiveDays: Boolean,
        shareCompletedGoals: Boolean
    ) {
        val anyEnabled = shareStreak || shareActiveDays || shareCompletedGoals
        context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("stats_known:$owner", true)
            .putBoolean("stats_any:$owner", anyEnabled)
            .apply()
        if (!anyEnabled) clearSyncedStats(context, owner)
    }

    internal fun isAnyStatSharingEnabled(context: Context, owner: String): Boolean? {
        val prefs = context.applicationContext.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
        return if (prefs.getBoolean("stats_known:$owner", false)) {
            prefs.getBoolean("stats_any:$owner", false)
        } else null
    }

    internal fun shouldSyncAvatar(
        linked: Boolean,
        localAvatar: String?,
        lastSynced: String?
    ): Boolean {
        val clean = localAvatar?.trim().orEmpty()
        return linked && clean.isNotEmpty() && clean != lastSynced
    }

    internal fun shouldSyncStats(
        anySharingEnabled: Boolean?,
        stats: LocalProfileStats,
        lastSyncedSignature: String?
    ): Boolean {
        if (anySharingEnabled != true) return false
        return statsSignature(stats) != lastSyncedSignature
    }

    /**
     * Automatically pushes updated personal Nu Avatar to the user's social profile when linked.
     * Updating social_private.profiles.avatar updates profiles, posts, comments, friends, and chats.
     */
    suspend fun syncAvatarIfNeeded(
        context: Context,
        client: SocialClient,
        owner: String,
        localAvatar: String?
    ): Boolean {
        val cleanAvatar = localAvatar?.trim().orEmpty()
        if (!shouldSyncAvatar(isAvatarLinked(context, owner), cleanAvatar, lastSyncedAvatar(context, owner))) {
            return false
        }
        return try {
            val profile = client.rpc(owner, "get_profile", json("p_user" to owner)) as? JSONObject ?: return false
            val alias = profile.optString("alias").trim()
            val displayName = profile.optString("display_name").trim()
            if (alias.isEmpty() || displayName.isEmpty()) return false
            if (profile.optNullableString("avatar") == cleanAvatar) {
                recordSyncedAvatar(context, owner, cleanAvatar)
                return false
            }
            val visibility = profile.optString("visibility").ifBlank { "private" }
            val discoverable = profile.optBoolean("discoverable", false)
            client.rpc(
                owner,
                "save_profile",
                json(
                    "p_alias" to alias,
                    "p_display_name" to displayName,
                    "p_avatar" to cleanAvatar,
                    "p_visibility" to visibility,
                    "p_discoverable" to discoverable
                )
            )
            recordSyncedAvatar(context, owner, cleanAvatar)
            client.memoryCache.clear()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Offline or transient error: leave unsynced so next resume/save retries naturally.
            false
        }
    }

    /**
     * Automatically pushes updated aggregate stats when sharing is enabled and values changed.
     */
    suspend fun syncStatsIfNeeded(
        context: Context,
        client: SocialClient,
        owner: String,
        stats: LocalProfileStats
    ): Boolean {
        if (!shouldSyncStats(isAnyStatSharingEnabled(context, owner), stats, lastSyncedStats(context, owner))) {
            return false
        }
        return try {
            val updated = client.rpc(
                owner,
                "sync_profile_stats",
                json(
                    "p_current_streak" to stats.currentStreak,
                    "p_best_streak" to stats.bestStreak,
                    "p_active_days" to stats.activeDays,
                    "p_completed_goals" to stats.completedGoals
                )
            )
            if (updated == true) {
                recordSyncedStats(context, owner, stats)
                true
            } else {
                false
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }
}
