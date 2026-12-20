package app.daynu.data

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDate

internal class ImportedArchives(private val context: Context) {
    internal data class Preview(val staging: File, val owner: PersonalSpace, val digest: String, val content: Content)

    internal data class Content(
        val days: List<Day>,
        val goals: List<Goal>,
        val periods: List<PeriodGoal>,
        val photos: List<Photo>,
        val profile: PersonalProfile?,
        val savedStreak: Streak,
        val highlights: List<Highlight>,
    )

    private fun directory(owner: PersonalSpace) =
        File(File(context.filesDir, "imported-archives"), owner.key.replace(':', '-'))

    suspend fun list(owner: PersonalSpace): List<String> = withContext(Dispatchers.IO) {
        require(context.activePersonalSpace == owner)
        directory(owner).listFiles().orEmpty().filter { it.isDirectory && digestPattern.matches(it.name) }
            .sortedByDescending(File::lastModified).map(File::getName)
    }

    suspend fun prepare(uri: Uri, owner: PersonalSpace): Preview = withContext(Dispatchers.IO) {
        require(context.activePersonalSpace == owner)
        val stage = Files.createTempDirectory(context.filesDir.toPath(), "daynu-restore-").toFile()
        try {
            val zip = File(stage, "source.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            zip.outputStream().buffered().use { output ->
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    DigestInputStream(input, digest).copyBounded(output, 1056L shl 20)
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            require(!File(directory(owner), hash).exists())
            val archiveContext = fileContext(stage)
            val db = database(stage)
            val content = try {
                val repo = Repository(db)
                Archive(archiveContext, repo, PersonalSpace.Local).restoreImported(zip, owner)
                read(db.dao())
            } finally {
                db.close()
            }
            require(context.activePersonalSpace == owner)
            Preview(stage, owner, hash, content)
        } catch (error: Throwable) {
            stage.deleteRecursively()
            throw error
        }
    }

    suspend fun confirm(preview: Preview) = commitLock.withLock {
        withContext(Dispatchers.IO) {
            require(context.activePersonalSpace == preview.owner)
            val destination = File(directory(preview.owner).apply { mkdirs() }, preview.digest)
            require(!destination.exists())
            Files.move(preview.staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            Unit
        }
    }

    suspend fun discard(preview: Preview) = withContext(Dispatchers.IO + NonCancellable) {
        preview.staging.deleteRecursively()
    }

    suspend fun open(owner: PersonalSpace, digest: String): Content = withContext(Dispatchers.IO) {
        require(context.activePersonalSpace == owner && digestPattern.matches(digest))
        val folder = File(directory(owner), digest)
        require(File(folder, "history.db").isFile)
        val db = database(folder)
        try {
            read(db.dao()).also { require(context.activePersonalSpace == owner) }
        } finally {
            db.close()
        }
    }

    fun photo(owner: PersonalSpace, digest: String, id: String): File? {
        if (context.activePersonalSpace != owner || !digestPattern.matches(digest)) return null
        return photoFile(fileContext(File(directory(owner), digest)), id, PersonalSpace.Local)
    }

    suspend fun export(owner: PersonalSpace, digest: String, uri: Uri) = withContext(Dispatchers.IO) {
        require(context.activePersonalSpace == owner && digestPattern.matches(digest))
        val zip = File(File(directory(owner), digest), "source.zip")
        zip.inputStream().use { input ->
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                input.copyBounded(output, zip.length())
            }
        }
    }

    private fun fileContext(directory: File) = object : ContextWrapper(context) {
        override fun getFilesDir() = directory
    }

    private fun database(directory: File) =
        Room.databaseBuilder(context, DayDatabase::class.java, File(directory, "history.db").absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()

    private suspend fun read(dao: DayDao) = Content(
        dao.days(), dao.goals(), dao.periods(), dao.photos(), dao.profile(),
        dao.prefs()?.let { streak(LocalDate.parse(it.latestDay), dao.documentStreakDays(it.latestDay).toSet()) } ?: Streak(),
        dao.highlights(),
    )

    private companion object {
        val digestPattern = Regex("[0-9a-f]{64}")
        val commitLock = Mutex()
    }
}
