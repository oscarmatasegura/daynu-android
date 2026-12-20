package app.daynu.social

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import app.daynu.AppLanguage
import app.daynu.DaynuApp
import app.daynu.MainActivity
import app.daynu.R
import app.daynu.SheetCard
import app.daynu.reminders.allowed
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val PUSH_WORK = "daynu-social-push-registration"
private const val ACTIVITY_NOTICE = 401
private const val MESSAGES_NOTICE = 402

internal object SocialPush {
    fun configured(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty()

    fun preferences(context: Context) =
        context.getSharedPreferences("daynu_social_push", Context.MODE_PRIVATE)

    fun schedule(context: Context, force: Boolean = false, tokenRotated: Boolean = false) {
        if (!configured(context)) return
        val request = OneTimeWorkRequestBuilder<SocialPushSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("force" to (force || tokenRotated)))
            .build()
        val policy = when {
            tokenRotated -> ExistingWorkPolicy.APPEND_OR_REPLACE
            force -> ExistingWorkPolicy.REPLACE
            else -> ExistingWorkPolicy.KEEP
        }
        WorkManager.getInstance(context).enqueueUniqueWork(PUSH_WORK, policy, request)
    }

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun clearNotifications(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(ACTIVITY_NOTICE)
        manager.cancel(MESSAGES_NOTICE)
    }

    suspend fun revoke(context: Context, client: SocialClient, owner: String) {
        if (!configured(context)) return
        WorkManager.getInstance(context).cancelUniqueWork(PUSH_WORK)
        val prefs = preferences(context)
        prefs.edit().remove("registered").apply()
        clearNotifications(context)
        if (prefs.getString("token_owner", null) != owner) return
        val installation = prefs.getString("installation", null) ?: return
        withTimeoutOrNull(2500) {
            try {
                client.rpc(owner, "revoke_push_installation", json("p_installation" to installation))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Local sign-out still prevents display. Next registration rotates the token.
            }
        }
    }
}

private suspend fun <T> Task<T>.awaitFirebase(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
    addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

class SocialPushSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!SocialPush.configured(context)) return Result.success()
        val client = (context as DaynuApp).socialClient ?: return Result.success()
        client.restore()
        val owner = client.session.value?.id ?: return Result.success()
        val prefs = SocialPush.preferences(context)
        val messages = prefs.getBoolean("$owner:messages", true)
        val activity = prefs.getBoolean("$owner:activity", true)
        val oldOwner = prefs.getString("token_owner", null)
        val previousInstallation = prefs.getString("installation", null)

        return try {
            if ((!messages && !activity) || !SocialPush.canNotify(context)) {
                if (oldOwner == owner && previousInstallation != null) {
                    val revoked = client.rpc(owner, "revoke_push_installation", json("p_installation" to previousInstallation))
                    if (revoked != true) return retryRegistration()
                    prefs.edit().remove("registered").apply()
                }
                return Result.success()
            }

            val registration = "$owner:$messages:$activity"
            val age = System.currentTimeMillis() - prefs.getLong("registered_at", 0)
            if (!inputData.getBoolean("force", false) && prefs.getString("registered", null) == registration &&
                age in 0..86_400_000L
            ) return Result.success()

            val messaging = FirebaseMessaging.getInstance()
            if (oldOwner != null && oldOwner != owner) messaging.deleteToken().awaitFirebase()
            if (client.session.value?.id != owner) return Result.success()
            val installation = previousInstallation ?: UUID.randomUUID().toString()
            val token = messaging.token.awaitFirebase()
            if (client.session.value?.id != owner) return Result.success()
            prefs.edit().putString("installation", installation).putString("token_owner", owner).apply()

            val registered = client.rpc(
                owner, "register_push_installation", json(
                    "p_installation" to installation, "p_token" to token,
                    "p_messages" to messages, "p_activity" to activity
                )
            )
            if (registered != true) return retryRegistration()
            prefs.edit().putString("registered", registration)
                .putLong("registered_at", System.currentTimeMillis()).apply()
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            retryRegistration()
        }
    }

    private fun retryRegistration() = if (runAttemptCount < 4) Result.retry() else Result.failure()
}

class SocialMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        SocialPush.schedule(this, tokenRotated = true)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val client = (application as? DaynuApp)?.socialClient ?: return
        val category = message.data["category"]
        if (category != "messages" && category != "activity") return
        val recipient = message.data["recipient"] ?: return
        val prefs = SocialPush.preferences(this)
        if (prefs.getString("installation", null) != message.data["installation"] ||
            prefs.getString("token_owner", null) != recipient ||
            prefs.getString("registered", null)?.startsWith("$recipient:") != true ||
            !prefs.getBoolean("$recipient:$category", true) || !SocialPush.canNotify(this)
        ) return
        val reminderSettings = app.daynu.reminders.ReminderStore(this).settings()
        if (!reminderSettings.allowed(System.currentTimeMillis(), java.time.ZoneId.systemDefault())) return

        runBlocking {
            withTimeoutOrNull(5000) {
                try {
                    client.restore()
                    if (client.session.value?.id != recipient) return@withTimeoutOrNull
                    val localized = AppLanguage.context(this@SocialMessagingService)
                    val customText = if (category == "messages") {
                        val unreadChats = client.listChats(recipient)
                            .filter { !it.optBoolean("muted") && it.optInt("unread_count") > 0 }
                        if (unreadChats.isEmpty()) return@withTimeoutOrNull
                        val names = unreadChats.mapNotNull { it.optString("display_name").trim().takeIf(String::isNotEmpty) }.distinct()
                        when {
                            names.size == 1 -> localized.getString(R.string.social_push_message_from, names[0])
                            names.size > 1 -> localized.getString(R.string.social_push_messages_from_many, names[0], names.size - 1)
                            else -> null
                        }
                    } else {
                        val page = client.activity(recipient, summary = false)
                        if (page.unread <= 0) return@withTimeoutOrNull
                        val latest = page.entries.firstOrNull { it.optBoolean("unread") } ?: page.entries.firstOrNull()
                        val actor = latest?.optString("display_name")?.trim().orEmpty()
                        val res = when (latest?.optString("kind")) {
                            "friend_request" -> R.string.social_activity_request
                            "friend_accepted" -> R.string.social_activity_accepted
                            "cheer" -> R.string.social_activity_cheer
                            "comment" -> R.string.social_activity_comment
                            "comment_reply" -> R.string.social_activity_comment_reply
                            "shared_goal_update" -> R.string.social_activity_shared_goal_update
                            "shared_goal_completed" -> R.string.social_activity_shared_goal_completed
                            else -> null
                        }
                        if (actor.isNotEmpty() && res != null) localized.getString(res, actor) else null
                    }
                    if (client.session.value?.id == recipient && prefs.getBoolean("$recipient:$category", true) &&
                        prefs.getString("registered", null)?.startsWith("$recipient:") == true
                    ) {
                        showNotice(category, customText)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Delivery falls back to the in-app inbox when access cannot be verified.
                }
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun showNotice(category: String, detailText: String? = null) {
        if (!SocialPush.canNotify(this)) return
        val messages = category == "messages"
        val id = if (messages) MESSAGES_NOTICE else ACTIVITY_NOTICE
        val channel = "daynu_social_$category"
        val context = AppLanguage.context(this)
        val title = context.getString(if (messages) R.string.social_chats else R.string.social_activity)
        val genericText = context.getString(if (messages) R.string.social_alert_messages else R.string.social_alert_activity)
        val text = detailText?.takeIf(String::isNotBlank) ?: genericText
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(channel, title, NotificationManager.IMPORTANCE_DEFAULT))
        val intent = Intent(this, MainActivity::class.java).setAction(
            if (messages) MainActivity.SOCIAL_MESSAGES else MainActivity.SOCIAL_ACTIVITY
        ).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val publicNotice = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(title)
            .setContentText(genericText)
            .build()
        NotificationManagerCompat.from(this).notify(id, NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(title)
            .setContentText(text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotice)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}

@Composable
internal fun SocialPushSettings(owner: String) {
    val context = LocalContext.current
    if (!SocialPush.configured(context)) return
    val prefs = remember(context) { SocialPush.preferences(context) }
    var messages by remember(owner) { mutableStateOf(prefs.getBoolean("$owner:messages", true)) }
    var activity by remember(owner) { mutableStateOf(prefs.getBoolean("$owner:activity", true)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        SocialPush.schedule(context, force = true)
    }

    fun save(category: String, enabled: Boolean) {
        prefs.edit().putBoolean("$owner:$category", enabled).apply()
        if (enabled && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SocialPush.schedule(context, force = true)
        }
    }

    SheetCard {
        Text(stringResource(R.string.social_push_title))
        SocialToggle(stringResource(R.string.social_chats), messages, true) {
            messages = it
            save("messages", it)
        }
        SocialToggle(stringResource(R.string.social_activity), activity, true) {
            activity = it
            save("activity", it)
        }
    }
}
