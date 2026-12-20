package app.daynu.data

import app.daynu.R
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import app.daynu.DaynuApp
import app.daynu.reminders.ReminderStore
import app.daynu.reminders.cancelReminderNotifications
import app.daynu.reminders.requestReminderCheck
import app.daynu.widget.clearWidgetsForAccountSwitch
import app.daynu.widget.requestRefresh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed class PersonalSpace {
    abstract val key: String
    abstract val dbName: String
    abstract val reminderPrefsName: String

    fun photosDir(context: Context): File = when (this) {
        Local -> File(context.filesDir, "photos")
        is Account -> File(File(File(context.filesDir, "accounts"), userId), "photos")
    }

    data object Local : PersonalSpace() {
        override val key = "local"
        override val dbName = "daynu.db"
        override val reminderPrefsName = "daynu-reminders"
    }

    data class Account(val userId: String) : PersonalSpace() {
        init {
            require(isValidAccountId(userId)) { "Identificador de cuenta no válido." }
        }
        override val key = "account:$userId"
        override val dbName = "daynu_acct_$userId.db"
        override val reminderPrefsName = "daynu-reminders-$userId"
    }

    companion object {
        fun fromUserId(userId: String?): PersonalSpace {
            val clean = userId?.trim()?.lowercase()
            return if (clean != null && isValidAccountId(clean)) Account(clean) else Local
        }

        fun isValidAccountId(value: String): Boolean = try {
            UUID.fromString(value).toString() == value
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}

val Context.activePersonalSpace: PersonalSpace
    get() = (applicationContext as? DaynuApp)?.spaceManager?.currentSpace ?: PersonalSpace.Local

data class LocalMigrationSummary(
    val days: Int,
    val goals: Int,
    val periods: Int,
    val photos: Int,
    val hasProfile: Boolean
) {
    val hasData: Boolean get() = days > 0 || goals > 0 || periods > 0 || photos > 0 || hasProfile
}

@SuppressLint("ApplySharedPref")
class AccountSpaceManager(
    context: Context,
    private val dbFactory: (Context, String) -> DayDatabase = { ctx, name ->
        Room.databaseBuilder(ctx, DayDatabase::class.java, name).build()
    }
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("daynu_account_space", Context.MODE_PRIVATE)
    private val repoLock = Any()
    private val migrationLock = Mutex()
    private val repositories = mutableMapOf<String, Repository>()

    private val state = MutableStateFlow(PersonalSpace.fromUserId(prefs.getString("active_account_id", null)))
    val activeSpace: StateFlow<PersonalSpace> = state.asStateFlow()
    val currentSpace: PersonalSpace get() = state.value

    fun repositoryFor(space: PersonalSpace): Repository = synchronized(repoLock) {
        repositories.getOrPut(space.key) {
            Repository(dbFactory(appContext, space.dbName))
        }
    }

    fun activeRepository(): Repository = repositoryFor(currentSpace)

    fun switchToUser(userId: String?, notifySystem: Boolean = true): PersonalSpace {
        val target = PersonalSpace.fromUserId(userId)
        val changed = synchronized(repoLock) {
            if (state.value == target) {
                false
            } else {
                val editor = prefs.edit()
                when (target) {
                    PersonalSpace.Local -> editor.remove("active_account_id")
                    is PersonalSpace.Account -> editor.putString("active_account_id", target.userId)
                }
                editor.commit()
                state.value = target
                true
            }
        }
        if (changed && notifySystem) {
            appContext.getSystemService(NotificationManager::class.java)?.let(::cancelReminderNotifications)
            clearWidgetsForAccountSwitch(appContext)
            requestRefresh(appContext)
            requestReminderCheck(appContext, force = true)
        }
        return target
    }

    fun migrationPromptHandled(userId: String): Boolean {
        val clean = userId.trim().lowercase()
        return prefs.getBoolean("migration_handled_$clean", false)
    }

    fun markMigrationPromptHandled(userId: String) {
        val clean = userId.trim().lowercase()
        prefs.edit().putBoolean("migration_handled_$clean", true).commit()
    }

    suspend fun inspectSpace(space: PersonalSpace): LocalMigrationSummary = withContext(Dispatchers.IO) {
        val dao = repositoryFor(space).dao
        val profile = dao.profile()
        LocalMigrationSummary(
            days = dao.days().size,
            goals = dao.goals().size,
            periods = dao.periods().size,
            photos = dao.photos().size,
            hasProfile = profile != null && (profile.name.isNotBlank() || profile.bio.isNotBlank() || profile.avatar.isNotBlank())
        )
    }

    suspend fun shouldOfferLocalMigration(account: PersonalSpace.Account): LocalMigrationSummary? {
        if (migrationPromptHandled(account.userId)) return null
        val local = inspectSpace(PersonalSpace.Local)
        if (!local.hasData) return null
        val target = inspectSpace(account)
        if (target.hasData) {
            markMigrationPromptHandled(account.userId)
            return null
        }
        return local
    }

    /**
     * Copies all personal data (Room tables, JPEG photos, and reminder preferences)
     * from [PersonalSpace.Local] into an empty [account] space.
     * Local data is intentionally preserved untouched so signing out never loses memories.
     */
    suspend fun copyLocalToAccount(account: PersonalSpace.Account): LocalMigrationSummary = migrationLock.withLock {
        withContext(Dispatchers.IO) {
            val sourceRepo = repositoryFor(PersonalSpace.Local)
            val targetRepo = repositoryFor(account)
            val copiedPhotos = mutableListOf<File>()
            val summary = try {
                targetRepo.db.withTransaction {
                    val targetProfile = targetRepo.dao.profile()
                    check(targetRepo.dao.days().isEmpty() && targetRepo.dao.periods().isEmpty() &&
                        targetRepo.dao.photos().isEmpty() && targetProfile?.let {
                            it.name.isNotBlank() || it.bio.isNotBlank() || it.avatar.isNotBlank()
                        } != true) {
                        failWithMessage(R.string.error_account_has_data)
                    }
                    val rules = sourceRepo.dao.rules()
                    val sourcePrefs = sourceRepo.dao.prefs()
                    val days = sourceRepo.dao.days()
                    val goals = sourceRepo.dao.goals()
                    val periods = sourceRepo.dao.periods()
                    val photos = sourceRepo.dao.photos()
                    val profile = sourceRepo.dao.profile()
                    val covers = sourceRepo.dao.covers()
                    val highlights = sourceRepo.dao.highlights()
                    val routines = sourceRepo.dao.routines()
                    val routineSkips = sourceRepo.dao.routineSkips()

                    val targetSql = targetRepo.db.openHelper.writableDatabase
                    targetSql.execSQL("DELETE FROM Preferences")
                    targetSql.execSQL("DELETE FROM CutRule")
                    targetSql.execSQL("DELETE FROM PersonalProfile")
                    targetSql.execSQL("DELETE FROM MonthCover")
                    targetSql.execSQL("DELETE FROM RoutineSkip")
                    targetSql.execSQL("DELETE FROM Routine")

                    rules.forEach { targetRepo.dao.addRule(it) }
                    if (sourcePrefs != null) targetRepo.dao.put(sourcePrefs)
                    days.forEach { targetRepo.dao.put(it) }
                    goals.forEach { targetRepo.dao.put(it) }
                    periods.forEach { targetRepo.dao.put(it) }
                    if (profile != null) targetRepo.dao.put(profile)
                    covers.forEach { targetRepo.dao.add(it) }
                    routines.forEach { targetRepo.dao.put(it) }
                    routineSkips.forEach { targetRepo.dao.add(it) }

                    val targetPhotosDir = account.photosDir(appContext).apply { mkdirs() }
                    photos.forEach { photo ->
                        val src = photoFile(appContext, photo.id, PersonalSpace.Local)
                        val dst = File(targetPhotosDir, "${photo.id}.jpg")
                        if (!src.isFile || src.length() == 0L) failWithMessage(R.string.error_old_photo)
                        val staged = File.createTempFile("copy-", ".tmp", targetPhotosDir)
                        try {
                            src.copyTo(staged, overwrite = true)
                            java.nio.file.Files.move(staged.toPath(), dst.toPath())
                            copiedPhotos.add(dst)
                        } finally {
                            staged.delete()
                        }
                        targetRepo.dao.add(photo)
                    }
                    if (highlights.isNotEmpty()) targetRepo.dao.add(highlights)

                    LocalMigrationSummary(
                        days = days.size,
                        goals = goals.size,
                        periods = periods.size,
                        photos = photos.size,
                        hasProfile = profile != null && (profile.name.isNotBlank() || profile.bio.isNotBlank() || profile.avatar.isNotBlank())
                    )
                }
            } catch (e: Exception) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    val retained = targetRepo.dao.photos().mapTo(mutableSetOf()) { it.id }
                    copiedPhotos.filterNot { it.nameWithoutExtension in retained }.forEach { it.delete() }
                }
                throw e
            }
            val localReminders = ReminderStore(appContext, PersonalSpace.Local).settings()
            ReminderStore(appContext, account).restore(localReminders)
            markMigrationPromptHandled(account.userId)
            summary
        }
    }

    suspend fun cleanupOrphanPhotos(startedAt: Long) = withContext(Dispatchers.IO) {
        val spaces = buildList {
            add(PersonalSpace.Local)
            File(appContext.filesDir, "accounts").listFiles()
                ?.filter { it.isDirectory && PersonalSpace.isValidAccountId(it.name) }
                ?.forEach { add(PersonalSpace.Account(it.name)) }
        }
        spaces.forEach { space ->
            val directory = space.photosDir(appContext)
            val candidates = directory.listFiles()?.filter { it.lastModified() < startedAt }.orEmpty()
            if (candidates.isNotEmpty()) {
                val live = try {
                    repositoryFor(space).dao.photos().map { it.id }.toSet()
                } catch (_: Exception) {
                    return@forEach
                }
                candidates.filterNot { it.nameWithoutExtension in live }.forEach { it.delete() }
            }
        }
    }

    fun closeAll() = synchronized(repoLock) {
        repositories.values.forEach { it.db.close() }
        repositories.clear()
    }
}
