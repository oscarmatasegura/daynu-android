package app.daynu.sync

import android.content.Context
import app.daynu.data.*
import app.daynu.reminders.ReminderSettings
import app.daynu.reminders.Tone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object SyncEntityType {
    const val CUT_RULE = "cut_rule"
    const val PREFERENCES = "preferences"
    const val PERSONAL_PROFILE = "personal_profile"
    const val REMINDER_SETTINGS = "reminder_settings"
    const val DAY = "day"
    const val GOAL = "goal"
    const val PERIOD_GOAL = "period_goal"
    const val PHOTO = "photo"
    const val MONTH_COVER = "month_cover"
    const val HIGHLIGHT = "highlight"
    const val ROUTINE = "routine"
    const val ROUTINE_SKIP = "routine_skip"
}

enum class CloudSyncPhase {
    IDLE,
    SYNCING,
    SYNCED,
    OFFLINE,
    ERROR,
    DISABLED
}

data class CloudSyncStatus(
    val phase: CloudSyncPhase = CloudSyncPhase.IDLE,
    val enabled: Boolean = true,
    val lastSyncedAt: Long = 0L,
    val lastError: String? = null,
    val quotaUsedBytes: Long = 0L,
    val quotaLimitBytes: Long = 262_144_000L
)

internal data class SyncRecord(
    val entityType: String,
    val entityKey: String,
    val payload: JSONObject,
    val payloadHash: String,
    val deleted: Boolean,
    val clientUpdatedAt: Long,
    val serverSeq: Long = 0L
) {
    val compositeKey: String get() = "$entityType:$entityKey"

    fun toMutationJson(): JSONObject = JSONObject()
        .put("entity_type", entityType)
        .put("entity_key", entityKey)
        .put("payload", payload)
        .put("payload_hash", payloadHash)
        .put("deleted", deleted)
        .put("client_updated_at", clientUpdatedAt)

    companion object {
        fun fromRemoteJson(obj: JSONObject): SyncRecord = SyncRecord(
            entityType = obj.getString("entity_type"),
            entityKey = obj.getString("entity_key"),
            payload = obj.optJSONObject("payload") ?: JSONObject(),
            payloadHash = obj.optString("payload_hash"),
            deleted = obj.optBoolean("deleted", false),
            clientUpdatedAt = obj.optLong("client_updated_at", 0L),
            serverSeq = obj.optLong("server_seq", 0L)
        )
    }
}

internal data class SyncedRecordMeta(
    val hash: String,
    val updatedAt: Long,
    val deleted: Boolean = false
)

internal data class CloudSyncManifest(
    val cursor: Long = 0L,
    val syncedRecords: Map<String, SyncedRecordMeta> = emptyMap(),
    val uploadedPhotos: Set<String> = emptySet(),
    val lastSyncedAt: Long = 0L,
    val lastError: String? = null,
    val quotaUsedBytes: Long = 0L,
    val quotaLimitBytes: Long = 262_144_000L
) {
    val isInitialSync: Boolean get() = cursor == 0L && syncedRecords.isEmpty()

    fun encode(): String {
        val recordsObj = JSONObject()
        syncedRecords.forEach { (key, meta) ->
            recordsObj.put(
                key,
                JSONObject()
                    .put("h", meta.hash)
                    .put("t", meta.updatedAt)
                    .put("d", meta.deleted)
            )
        }
        val photosArr = JSONArray()
        uploadedPhotos.sorted().forEach { photosArr.put(it) }
        return JSONObject()
            .put("cursor", cursor)
            .put("records", recordsObj)
            .put("uploadedPhotos", photosArr)
            .put("lastSyncedAt", lastSyncedAt)
            .put("lastError", lastError ?: JSONObject.NULL)
            .put("quotaUsedBytes", quotaUsedBytes)
            .put("quotaLimitBytes", quotaLimitBytes)
            .toString()
    }

    companion object {
        fun decode(raw: String?): CloudSyncManifest {
            if (raw.isNullOrBlank()) return CloudSyncManifest()
            return runCatching {
                val obj = JSONObject(raw)
                val recordsObj = obj.optJSONObject("records")
                val records = linkedMapOf<String, SyncedRecordMeta>()
                if (recordsObj != null) {
                    recordsObj.keys().forEach { key ->
                        val item = recordsObj.optJSONObject(key) ?: return@forEach
                        records[key] = SyncedRecordMeta(
                            hash = item.optString("h"),
                            updatedAt = item.optLong("t", 0L),
                            deleted = item.optBoolean("d", false)
                        )
                    }
                }
                val photosArr = obj.optJSONArray("uploadedPhotos")
                val photos = linkedSetOf<String>()
                if (photosArr != null) {
                    for (i in 0 until photosArr.length()) {
                        val id = photosArr.optString(i)
                        if (id.isNotBlank()) photos += id
                    }
                }
                CloudSyncManifest(
                    cursor = obj.optLong("cursor", 0L),
                    syncedRecords = records,
                    uploadedPhotos = photos,
                    lastSyncedAt = obj.optLong("lastSyncedAt", 0L),
                    lastError = if (obj.isNull("lastError")) null else obj.optString("lastError").takeIf { it.isNotBlank() },
                    quotaUsedBytes = obj.optLong("quotaUsedBytes", 0L),
                    quotaLimitBytes = obj.optLong("quotaLimitBytes", 262_144_000L)
                )
            }.getOrDefault(CloudSyncManifest())
        }
    }
}

internal object CloudSyncStateRegistry {
    private val states = ConcurrentHashMap<String, MutableStateFlow<CloudSyncStatus>>()

    fun flow(userId: String, initial: CloudSyncStatus = CloudSyncStatus()): StateFlow<CloudSyncStatus> =
        states.computeIfAbsent(userId) { MutableStateFlow(initial) }.asStateFlow()

    fun update(userId: String, status: CloudSyncStatus) {
        states.computeIfAbsent(userId) { MutableStateFlow(status) }.value = status
    }
}

internal class CloudSyncStore(
    context: Context,
    private val account: PersonalSpace.Account
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("daynu_cloud_sync_${account.userId}", Context.MODE_PRIVATE)
    private val manifestFile: File
        get() = File(File(File(appContext.filesDir, "accounts"), account.userId).apply { mkdirs() }, "cloud_sync_manifest.json")

    fun isEnabled(): Boolean = prefs.getBoolean("enabled", true)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).apply()
        val current = currentStatus()
        CloudSyncStateRegistry.update(
            account.userId,
            current.copy(
                enabled = enabled,
                phase = if (!enabled) CloudSyncPhase.DISABLED else if (current.lastSyncedAt > 0L) CloudSyncPhase.SYNCED else CloudSyncPhase.IDLE
            )
        )
    }

    fun readManifest(): CloudSyncManifest {
        val file = manifestFile
        if (!file.isFile) return CloudSyncManifest()
        return runCatching { CloudSyncManifest.decode(file.readText()) }.getOrDefault(CloudSyncManifest())
    }

    fun writeManifest(manifest: CloudSyncManifest) {
        val target = manifestFile
        val tmp = File(target.parentFile, "cloud_sync_manifest.tmp")
        tmp.writeText(manifest.encode())
        if (!tmp.renameTo(target)) {
            target.writeText(manifest.encode())
            tmp.delete()
        }
    }

    fun currentStatus(): CloudSyncStatus {
        val manifest = readManifest()
        val enabled = isEnabled()
        val phase = when {
            !enabled -> CloudSyncPhase.DISABLED
            manifest.lastError != null -> CloudSyncPhase.ERROR
            manifest.lastSyncedAt > 0L -> CloudSyncPhase.SYNCED
            else -> CloudSyncPhase.IDLE
        }
        return CloudSyncStatus(
            phase = phase,
            enabled = enabled,
            lastSyncedAt = manifest.lastSyncedAt,
            lastError = manifest.lastError,
            quotaUsedBytes = manifest.quotaUsedBytes,
            quotaLimitBytes = manifest.quotaLimitBytes
        )
    }

    fun statusFlow(): StateFlow<CloudSyncStatus> =
        CloudSyncStateRegistry.flow(account.userId, currentStatus())

    fun publishStatus(status: CloudSyncStatus) {
        CloudSyncStateRegistry.update(account.userId, status)
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun sha256Hex(text: String): String = sha256Hex(text.encodeToByteArray())

internal fun canonicalJsonHash(obj: JSONObject): String {
    val sortedKeys = obj.keys().asSequence().toList().sorted()
    val canonical = JSONObject()
    sortedKeys.forEach { key -> canonical.put(key, obj.get(key)) }
    return sha256Hex(canonical.toString())
}

// --- Entity Serialization & Deserialization ---

internal fun CutRule.toSyncJson(): JSONObject = JSONObject()
    .put("fromDay", fromDay)
    .put("minute", minute)
    .put("zone", zone)

internal fun cutRuleFromSyncJson(obj: JSONObject): CutRule = CutRule(
    fromDay = obj.getLong("fromDay"),
    minute = obj.getInt("minute"),
    zone = obj.getString("zone")
)

internal fun Preferences.toSyncJson(): JSONObject = JSONObject()
    .put("latestDay", latestDay)
    .put("showTitles", showTitles)
    .put("haptics", haptics)
    .put("widgetTip", widgetTip)
    .put("memoryPromptDismissedDay", memoryPromptDismissedDay ?: JSONObject.NULL)

internal fun preferencesFromSyncJson(obj: JSONObject): Preferences = Preferences(
    id = 1,
    latestDay = obj.getString("latestDay"),
    showTitles = obj.optBoolean("showTitles", false),
    haptics = obj.optBoolean("haptics", true),
    widgetTip = obj.optBoolean("widgetTip", true),
    memoryPromptDismissedDay = if (obj.isNull("memoryPromptDismissedDay")) null else obj.optString("memoryPromptDismissedDay").takeIf { it.isNotBlank() }
)

internal fun PersonalProfile.toSyncJson(): JSONObject = JSONObject()
    .put("name", name)
    .put("bio", bio)
    .put("avatar", avatar)

internal fun personalProfileFromSyncJson(obj: JSONObject): PersonalProfile = PersonalProfile(
    id = 1,
    name = obj.optString("name", ""),
    bio = obj.optString("bio", ""),
    avatar = obj.optString("avatar", "")
)

internal fun ReminderSettings.toSyncJson(): JSONObject = JSONObject()
    .put("newDay", newDay)
    .put("pending", pending)
    .put("hours", hours)
    .put("quietStart", quietStart)
    .put("quietEnd", quietEnd)
    .put("tone", tone.name)
    .put("titles", titles)
    .put("sharedGoalStart", sharedGoalStart)

internal fun reminderSettingsFromSyncJson(obj: JSONObject, localEnabled: Boolean): ReminderSettings = ReminderSettings(
    enabled = localEnabled,
    newDay = obj.optBoolean("newDay", true),
    pending = obj.optBoolean("pending", true),
    hours = obj.optInt("hours", 2).coerceIn(1, 4),
    quietStart = obj.optInt("quietStart", 23 * 60).coerceIn(0, 1439),
    quietEnd = obj.optInt("quietEnd", 8 * 60).coerceIn(0, 1439),
    tone = Tone.entries.find { it.name == obj.optString("tone") } ?: Tone.Kind,
    titles = obj.optBoolean("titles", false),
    sharedGoalStart = obj.optBoolean("sharedGoalStart", true)
)

internal fun Day.toSyncJson(): JSONObject = JSONObject()
    .put("date", date)
    .put("start", start)
    .put("end", end)
    .put("removed", removed)
    .put("celebrated", celebrated)
    .put("edited", edited)
    .put("note", note)

internal fun dayFromSyncJson(obj: JSONObject): Day = Day(
    date = obj.getString("date"),
    start = obj.getLong("start"),
    end = obj.getLong("end"),
    removed = obj.optInt("removed", 0),
    celebrated = obj.optBoolean("celebrated", false),
    edited = obj.optBoolean("edited", false),
    note = obj.optString("note", "")
)

internal fun Goal.toSyncJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("day", day)
    .put("title", title)
    .put("status", status)
    .put("created", created)
    .put("finished", finished ?: JSONObject.NULL)
    .put("revision", revision)

internal fun goalFromSyncJson(obj: JSONObject): Goal = Goal(
    id = obj.getString("id"),
    day = obj.getString("day"),
    title = obj.getString("title"),
    status = obj.optString("status", PENDING),
    created = obj.getLong("created"),
    finished = if (obj.isNull("finished")) null else obj.optLong("finished"),
    revision = obj.optLong("revision", 0L)
)

internal fun PeriodGoal.toSyncJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("kind", kind)
    .put("start", start)
    .put("title", title)
    .put("unit", unit)
    .put("target", target)
    .put("value", value)

internal fun periodGoalFromSyncJson(obj: JSONObject): PeriodGoal = PeriodGoal(
    id = obj.getString("id"),
    kind = obj.getString("kind"),
    start = obj.getString("start"),
    title = obj.getString("title"),
    unit = obj.optString("unit", ""),
    target = obj.getInt("target"),
    value = obj.optInt("value", 0)
)

internal fun Photo.toSyncJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("day", day ?: JSONObject.NULL)
    .put("goal", goal ?: JSONObject.NULL)
    .put("savedAt", savedAt ?: JSONObject.NULL)
    .put("note", note)
    .put("legacyDay", legacyDay ?: JSONObject.NULL)
    .put("periodGoal", periodGoal ?: JSONObject.NULL)
    .put("memoryDay", memoryDay ?: JSONObject.NULL)

internal fun photoFromSyncJson(obj: JSONObject): Photo = Photo(
    id = obj.getString("id"),
    day = if (obj.isNull("day")) null else obj.optString("day").takeIf { it.isNotBlank() },
    goal = if (obj.isNull("goal")) null else obj.optString("goal").takeIf { it.isNotBlank() },
    savedAt = if (obj.isNull("savedAt")) null else obj.optLong("savedAt"),
    note = obj.optString("note", ""),
    legacyDay = if (obj.isNull("legacyDay")) null else obj.optString("legacyDay").takeIf { it.isNotBlank() },
    periodGoal = if (obj.isNull("periodGoal")) null else obj.optString("periodGoal").takeIf { it.isNotBlank() },
    memoryDay = if (obj.isNull("memoryDay")) null else obj.optString("memoryDay").takeIf { it.isNotBlank() }
)

internal fun MonthCover.toSyncJson(): JSONObject = JSONObject().put("month", month)
internal fun monthCoverFromSyncJson(obj: JSONObject): MonthCover = MonthCover(month = obj.getString("month"))

internal fun Highlight.toSyncJson(): JSONObject = JSONObject()
    .put("month", month)
    .put("position", position)
    .put("photoId", photoId)

internal fun highlightFromSyncJson(obj: JSONObject): Highlight = Highlight(
    month = obj.getString("month"),
    position = obj.getInt("position"),
    photoId = obj.getString("photoId")
)

internal fun Routine.toSyncJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("daysMask", daysMask)
    .put("active", active)
    .put("createdAt", createdAt)

internal fun routineFromSyncJson(obj: JSONObject): Routine = Routine(
    id = obj.getString("id"),
    title = obj.getString("title"),
    daysMask = obj.optInt("daysMask", 127).coerceIn(1, 127),
    active = obj.optBoolean("active", true),
    createdAt = obj.optLong("createdAt", 0L)
)

internal fun RoutineSkip.toSyncJson(): JSONObject = JSONObject()
    .put("routineId", routineId)
    .put("day", day)

internal fun routineSkipFromSyncJson(obj: JSONObject): RoutineSkip = RoutineSkip(
    routineId = obj.getString("routineId"),
    day = obj.getString("day")
)

internal fun isValidUuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
