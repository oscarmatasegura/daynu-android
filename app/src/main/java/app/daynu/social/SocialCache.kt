package app.daynu.social

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class SocialPreloadSnapshot(
    val owner: String,
    val status: JSONObject,
    val selfProfile: JSONObject?,
    val friends: List<JSONObject>,
    val posts: List<JSONObject>,
    val activity: ActivityPage?,
    val activityError: Boolean,
    val loadedAtMs: Long
) {
    val enabled: Boolean get() = status.optBoolean("enabled")
    val invitedOnly: Boolean get() = status.optBoolean("invited_only", true)
    val eligible: Boolean get() = enabled && status.optBoolean("eligible")
    val hasProfile: Boolean get() = eligible && status.optBoolean("has_profile")

    fun summary(): SocialSummary = SocialSummary(
        enabled = enabled,
        invitedOnly = invitedOnly,
        eligible = eligible,
        hasProfile = hasProfile,
        profile = selfProfile,
        acceptedFriends = friends.count { it.optString("status") == "accepted" },
        pendingIncoming = friends.count { it.optString("status") == "pending" && it.optBoolean("incoming") },
        loaded = true
    )

    fun isFresh(nowMs: Long, ttlMs: Long = 10_000L): Boolean = nowMs - loadedAtMs in 0..ttlMs
}

/**
 * Strictly in-memory cache for the authenticated user's Social metadata.
 * Never persists to disk, never caches remote photo bytes, and clears immediately
 * on logout, account switch, or auth invalidation.
 */
internal class SocialMemoryCache(private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var snapshot: SocialPreloadSnapshot? = null

    fun get(owner: String?): SocialPreloadSnapshot? = synchronized(lock) {
        if (owner == null) return@synchronized null
        snapshot?.takeIf { it.owner == owner }
    }

    fun put(value: SocialPreloadSnapshot) = synchronized(lock) {
        snapshot = value
    }

    fun clear() = synchronized(lock) {
        snapshot = null
    }

    fun clearIfNot(owner: String?) = synchronized(lock) {
        if (owner == null || snapshot?.owner != owner) {
            snapshot = null
        }
    }

    fun currentTimeMs(): Long = now()
}

internal suspend fun SocialClient.fetchFeedSnapshot(
    owner: String,
    includeActivityFull: Boolean = false
): SocialPreloadSnapshot = coroutineScope {
    val status = rpc(owner, "social_status") as JSONObject
    val enabled = status.optBoolean("enabled")
    val eligible = enabled && status.optBoolean("eligible")
    val hasProfile = eligible && status.optBoolean("has_profile")

    if (!hasProfile) {
        return@coroutineScope SocialPreloadSnapshot(
            owner = owner,
            status = status,
            selfProfile = null,
            friends = emptyList(),
            posts = emptyList(),
            activity = null,
            activityError = false,
            loadedAtMs = memoryCache.currentTimeMs()
        )
    }

    val profileDeferred = async { rpc(owner, "get_profile", json("p_user" to owner)) as? JSONObject }
    val friendsDeferred = async { rpc(owner, "list_friends").objects() }
    val postsDeferred = async { rpc(owner, "list_posts", json("p_author" to null)).objects() }
    val activityDeferred = async {
        try {
            activity(owner, summary = !includeActivityFull) to false
        } catch (error: SocialError) {
            null to (error.status != 404)
        }
    }

    val selfProfile = profileDeferred.await()
    val friends = friendsDeferred.await()
    val posts = postsDeferred.await()
    val (activityPage, activityError) = activityDeferred.await()

    SocialPreloadSnapshot(
        owner = owner,
        status = status,
        selfProfile = selfProfile,
        friends = friends,
        posts = posts,
        activity = activityPage,
        activityError = activityError,
        loadedAtMs = memoryCache.currentTimeMs()
    )
}
