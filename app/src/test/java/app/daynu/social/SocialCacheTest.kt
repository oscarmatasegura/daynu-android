package app.daynu.social

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SocialCacheTest {
    private fun snapshot(owner: String, loadedAtMs: Long, incoming: Boolean = false) = SocialPreloadSnapshot(
        owner = owner,
        status = JSONObject().put("enabled", true).put("invited_only", false).put("eligible", true).put("has_profile", true),
        selfProfile = JSONObject().put("display_name", "User $owner"),
        friends = listOf(
            JSONObject().put("status", "accepted").put("incoming", false),
            JSONObject().put("status", "pending").put("incoming", incoming)
        ),
        posts = listOf(JSONObject().put("id", "post-1")),
        activity = ActivityPage(emptyList(), unread = 2, more = false),
        activityError = false,
        loadedAtMs = loadedAtMs
    )

    @Test
    fun isolatesSnapshotsByOwnerAndClearsOnSwitchOrLogout() {
        var now = 1_000L
        val cache = SocialMemoryCache { now }

        val snapA = snapshot("uuid-a", now, incoming = true)
        cache.put(snapA)

        assertEquals(snapA, cache.get("uuid-a"))
        assertNull(cache.get("uuid-b"))
        assertNull(cache.get(null))

        val summary = snapA.summary()
        assertTrue(summary.loaded)
        assertEquals(1, summary.acceptedFriends)
        assertEquals(1, summary.pendingIncoming)

        // Switching to another account clears the previous account's snapshot immediately.
        cache.clearIfNot("uuid-b")
        assertNull(cache.get("uuid-a"))
        assertNull(cache.get("uuid-b"))

        // Logging out (null) clears the cache immediately.
        cache.put(snapshot("uuid-b", now))
        assertNotNull(cache.get("uuid-b"))
        cache.clearIfNot(null)
        assertNull(cache.get("uuid-b"))
    }

    @Test
    fun respectsFreshnessWindowForStaleWhileRevalidate() {
        val snap = snapshot("uuid-a", loadedAtMs = 10_000L)
        assertTrue(snap.isFresh(nowMs = 10_000L, ttlMs = 10_000L))
        assertTrue(snap.isFresh(nowMs = 19_999L, ttlMs = 10_000L))
        assertFalse(snap.isFresh(nowMs = 20_001L, ttlMs = 10_000L))
        assertFalse(snap.isFresh(nowMs = 9_999L, ttlMs = 10_000L))
    }
}
