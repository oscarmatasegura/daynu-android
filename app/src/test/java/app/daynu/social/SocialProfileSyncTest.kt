package app.daynu.social

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SocialProfileSyncTest {

    @Test
    fun avatarIsLinkedByDefaultPerAccountAndAvoidsRedundantSync() {
        val context = RuntimeEnvironment.getApplication()
        val userA = "aaaa1111-1111-4111-8111-111111111111"
        val userB = "bbbb2222-2222-4222-8222-222222222222"

        // Linked by default for both accounts
        assertTrue(SocialProfileSync.isAvatarLinked(context, userA))
        assertTrue(SocialProfileSync.isAvatarLinked(context, userB))

        // Should sync when avatar is non-blank and differs from last synced
        assertTrue(SocialProfileSync.shouldSyncAvatar(true, "avatar-v1", null))
        assertFalse(SocialProfileSync.shouldSyncAvatar(true, "   ", null))
        assertFalse(SocialProfileSync.shouldSyncAvatar(true, "avatar-v1", "avatar-v1"))
        assertTrue(SocialProfileSync.shouldSyncAvatar(true, "avatar-v2", "avatar-v1"))

        // Unlinking userA does not affect userB
        SocialProfileSync.setAvatarLinked(context, userA, false)
        assertFalse(SocialProfileSync.isAvatarLinked(context, userA))
        assertTrue(SocialProfileSync.isAvatarLinked(context, userB))
        assertFalse(SocialProfileSync.shouldSyncAvatar(false, "avatar-v2", "avatar-v1"))

        // Recording synced avatar is isolated per account
        SocialProfileSync.recordSyncedAvatar(context, userB, "avatar-b1")
        assertEquals("avatar-b1", SocialProfileSync.lastSyncedAvatar(context, userB))
        assertNull(SocialProfileSync.lastSyncedAvatar(context, userA))
    }

    @Test
    fun statsSyncRespectsOptOutsChangesAndAccountIsolation() {
        val context = RuntimeEnvironment.getApplication()
        val userA = "cccc3333-3333-4333-8333-333333333333"
        val userB = "dddd4444-4444-4444-8444-444444444444"
        val stats1 = LocalProfileStats(currentStreak = 3, bestStreak = 5, activeDays = 10, completedGoals = 20)
        val stats2 = stats1.copy(completedGoals = 21)

        // Unknown sharing state -> does not blindly write
        assertNull(SocialProfileSync.isAnyStatSharingEnabled(context, userA))
        assertFalse(SocialProfileSync.shouldSyncStats(null, stats1, null))

        // Enabled sharing -> syncs on change, skips when identical
        SocialProfileSync.recordSharingFlags(context, userA, shareStreak = true, shareActiveDays = true, shareCompletedGoals = true)
        assertEquals(true, SocialProfileSync.isAnyStatSharingEnabled(context, userA))
        assertTrue(SocialProfileSync.shouldSyncStats(true, stats1, null))

        SocialProfileSync.recordSyncedStats(context, userA, stats1)
        assertFalse(SocialProfileSync.shouldSyncStats(true, stats1, SocialProfileSync.lastSyncedStats(context, userA)))
        assertTrue(SocialProfileSync.shouldSyncStats(true, stats2, SocialProfileSync.lastSyncedStats(context, userA)))

        // Voluntary opt-out disables sync and clears cached signature without affecting userB
        SocialProfileSync.recordSharingFlags(context, userB, shareStreak = true, shareActiveDays = false, shareCompletedGoals = false)
        SocialProfileSync.recordSharingFlags(context, userA, shareStreak = false, shareActiveDays = false, shareCompletedGoals = false)
        assertEquals(false, SocialProfileSync.isAnyStatSharingEnabled(context, userA))
        assertNull(SocialProfileSync.lastSyncedStats(context, userA))
        assertFalse(SocialProfileSync.shouldSyncStats(false, stats2, null))
        assertEquals(true, SocialProfileSync.isAnyStatSharingEnabled(context, userB))
    }
}
