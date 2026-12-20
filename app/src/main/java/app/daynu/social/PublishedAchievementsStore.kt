package app.daynu.social

import android.content.Context
import org.json.JSONObject

/**
 * Local per-account index mapping local completed achievements (daily or period goals)
 * to their published remote social post IDs.
 * - Offline-first: avoids extra network calls when rendering Today/Goals/Journal.
 * - Privacy-preserving: local goal IDs never leave the device.
 * - Photo edits to local personal memories never modify or clear this link.
 */
internal class PublishedAchievementsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun all(owner: String?): Map<String, String> {
        if (owner.isNullOrBlank()) return emptyMap()
        val raw = prefs.getString(owner, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = obj.optString(key).trim()
                    if (value.isNotEmpty()) put(key, value)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun postId(owner: String?, localKey: String?): String? {
        if (owner.isNullOrBlank() || localKey.isNullOrBlank()) return null
        return all(owner)[localKey]
    }

    fun record(owner: String, localKey: String, postId: String) {
        if (owner.isBlank() || localKey.isBlank() || postId.isBlank()) return
        val updated = all(owner).toMutableMap()
        updated[localKey] = postId
        save(owner, updated)
    }

    fun removeByKey(owner: String, localKey: String) {
        if (owner.isBlank() || localKey.isBlank()) return
        val updated = all(owner).toMutableMap()
        if (updated.remove(localKey) != null) save(owner, updated)
    }

    fun removeByPostId(owner: String, postId: String) {
        if (owner.isBlank() || postId.isBlank()) return
        val current = all(owner)
        val filtered = current.filterValues { it != postId }
        if (filtered.size != current.size) save(owner, filtered)
    }

    fun reconcile(owner: String, existingRemotePostIds: Set<String>) {
        if (owner.isBlank()) return
        val current = all(owner)
        val filtered = current.filterValues { it in existingRemotePostIds }
        if (filtered.size != current.size) save(owner, filtered)
    }

    private fun save(owner: String, map: Map<String, String>) {
        if (map.isEmpty()) {
            prefs.edit().remove(owner).apply()
        } else {
            val obj = JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            prefs.edit().putString(owner, obj.toString()).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "daynu_published_achievements"

        fun dailyKey(goalId: String): String = "daily:$goalId"
        fun periodKey(periodId: String): String = "period:$periodId"

        fun isPeriodInvalidated(newValue: Int, newTarget: Int, deleted: Boolean): Boolean =
            deleted || newValue < newTarget
    }
}
