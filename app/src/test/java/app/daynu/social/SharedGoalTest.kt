package app.daynu.social

import app.daynu.social.SharedGoal.Action
import app.daynu.social.SharedGoal.Result
import app.daynu.social.SharedGoal.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.UUID

class SharedGoalTest {
    private val id = UUID(0, 1)
    private val first = UUID(0, 2)
    private val second = UUID(0, 3)
    private val outsider = UUID(0, 4)

    @Test
    fun bothFriendsMustConsentToTheSameRevision() {
        val initial = propose()
        assertEquals(Status.PENDING, initial.status)
        assertEquals(Result.InvalidAction, initial.apply(first, 1, true, Action.Accept))
        assertEquals(Result.InvalidAction, initial.apply(second, 1, true, Action.Complete))
        assertEquals(Result.InvalidAction, initial.apply(second, 1, true, Action.Counteroffer("  ")))

        val revised = initial.update(second, Action.Counteroffer(" Sunday walk ", "  "))
        assertEquals(listOf("Saturday walk", "Sunday walk"), revised.revisions.map { it.title })
        assertEquals(second, revised.revision.author)
        assertNull(revised.revision.description)
        assertEquals(Result.Stale, revised.apply(second, initial.version, true, Action.Accept))
        assertEquals(Result.InvalidAction, revised.apply(second, revised.version, true, Action.Accept))

        val accepted = revised.update(first, Action.Accept)
        assertEquals(Status.ACTIVE, accepted.status)
        assertEquals(revised.revision, accepted.revision)
        assertEquals(Result.Stale, accepted.apply(first, revised.version, true, Action.Accept))
        assertEquals(Result.InvalidAction, accepted.apply(second, accepted.version, true, Action.Counteroffer("Monday")))

        val firstDone = accepted.update(first, Action.Complete)
        assertEquals(Status.ACTIVE, firstDone.status)
        assertEquals(setOf(first), firstDone.completedBy)
        assertEquals(Result.InvalidAction, firstDone.apply(first, firstDone.version, true, Action.Complete))
        val bothDone = firstDone.update(second, Action.Complete)
        assertEquals(Status.COMPLETED, bothDone.status)
        assertEquals(setOf(first, second), bothDone.completedBy)
        assertEquals(Result.Stale, bothDone.apply(second, firstDone.version, true, Action.Complete))
    }

    @Test
    fun withdrawalRejectionAndLeavingHaveDifferentOutcomes() {
        val initial = propose()
        assertEquals(Status.CANCELLED, initial.update(first, Action.Withdraw).status)
        assertEquals(Result.InvalidAction, initial.apply(second, initial.version, true, Action.Withdraw))
        assertEquals(Result.InvalidAction, initial.apply(first, initial.version, true, Action.Reject))
        val rejected = initial.update(second, Action.Reject)
        assertEquals(Status.REJECTED, rejected.status)
        assertEquals(Result.InvalidAction, rejected.apply(second, rejected.version, true, Action.Accept))

        val active = initial.update(second, Action.Accept).update(second, Action.Complete)
        val left = active.update(first, Action.Leave)
        assertEquals(Status.ABANDONED, left.status)
        assertEquals(setOf(second), left.completedBy)
        assertEquals(Result.InvalidAction, left.apply(first, left.version, true, Action.Complete))
    }

    @Test
    fun revokedAccessCannotBeReactivatedByRenewingTheFriendship() {
        assertNull(SharedGoal.propose(id, first, first, "Walk", canCoordinate = true))
        assertNull(SharedGoal.propose(id, first, second, "Walk", canCoordinate = false))
        val initial = propose()
        assertEquals(Result.Unavailable, initial.apply(outsider, initial.version, true, Action.Accept))
        assertEquals(Result.Unavailable, initial.apply(second, initial.version, false, Action.Accept))
        val active = initial.update(second, Action.Accept).update(first, Action.Complete)
        val revoked = active.revoke()
        assertSame(revoked, revoked.revoke())
        assertEquals(Status.REVOKED, revoked.status)
        assertEquals(setOf(first), revoked.completedBy)
        assertEquals(Result.Unavailable, revoked.apply(second, revoked.version, true, Action.Complete))
    }

    private fun propose() = checkNotNull(
        SharedGoal.propose(id, first, second, "Saturday walk", canCoordinate = true)
    )

    private fun SharedGoal.update(actor: UUID, action: Action): SharedGoal =
        (apply(actor, version, canCoordinate = true, action = action) as Result.Updated).goal
}
