package app.daynu.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class PublishedAchievementsStoreTest {
    @Test
    fun tracksPerAccountPublishedAchievementsAndAllowsRepublishAfterWithdrawal() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val store = PublishedAchievementsStore(context)
        val ownerA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val ownerB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val dailyKey = PublishedAchievementsStore.dailyKey("goal-1")
        val periodKey = PublishedAchievementsStore.periodKey("period-1")

        assertNull(store.postId(ownerA, dailyKey))
        store.record(ownerA, dailyKey, "post-daily-1")
        store.record(ownerA, periodKey, "post-period-1")

        // Prevents duplicates for ownerA while staying isolated from ownerB / signed-out.
        assertEquals("post-daily-1", store.postId(ownerA, dailyKey))
        assertEquals("post-period-1", store.postId(ownerA, periodKey))
        assertNull(store.postId(ownerB, dailyKey))
        assertNull(store.postId(null, dailyKey))

        // Withdrawing the post clears the mapping so the achievement can be republished.
        store.removeByPostId(ownerA, "post-daily-1")
        assertNull(store.postId(ownerA, dailyKey))
        assertEquals("post-period-1", store.postId(ownerA, periodKey))

        // Reconciling with remote removes posts deleted elsewhere.
        store.reconcile(ownerA, emptySet())
        assertNull(store.postId(ownerA, periodKey))
    }

    @Test
    fun detectsPeriodGoalInvalidationOnDecrementTargetIncreaseOrDelete() {
        assertTrue(PublishedAchievementsStore.isPeriodInvalidated(newValue = 2, newTarget = 3, deleted = false))
        assertTrue(PublishedAchievementsStore.isPeriodInvalidated(newValue = 3, newTarget = 4, deleted = false))
        assertTrue(PublishedAchievementsStore.isPeriodInvalidated(newValue = 3, newTarget = 3, deleted = true))
        assertFalse(PublishedAchievementsStore.isPeriodInvalidated(newValue = 3, newTarget = 3, deleted = false))
        assertFalse(PublishedAchievementsStore.isPeriodInvalidated(newValue = 4, newTarget = 3, deleted = false))
    }
}
