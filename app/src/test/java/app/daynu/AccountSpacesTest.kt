package app.daynu

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import app.daynu.data.*
import app.daynu.reminders.ReminderSettings
import app.daynu.reminders.ReminderStore
import app.daynu.reminders.Tone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AccountSpacesTest {
    private lateinit var context: Context
    private lateinit var manager: AccountSpaceManager
    private val accountA = PersonalSpace.Account("11111111-1111-4111-8111-111111111111")
    private val accountB = PersonalSpace.Account("22222222-2222-4222-8222-222222222222")

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("daynu_account_space", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "photos").deleteRecursively()
        File(context.filesDir, "accounts").deleteRecursively()
        manager = AccountSpaceManager(context) { ctx, name ->
            Room.databaseBuilder(ctx, DayDatabase::class.java, name).allowMainThreadQueries().build()
        }
    }

    @After
    fun tearDown() {
        manager.closeAll()
        listOf(PersonalSpace.Local.dbName, accountA.dbName, accountB.dbName).forEach {
            context.deleteDatabase(it)
        }
        File(context.filesDir, "photos").deleteRecursively()
        File(context.filesDir, "accounts").deleteRecursively()
    }

    private fun createTempJpeg(name: String): File {
        val file = File(context.cacheDir, name)
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
        return file
    }

    @Test
    fun spacesIsolateGoalsProfilesPhotosAndRemindersAcrossAccountSwitches() = runBlocking {
        val zone = ZoneId.of("Europe/Madrid")
        val localRepo = manager.repositoryFor(PersonalSpace.Local)
        localRepo.setup(240, zone)
        val localDay = localRepo.read().span!!.key
        localRepo.add(localDay, "Objetivo local", false)
        localRepo.saveProfile("Local User", "Bio local", AvatarPreset.Neutral.style())
        ReminderStore(context, PersonalSpace.Local).restore(
            ReminderSettings(enabled = true, newDay = true, pending = true, hours = 3, quietStart = 1320, quietEnd = 480, tone = Tone.Playful, titles = true)
        )

        manager.switchToUser(accountA.userId, notifySystem = false)
        assertEquals(accountA, manager.currentSpace)
        val repoA = manager.activeRepository()
        assertNull(repoA.read().prefs)
        repoA.setup(300, zone)
        val dayA = repoA.read().span!!.key
        repoA.add(dayA, "Objetivo cuenta A", false)
        repoA.saveProfile("Alice", "Bio A", AvatarPreset.Feminine.style())
        val imgA = createTempJpeg("a.jpg")
        Archive(context, repoA, accountA).attach(Uri.fromFile(imgA), dayA, null, "Recuerdo A")

        manager.switchToUser(accountB.userId, notifySystem = false)
        assertEquals(accountB, manager.currentSpace)
        val repoB = manager.activeRepository()
        assertTrue(repoB.dao.goals().isEmpty())
        assertTrue(repoB.dao.photos().isEmpty())
        assertNull(repoB.dao.profile())
        repoB.setup(360, zone)
        val dayB = repoB.read().span!!.key
        repoB.add(dayB, "Objetivo cuenta B", false)
        repoB.saveProfile("Bob", "Bio B", AvatarPreset.Masculine.style())

        // Logout returns to Local without losing any space data.
        manager.switchToUser(null, notifySystem = false)
        assertEquals(PersonalSpace.Local, manager.currentSpace)
        assertEquals(listOf("Objetivo local"), manager.activeRepository().dao.goals().map { it.title })
        assertEquals("Local User", manager.activeRepository().dao.profile()?.name)
        assertEquals(Tone.Playful, ReminderStore(context, PersonalSpace.Local).settings().tone)

        // Switching back to A and B preserves their isolated datasets.
        manager.switchToUser(accountA.userId, notifySystem = false)
        assertEquals(listOf("Objetivo cuenta A"), manager.activeRepository().dao.goals().map { it.title })
        assertEquals("Alice", manager.activeRepository().dao.profile()?.name)
        assertEquals(1, manager.activeRepository().dao.photos().size)
        val photoA = manager.activeRepository().dao.photos().single()
        assertTrue(photoFile(context, photoA.id, accountA).exists())
        assertFalse(photoFile(context, photoA.id, PersonalSpace.Local).exists())
        assertFalse(photoFile(context, photoA.id, accountB).exists())

        manager.switchToUser(accountB.userId, notifySystem = false)
        assertEquals(listOf("Objetivo cuenta B"), manager.activeRepository().dao.goals().map { it.title })
        assertEquals("Bob", manager.activeRepository().dao.profile()?.name)
        assertTrue(manager.activeRepository().dao.photos().isEmpty())
    }

    @Test
    fun consentedMigrationCopiesLocalDataWithoutDeletingLocalSpace() = runBlocking {
        val zone = ZoneId.of("Europe/Madrid")
        val localRepo = manager.repositoryFor(PersonalSpace.Local)
        localRepo.setup(240, zone)
        val localDay = localRepo.read().span!!.key
        localRepo.add(localDay, "Correr al amanecer", false)
        localRepo.addPeriod("Semana", "Leer", "páginas", 50)
        localRepo.saveProfile("Oscar", "Siempre adelante", AvatarPreset.Masculine.style())
        val img = createTempJpeg("local.jpg")
        Archive(context, localRepo, PersonalSpace.Local).attach(Uri.fromFile(img), localDay, null, "Foto local")
        val localPhoto = localRepo.dao.photos().single()

        val offer = manager.shouldOfferLocalMigration(accountA)
        assertNotNull(offer)
        assertTrue(offer!!.hasData)
        assertEquals(1, offer.goals)
        assertEquals(1, offer.periods)
        assertEquals(1, offer.photos)

        val copied = manager.copyLocalToAccount(accountA)
        assertEquals(1, copied.goals)
        assertEquals(1, copied.periods)
        assertEquals(1, copied.photos)

        // Account A now has an independent copy of everything.
        val repoA = manager.repositoryFor(accountA)
        assertEquals(listOf("Correr al amanecer"), repoA.dao.goals().map { it.title })
        assertEquals(1, repoA.dao.periods().size)
        assertEquals("Oscar", repoA.dao.profile()?.name)
        assertEquals(1, repoA.dao.photos().size)
        assertTrue(photoFile(context, localPhoto.id, accountA).exists())

        // Local space remains 100% intact.
        assertEquals(listOf("Correr al amanecer"), localRepo.dao.goals().map { it.title })
        assertTrue(photoFile(context, localPhoto.id, PersonalSpace.Local).exists())

        // Prompt is not offered again and non-empty account cannot be overwritten.
        assertNull(manager.shouldOfferLocalMigration(accountA))
        try {
            manager.copyLocalToAccount(accountA)
            fail("Expected copyLocalToAccount to reject non-empty account")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun zipBackupAndRestoreAreScopedToActiveAccount() = runBlocking {
        val zone = ZoneId.of("Europe/Madrid")
        val repoA = manager.repositoryFor(accountA)
        repoA.setup(240, zone)
        val dayA = repoA.read().span!!.key
        repoA.add(dayA, "Meta exclusiva A", false)
        val img = createTempJpeg("zip-a.jpg")
        Archive(context, repoA, accountA).attach(Uri.fromFile(img), dayA, null, "Foto A")

        val zipFile = File(context.cacheDir, "account-a-backup.zip")
        Archive(context, repoA, accountA).export(Uri.fromFile(zipFile))

        val repoB = manager.repositoryFor(accountB)
        Archive(context, repoB, accountB).restore(Uri.fromFile(zipFile))

        assertEquals(listOf("Meta exclusiva A"), repoB.dao.goals().map { it.title })
        val restoredPhoto = repoB.dao.photos().single()
        assertTrue(photoFile(context, restoredPhoto.id, accountB).exists())
        // Local space remains completely untouched.
        assertTrue(manager.repositoryFor(PersonalSpace.Local).dao.goals().isEmpty())
    }

    @Test
    fun importedZipPreservesBothSpaces() = runBlocking {
        val owner = PersonalSpace.Local
        val repo = manager.repositoryFor(owner)
        repo.setup(240, ZoneId.of("Europe/Madrid"))
        val day = repo.read().span!!.key
        repo.add(day, "History from QA", false)
        Archive(context, repo, owner).attach(Uri.fromFile(createTempJpeg("transfer.jpg")), day, null, "QA memory")
        val backup = File(context.cacheDir, "transition.zip")
        Archive(context, repo, owner).export(Uri.fromFile(backup), forTransition = true)
        repo.add(day, "Existing destination data", false)

        val archives = ImportedArchives(context)
        val preview = archives.prepare(Uri.fromFile(backup), owner)
        assertTrue(archives.list(owner).isEmpty())
        assertEquals(listOf("History from QA"), preview.content.goals.map { it.title })
        archives.discard(preview)
        assertFalse(preview.staging.exists())

        val next = archives.prepare(Uri.fromFile(backup), owner)
        archives.confirm(next)
        assertEquals(listOf(next.digest), archives.list(owner))
        val restored = archives.open(owner, next.digest)
        assertEquals("QA memory", restored.photos.single().note)
        assertTrue(archives.photo(owner, next.digest, restored.photos.single().id)!!.isFile)
        assertEquals(setOf("History from QA", "Existing destination data"), repo.dao.goals().map { it.title }.toSet())
        assertTrue(runCatching { archives.prepare(Uri.fromFile(backup), owner) }.isFailure)
        assertTrue(runCatching { archives.open(accountA, next.digest) }.isFailure)
        assertTrue(runCatching { Archive(context, manager.repositoryFor(accountA), accountA)
            .restore(Uri.fromFile(backup)) }.isFailure)
        assertTrue(manager.repositoryFor(accountA).dao.goals().isEmpty())
    }

    @Test
    fun accountCopyRollsBackWhenAPeriodMemoryIsMissing() = runBlocking {
        val source = manager.repositoryFor(PersonalSpace.Local)
        source.setup(240, ZoneId.of("Europe/Madrid"))
        source.addPeriod("Semana", "Meta con recuerdo", "sesiones", 3)
        val period = source.dao.periods().single()
        Archive(context, source, PersonalSpace.Local).attachPeriod(
            Uri.fromFile(createTempJpeg("period-source.jpg")), period.id, "Nota del recuerdo")
        val photo = source.dao.photos().single()
        val original = photoFile(context, photo.id)
        val jpeg = original.readBytes()
        assertTrue(original.delete())
        assertTrue(runCatching { manager.copyLocalToAccount(accountA) }.isFailure)
        val target = manager.repositoryFor(accountA)
        assertTrue(target.dao.periods().isEmpty())
        assertTrue(target.dao.photos().isEmpty())
        assertEquals(photo, source.dao.photos().single())

        original.writeBytes(jpeg)
        manager.copyLocalToAccount(accountA)
        assertEquals(listOf(period), target.dao.periods())
        assertEquals(listOf(photo), target.dao.photos())
        assertArrayEquals(jpeg, photoFile(context, photo.id, accountA).readBytes())
        assertTrue(original.isFile)
    }

    @Test
    fun orphanCleanupRespectsEachSpaceIndependentlyAndRejectsInvalidIds() = runBlocking {
        assertEquals(PersonalSpace.Local, PersonalSpace.fromUserId(null))
        assertEquals(PersonalSpace.Local, PersonalSpace.fromUserId("../escape"))
        assertEquals(PersonalSpace.Local, PersonalSpace.fromUserId("not-a-uuid"))

        val zone = ZoneId.of("Europe/Madrid")
        val repoA = manager.repositoryFor(accountA)
        repoA.setup(240, zone)
        val dayA = repoA.read().span!!.key
        val img = createTempJpeg("live.jpg")
        Archive(context, repoA, accountA).attach(Uri.fromFile(img), dayA, null, "Viva")
        val livePhoto = repoA.dao.photos().single()

        val orphan = File(accountA.photosDir(context), "33333333-3333-4333-8333-333333333333.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(1_000L)
        }
        manager.cleanupOrphanPhotos(System.currentTimeMillis() + 10_000L)
        assertFalse(orphan.exists())
        assertTrue(photoFile(context, livePhoto.id, accountA).exists())
    }
}
