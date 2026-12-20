package app.daynu.reminders

import android.Manifest
import android.annotation.SuppressLint
import app.daynu.AppLanguage
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.*
import app.daynu.MainActivity
import app.daynu.R
import app.daynu.data.PENDING
import app.daynu.data.PersonalSpace
import app.daynu.data.activePersonalSpace
import app.daynu.repository
import app.daynu.social.SharedGoalItem
import app.daynu.social.listSharedGoals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

private const val CHANNEL = "daynu-reminders"
private const val FUTURE = "daynu-reminder-times"
private const val RECHECK = "daynu-reminder-recheck"
private const val GREETING = 81
private const val PENDING_NOTICE = 82
private const val SHARED_GOAL_NOTICE = 83
private const val SHARED_GOAL_TAG_PREFIX = "shared-goal:"
private val schedulingLock = Mutex()

internal fun cancelReminderNotifications(manager: NotificationManager) {
    manager.cancel(GREETING)
    manager.cancel(PENDING_NOTICE)
    cancelSharedGoalNotifications(manager)
}

internal fun cancelSharedGoalNotifications(manager: NotificationManager) {
    runCatching {
        manager.activeNotifications
            .filter { it.id == SHARED_GOAL_NOTICE && it.tag != null }
            .forEach { manager.cancel(it.tag, SHARED_GOAL_NOTICE) }
    }
}

private fun SharedGoalItem.toScheduledReminder(): ScheduledSharedGoalReminder = ScheduledSharedGoalReminder(
    goalId = id,
    peerId = peerId,
    peerName = peerName,
    peerAlias = peerAlias,
    title = title,
    targetDate = targetDate,
    targetAtMillis = targetAt?.toEpochMilli(),
    status = status,
    myDone = myDone
)

private fun encodeSharedGoals(goals: List<ScheduledSharedGoalReminder>): String {
    val array = JSONArray()
    goals.sortedBy { it.goalId }.forEach { goal ->
        array.put(
            JSONObject()
                .put("goalId", goal.goalId)
                .put("peerId", goal.peerId)
                .put("peerName", goal.peerName)
                .put("peerAlias", goal.peerAlias)
                .put("title", goal.title)
                .put("targetDate", goal.targetDate?.toString() ?: JSONObject.NULL)
                .put("targetAtMillis", goal.targetAtMillis ?: JSONObject.NULL)
                .put("status", goal.status)
                .put("myDone", goal.myDone)
        )
    }
    return array.toString()
}

private fun decodeSharedGoals(raw: String?): List<ScheduledSharedGoalReminder> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val goalId = obj.optString("goalId").trim()
                val peerId = obj.optString("peerId").trim()
                if (goalId.isEmpty() || peerId.isEmpty()) continue
                val targetDate = if (obj.isNull("targetDate")) null
                    else runCatching { LocalDate.parse(obj.optString("targetDate")) }.getOrNull()
                val targetAtMillis = if (obj.isNull("targetAtMillis")) null else obj.optLong("targetAtMillis")
                add(
                    ScheduledSharedGoalReminder(
                        goalId = goalId,
                        peerId = peerId,
                        peerName = obj.optString("peerName"),
                        peerAlias = obj.optString("peerAlias"),
                        title = obj.optString("title"),
                        targetDate = targetDate,
                        targetAtMillis = targetAtMillis,
                        status = obj.optString("status"),
                        myDone = obj.optBoolean("myDone")
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}

internal class ReminderStore(
    private val context: Context,
    private val space: app.daynu.data.PersonalSpace = context.activePersonalSpace
) {
    private val prefs = context.getSharedPreferences(space.reminderPrefsName, Context.MODE_PRIVATE)
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun settings(): ReminderSettings {
        val defaultEnabled = !prefs.getBoolean("introHandled", false)
        return ReminderSettings(
            prefs.getBoolean("enabled", defaultEnabled),
            prefs.getBoolean("newDay", true),
            prefs.getBoolean("pending", true),
            prefs.getInt("hours", 2).coerceIn(1, 4),
            prefs.getInt("quietStart", 23 * 60).coerceIn(0, 1439),
            prefs.getInt("quietEnd", 8 * 60).coerceIn(0, 1439),
            Tone.entries.find { it.name == prefs.getString("tone", "") } ?: Tone.Kind,
            prefs.getBoolean("titles", false),
            prefs.getBoolean("sharedGoalStart", true)
        )
    }

    fun enableDefaultsForNewUser() {
        if (prefs.contains("enabled") || prefs.getBoolean("introHandled", false)) return
        save(ReminderSettings())
    }

    fun showInvitation() = !prefs.getBoolean("introHandled", false) && !prefs.contains("enabled")

    fun dismissInvitation() = prefs.edit { putBoolean("introHandled", true) }

    fun restore(value: ReminderSettings) {
        writeSettings(value.copy(enabled = false))
        if (context.activePersonalSpace == space) {
            cancelReminderNotifications(manager)
        }
    }

    private fun writeSettings(value: ReminderSettings) {
        prefs.edit {
            putBoolean("introHandled", true)
            putBoolean("enabled", value.enabled)
            putBoolean("newDay", value.newDay)
            putBoolean("pending", value.pending)
            putInt("hours", value.hours)
            putInt("quietStart", value.quietStart)
            putInt("quietEnd", value.quietEnd)
            putString("tone", value.tone.name)
            putBoolean("titles", value.titles)
            putBoolean("sharedGoalStart", value.sharedGoalStart)
        }
    }

    fun save(value: ReminderSettings) {
        writeSettings(value)
        if (value.enabled) ensureReminderChannel(context, manager)
        manager.cancel(GREETING)
        manager.cancel(PENDING_NOTICE)
        if (!value.enabled || !value.sharedGoalStart) {
            cancelSharedGoalNotifications(manager)
            clearActiveSharedGoalNotices()
        }
        requestReminderCheck(context, force = true)
    }

    fun writeSynced(value: ReminderSettings) {
        writeSettings(value)
    }

    fun syncSharedGoals(items: List<SharedGoalItem>): Boolean {
        val eligible = items.map { it.toScheduledReminder() }.filter { it.isEligible }
        val encoded = encodeSharedGoals(eligible)
        if (prefs.getString("sharedGoalsSnapshot", null) == encoded) return false
        prefs.edit { putString("sharedGoalsSnapshot", encoded) }
        return true
    }

    fun scheduledSharedGoals(): List<ScheduledSharedGoalReminder> =
        decodeSharedGoals(prefs.getString("sharedGoalsSnapshot", null))

    fun deliveredSharedGoalKeys(): Set<String> =
        prefs.getStringSet("sharedGoalsDelivered", emptySet()).orEmpty().toSet()

    @SuppressLint("UseKtx")
    fun recordSharedGoalDelivered(deliveryKey: String, retainKeys: Set<String>): Boolean {
        val updated = (deliveredSharedGoalKeys() + deliveryKey)
            .filter { it == deliveryKey || it in retainKeys }
            .toSet()
        return prefs.edit().putStringSet("sharedGoalsDelivered", updated).commit()
    }

    fun activeSharedGoalNotices(): Map<String, String> {
        val raw = prefs.getString("sharedGoalsNotified", null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { goalId ->
                    val value = obj.optString(goalId)
                    if (value.isNotBlank()) put(goalId, value)
                }
            }
        }.getOrDefault(emptyMap())
    }

    @SuppressLint("UseKtx")
    fun saveActiveSharedGoalNotices(notices: Map<String, String>) {
        val obj = JSONObject()
        notices.forEach { (goalId, key) -> obj.put(goalId, key) }
        prefs.edit().putString("sharedGoalsNotified", obj.toString()).commit()
    }

    fun clearActiveSharedGoalNotices() {
        prefs.edit { remove("sharedGoalsNotified") }
    }

    fun delivery() = Delivery(prefs.getString("day", "").orEmpty(), prefs.getBoolean("greeted", false),
        prefs.getInt("count", 0), prefs.getLong("lastAt", 0L),
        prefs.getString("lastGoal", "").orEmpty(), prefs.getString("lastMessage", "").orEmpty())

    @SuppressLint("UseKtx")
    fun record(state: Delivery): Boolean = prefs.edit().putString("day", state.day)
        .putBoolean("greeted", state.greeted).putInt("count", state.count).putLong("lastAt", state.lastAt)
        .putString("lastGoal", state.lastGoal).putString("lastMessage", state.lastMessage).commit()
}

internal fun canNotify(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED) return false
    val manager = context.getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

fun requestReminderCheck(context: Context, force: Boolean = false) {
    if (force || ReminderStore(context).settings().enabled) {
        WorkManager.getInstance(context).enqueueUniqueWork(RECHECK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ReminderWorker>().build())
    }
}

class ReminderWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = schedulingLock.withLock {
        try {
            reconcile()
            Result.success()
        } catch (_: IOException) {
            Result.retry()
        }
    }

    private suspend fun reconcile() {
        val context = applicationContext
        val space = context.activePersonalSpace
        val repo = (context as? app.daynu.DaynuApp)?.spaceManager?.repositoryFor(space) ?: context.repository
        val store = ReminderStore(context, space)
        val manager = context.getSystemService(NotificationManager::class.java)
        val settings = store.settings()
        if (settings.enabled || manager.getNotificationChannel(CHANNEL) != null) ensureReminderChannel(context, manager)
        if (!settings.enabled || !canNotify(context)) {
            cancelReminderNotifications(manager)
            store.clearActiveSharedGoalNotices()
            schedule(null)
            return
        }

        val day = repo.reminderDay()
        val calendar = repo.dayCalendar()
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        var last = store.delivery()
        if (day == null || day.span.key != last.day || !settings.newDay || day.goals.isNotEmpty() || day.removed > 0) {
            manager.cancel(GREETING)
        }
        if (day == null || day.span.key != last.day || !settings.pending ||
            day.goals.none { it.id == last.lastGoal && it.status == PENDING }) {
            manager.cancel(PENDING_NOTICE)
        }

        var plan = planReminder(day, settings, now, zone, last)
        if (day != null && plan.kind != null) {
            // A revision, completion, or account switch arriving while this check was starting wins over the old snapshot.
            if (context.activePersonalSpace != space) return
            val fresh = repo.reminderDay()
            if (fresh != day || store.settings() != settings || !canNotify(context) ||
                zone != ZoneId.systemDefault() || !settings.allowed(System.currentTimeMillis(), zone)) {
                schedule(System.currentTimeMillis() + 1_000)
                return
            }
            currentCoroutineContext().ensureActive()
            if (context.activePersonalSpace != space) return
            val kind = requireNotNull(plan.kind)
            val state = last.forDay(day.span.key)
            val goal = if (kind == ReminderKind.Pending) pickGoal(day, last.lastGoal) else null
            val message = reminderMessage(AppLanguage.context(context), kind, messageTone(settings, day.span, now, zone),
                goal?.title?.takeIf { settings.titles }, last.lastMessage)
            last = if (kind == ReminderKind.Start) state.copy(greeted = true, lastMessage = message.key)
                else state.copy(count = state.count + 1, lastAt = now, lastGoal = requireNotNull(goal).id, lastMessage = message.key)
            if (!store.record(last)) throw IOException("Could not persist notification delivery")
            if (context.activePersonalSpace == space && canNotify(context) && settings == store.settings()) {
                publish(context, manager, kind, message)
            }
            plan = planReminder(day, settings, now, zone, last)
        }

        val sharedNext = reconcileSharedGoals(context, space, store, manager, calendar, settings, now, zone)
        val nextWakeup = listOfNotNull(plan.next, sharedNext).minOrNull()
        schedule(nextWakeup)
    }

    private suspend fun reconcileSharedGoals(
        context: Context,
        space: PersonalSpace,
        store: ReminderStore,
        manager: NotificationManager,
        calendar: app.daynu.data.DayCalendar?,
        settings: ReminderSettings,
        now: Long,
        zone: ZoneId
    ): Long? {
        if (!settings.sharedGoalStart || space !is PersonalSpace.Account || calendar == null) {
            cancelSharedGoalNotifications(manager)
            store.clearActiveSharedGoalNotices()
            return null
        }

        var goals = store.scheduledSharedGoals()
        var delivered = store.deliveredSharedGoalKeys()
        var sharedPlan = planSharedGoalReminders(goals, calendar, settings, now, zone, delivered)

        // Only query Supabase when a scheduled shared-goal reminder is actually due right now,
        // so remote cancellations, completions, or date changes are honored without polling.
        if (sharedPlan.due.isNotEmpty()) {
            val social = (context as? app.daynu.DaynuApp)?.socialClient
            if (social != null) {
                val refreshed = withTimeoutOrNull(3_000L) {
                    try {
                        social.restore()
                        if (social.session.value?.id == space.userId) {
                            social.listSharedGoals(space.userId)
                        } else null
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        null
                    }
                }
                if (refreshed != null) {
                    store.syncSharedGoals(refreshed)
                    goals = store.scheduledSharedGoals()
                    sharedPlan = planSharedGoalReminders(goals, calendar, settings, now, zone, delivered)
                }
            }
        }

        val activeNotices = store.activeSharedGoalNotices().toMutableMap()
        val iterator = activeNotices.entries.iterator()
        var noticesChanged = false
        while (iterator.hasNext()) {
            val (goalId, shownDeliveryKey) = iterator.next()
            val expectedKey = sharedPlan.activeDeliveryKeys[goalId]
            if (expectedKey == null || expectedKey != shownDeliveryKey) {
                manager.cancel("$SHARED_GOAL_TAG_PREFIX$goalId", SHARED_GOAL_NOTICE)
                iterator.remove()
                noticesChanged = true
            }
        }

        val retainKeys = sharedPlan.activeDeliveryKeys.values.toSet()
        for (due in sharedPlan.due) {
            currentCoroutineContext().ensureActive()
            if (context.activePersonalSpace != space || !canNotify(context) || store.settings() != settings) break
            if (!settings.allowed(System.currentTimeMillis(), ZoneId.systemDefault())) {
                return System.currentTimeMillis() + 60_000L
            }
            if (!store.recordSharedGoalDelivered(due.deliveryKey, retainKeys)) {
                throw IOException("Could not persist shared-goal reminder delivery")
            }
            delivered = delivered + due.deliveryKey
            val localized = AppLanguage.context(context)
            val message = sharedGoalReminderMessage(localized, due.goal, settings.titles)
            publishSharedGoal(context, manager, due.goal, message)
            activeNotices[due.goal.goalId] = due.deliveryKey
            noticesChanged = true
        }
        if (noticesChanged) store.saveActiveSharedGoalNotices(activeNotices)

        return planSharedGoalReminders(goals, calendar, settings, now, zone, delivered).nextAt
    }

    private suspend fun schedule(at: Long?) {
        val manager = WorkManager.getInstance(applicationContext)
        val name = at?.let { "$FUTURE-$it" }
        manager.getWorkInfosByTagFlow(FUTURE).first()
            .filter { it.state == WorkInfo.State.ENQUEUED && (name == null || name !in it.tags) }
            .forEach { manager.cancelWorkById(it.id) }
        if (at != null && name != null) {
            val request = OneTimeWorkRequestBuilder<ReminderWorker>().addTag(FUTURE).addTag(name)
                .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(500L), TimeUnit.MILLISECONDS).build()
            manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
        }
    }
}

private fun ensureReminderChannel(context: Context, manager: NotificationManager) {
    manager.createNotificationChannel(NotificationChannel(CHANNEL, AppLanguage.context(context).getString(R.string.reminders_channel), NotificationManager.IMPORTANCE_DEFAULT))
}

@SuppressLint("MissingPermission")
private fun publish(context: Context, manager: NotificationManager, kind: ReminderKind, message: ReminderMessage) {
    val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
        .setAction(MainActivity.TODAY).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val public = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_reminder)
        .setContentTitle("Daynu").setContentText(AppLanguage.context(context).getString(R.string.reminders_private)).build()
    val private = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_reminder)
        .setContentTitle(message.title).setContentText(message.text).setStyle(NotificationCompat.BigTextStyle().bigText(message.text))
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
        .setCategory(NotificationCompat.CATEGORY_REMINDER).setAutoCancel(true).setContentIntent(open).build()
    manager.notify(if (kind == ReminderKind.Start) GREETING else PENDING_NOTICE, private)
}

@SuppressLint("MissingPermission")
private fun publishSharedGoal(
    context: Context,
    manager: NotificationManager,
    goal: ScheduledSharedGoalReminder,
    message: ReminderMessage
) {
    val openIntent = Intent(context, MainActivity::class.java)
        .setAction(MainActivity.SHARED_GOAL)
        .putExtra(MainActivity.EXTRA_SHARED_GOAL_ID, goal.goalId)
        .putExtra(MainActivity.EXTRA_SHARED_GOAL_PEER_ID, goal.peerId)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val open = PendingIntent.getActivity(
        context,
        goal.goalId.hashCode(),
        openIntent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val localized = AppLanguage.context(context)
    val publicNotice = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_reminder)
        .setContentTitle("Daynu")
        .setContentText(localized.getString(R.string.reminders_private))
        .build()
    val privateNotice = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_reminder)
        .setContentTitle(message.title)
        .setContentText(message.text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message.text))
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicNotice)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setAutoCancel(true)
        .setContentIntent(open)
        .build()
    manager.notify("$SHARED_GOAL_TAG_PREFIX${goal.goalId}", SHARED_GOAL_NOTICE, privateNotice)
}
