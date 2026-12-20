package app.daynu.sync

import android.content.Context
import androidx.work.*
import app.daynu.DaynuApp
import app.daynu.data.PersonalSpace
import app.daynu.reminders.requestReminderCheck
import app.daynu.widget.requestRefresh
import java.util.concurrent.TimeUnit

internal object CloudSyncScheduler {
    private fun workName(userId: String) = "daynu-cloud-sync-$userId"

    fun schedule(context: Context, userId: String, immediate: Boolean = false) {
        val space = PersonalSpace.fromUserId(userId) as? PersonalSpace.Account ?: return
        val store = CloudSyncStore(context, space)
        if (!store.isEnabled()) return
        val builder = OneTimeWorkRequestBuilder<CloudSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("user_id" to space.userId, "force" to immediate))
        if (!immediate) {
            builder.setInitialDelay(4, TimeUnit.SECONDS)
        }
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(space.userId),
            if (immediate) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            builder.build()
        )
    }

    fun cancel(context: Context, userId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(userId))
    }
}

class CloudSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val app = context as? DaynuApp ?: return Result.success()
        val social = app.socialClient ?: return Result.success()
        val userId = inputData.getString("user_id") ?: return Result.success()
        val account = PersonalSpace.fromUserId(userId) as? PersonalSpace.Account ?: return Result.success()

        social.restore()
        if (social.session.value?.id != account.userId) return Result.success()

        val repo = app.spaceManager.repositoryFor(account)
        val outcome = CloudSyncEngine.sync(
            context = context,
            account = account,
            repo = repo,
            transport = SupabaseCloudSyncTransport(social),
            force = inputData.getBoolean("force", false)
        )
        return when (outcome) {
            is SyncOutcome.Success -> {
                if (outcome.pulled > 0) {
                    requestRefresh(context)
                    requestReminderCheck(context)
                }
                Result.success()
            }
            SyncOutcome.Skipped, is SyncOutcome.Failed -> Result.success()
            is SyncOutcome.Retryable -> if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}
