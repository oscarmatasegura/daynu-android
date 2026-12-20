package app.daynu.social

import java.util.UUID

// State for the first two-person, unscheduled shared-goal prototype. Storage must serialize updates.
internal class SharedGoal private constructor(
    val id: UUID,
    val participants: Set<UUID>,
    val revisions: List<Revision>,
    val status: Status,
    val version: Long,
    val completedBy: Set<UUID>,
) {
    data class Revision(val number: Int, val author: UUID, val title: String, val description: String?)

    enum class Status { PENDING, ACTIVE, COMPLETED, REJECTED, CANCELLED, ABANDONED, REVOKED }

    sealed interface Action {
        data class Counteroffer(val title: String, val description: String? = null) : Action
        data object Accept : Action
        data object Reject : Action
        data object Withdraw : Action
        data object Complete : Action
        data object Leave : Action
    }

    sealed interface Result {
        data class Updated(val goal: SharedGoal) : Result
        data object Unavailable : Result
        data object Stale : Result
        data object InvalidAction : Result
    }

    val revision: Revision get() = revisions.last()

    fun apply(actor: UUID, expectedVersion: Long, canCoordinate: Boolean, action: Action): Result {
        if (actor !in participants || !canCoordinate || status == Status.REVOKED) return Result.Unavailable
        if (expectedVersion != version) return Result.Stale

        val awaitsActor = status == Status.PENDING && actor != revision.author
        return when (action) {
            is Action.Counteroffer -> if (awaitsActor && action.title.isNotBlank()) {
                update(revisions = revisions + Revision(
                    revision.number + 1, actor, action.title.trim(), action.description.clean()
                ))
            } else Result.InvalidAction
            Action.Accept -> if (awaitsActor) update(status = Status.ACTIVE) else Result.InvalidAction
            Action.Reject -> if (awaitsActor) update(status = Status.REJECTED) else Result.InvalidAction
            Action.Withdraw -> if (status == Status.PENDING && actor == revision.author) {
                update(status = Status.CANCELLED)
            } else Result.InvalidAction
            Action.Complete -> if (status == Status.ACTIVE && actor !in completedBy) {
                val completed = completedBy + actor
                update(
                    status = if (completed == participants) Status.COMPLETED else Status.ACTIVE,
                    completedBy = completed
                )
            } else Result.InvalidAction
            Action.Leave -> if (status == Status.ACTIVE) update(status = Status.ABANDONED) else Result.InvalidAction
        }
    }

    // Called by the authority that revokes the relationship. A renewed friendship needs a new proposal.
    fun revoke(): SharedGoal = if (status == Status.REVOKED) this else
        SharedGoal(id, participants, revisions, Status.REVOKED, version + 1, completedBy)

    private fun update(
        revisions: List<Revision> = this.revisions,
        status: Status = this.status,
        completedBy: Set<UUID> = this.completedBy,
    ): Result = Result.Updated(SharedGoal(id, participants, revisions, status, version + 1, completedBy))

    companion object {
        fun propose(
            id: UUID,
            author: UUID,
            invitee: UUID,
            title: String,
            description: String? = null,
            canCoordinate: Boolean,
        ): SharedGoal? {
            if (!canCoordinate || author == invitee || title.isBlank()) return null
            return SharedGoal(
                id, setOf(author, invitee), listOf(Revision(1, author, title.trim(), description.clean())),
                Status.PENDING, version = 1, completedBy = emptySet()
            )
        }
    }
}

private fun String?.clean(): String? = this?.trim()?.takeIf(String::isNotEmpty)
