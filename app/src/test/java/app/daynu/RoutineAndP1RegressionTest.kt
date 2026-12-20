package app.daynu

import android.app.Application
import android.net.Uri
import androidx.room.Room
import app.daynu.data.*
import app.daynu.social.SocialError
import app.daynu.sync.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoutineAndP1RegressionTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val openDbs = mutableListOf<DayDatabase>()
    private val zone = ZoneId.of("Europe/Madrid")
    private var time = Instant.parse("2026-11-20T12:00:00Z") // Friday
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?) = this
        override fun instant() = time
    }

    private fun newRepo(): Repository {
        val db = Room.inMemoryDatabaseBuilder(ctx, DayDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        openDbs += db
        return Repository(db, clock)
    }

    private lateinit var repo: Repository

    @Before
    fun setUp() {
        repo = newRepo()
        runBlocking { repo.setup(240, zone) } // 04:00 AM cut-off
    }

    @After
    fun tearDown() {
        openDbs.forEach { it.close() }
        openDbs.clear()
    }

    @Test
    fun routinesRespectWeekdayAndCustomCutoffWithoutRetroactiveBacklog() = runBlocking {
        repo.addRoutine("Estudiar japonés", daysMask = 31) // Mon-Fri
        time = time.plusSeconds(1)
        repo.addRoutine("Leer 20 páginas", daysMask = 127) // Every day

        // Friday 2026-11-20 -> both due
        assertEquals(listOf("Estudiar japonés", "Leer 20 páginas"), repo.read().dueRoutines("2026-11-20").map { it.title })

        // Saturday 02:30 local (01:30Z in CET) is STILL logical Friday 2026-11-20 because cut-off is 04:00
        time = Instant.parse("2026-11-21T01:30:00Z")
        val lateFriday = repo.read()
        assertEquals("2026-11-20", lateFriday.span?.key)
        assertEquals(2, lateFriday.dueRoutines(lateFriday.span!!.key).size)

        // Saturday 05:00 local (04:00Z) -> logical Saturday 2026-11-21: only daily routine is due
        time = Instant.parse("2026-11-21T04:00:00Z")
        val saturday = repo.read()
        assertEquals("2026-11-21", saturday.span?.key)
        assertEquals(listOf("Leer 20 páginas"), saturday.dueRoutines("2026-11-21").map { it.title })

        // Jump 5 days ahead without opening app: ZERO retroactive goals or backlog created
        time = Instant.parse("2026-11-26T10:00:00Z") // Thursday
        val afterGap = repo.read()
        assertEquals("2026-11-26", afterGap.span?.key)
        assertTrue(afterGap.goals.isEmpty())
        assertEquals(2, afterGap.dueRoutines("2026-11-26").size)
    }

    @Test
    fun skippingRoutineLeavesZeroPenaltyAndReturnsNextEligibleDay() = runBlocking {
        val routine = repo.addRoutine("Salir a caminar", daysMask = 127)
        val day1 = "2026-11-20"
        assertEquals(1, repo.read().dueRoutines(day1).size)

        repo.skipRoutineForDay(routine.id, day1)
        val afterSkip = repo.read()
        assertTrue(afterSkip.dueRoutines(day1).isEmpty())
        assertEquals(Progress(0, 0, 0, 0), afterSkip.score(day1))
        assertTrue(afterSkip.goals(day1).isEmpty())

        // Next logical day: routine returns cleanly
        time = Instant.parse("2026-11-21T10:00:00Z")
        val day2 = repo.read()
        assertEquals("2026-11-21", day2.span?.key)
        assertEquals(listOf("Salir a caminar"), day2.dueRoutines("2026-11-21").map { it.title })
    }

    @Test
    fun documentedStreakRequiresPhotoAndNeverCountsNotesAlone() = runBlocking {
        val routine = repo.addRoutine("Correr 5 km", daysMask = 127)
        val day = "2026-11-20"

        // Materialize routine as DONE -> no longer in dueRoutines, goal is DONE
        repo.acceptRoutineForDay(routine, day, doneNow = true)
        val afterAccept = repo.read()
        assertTrue(afterAccept.dueRoutines(day).isEmpty())
        val goal = afterAccept.goals(day).single()
        assertEquals(DONE, goal.status)

        // Adding a text phrase/note alone MUST NOT maintain or increment the documented streak!
        repo.note(day, "Gran carrera hoy.", history = false)
        val withNoteOnly = repo.read()
        assertEquals(0, withNoteOnly.streak.days)
        assertFalse(withNoteOnly.streak.todayDocumented)

        // Attaching a photo within the logical day seals the documented streak
        repo.addPhoto(Photo(id = UUID.randomUUID().toString(), day = null, goal = goal.id, savedAt = time.toEpochMilli(), note = "Foto"), day)
        val withPhoto = repo.read()
        assertEquals(1, withPhoto.streak.days)
        assertTrue(withPhoto.streak.todayDocumented)
    }

    @Test
    fun zipBackupV8RoundtripAndV7BackwardCompatibility() = runBlocking {
        val routine = repo.addRoutine("Meditar 10 min", daysMask = 127)
        repo.skipRoutineForDay(routine.id, "2026-11-20")
        repo.add("2026-11-20", "Leer", done = true)

        val zipFile = File(ctx.cacheDir, "test-v8-${UUID.randomUUID()}.zip")
        try {
            Archive(ctx, repo).export(Uri.fromFile(zipFile))
            val targetRepo = newRepo()
            targetRepo.setup(240, zone)
            Archive(ctx, targetRepo).restore(Uri.fromFile(zipFile))
            val restored = targetRepo.read()
            assertEquals(1, restored.routines.size)
            assertEquals("Meditar 10 min", restored.routines.single().title)
            assertEquals(1, restored.routineSkips.size)
            assertEquals("2026-11-20", restored.routineSkips.single().day)
            assertEquals(1, restored.goals.size)
        } finally {
            zipFile.delete()
        }

        // Verify legacy v7 ZIP (without Routine / RoutineSkip keys) still restores cleanly on Room v8
        val legacyZip = File(ctx.cacheDir, "test-v7-${UUID.randomUUID()}.zip")
        try {
            val day = repo.read().day("2026-11-20")!!
            val manifest = JSONObject()
                .put("version", 7)
                .put("reminders", JSONObject().put("enabled", false).put("newDay", true).put("pending", true).put("hours", 2).put("quietStart", 1380).put("quietEnd", 480).put("tone", "Kind").put("titles", false).put("sharedGoalStart", true))
                .put("CutRule", JSONArray().put(JSONArray().put(Long.MIN_VALUE).put(240).put("Europe/Madrid")))
                .put("Preferences", JSONArray().put(JSONArray().put(1).put("2026-11-20").put(0).put(1).put(1)))
                .put("Day", JSONArray().put(JSONArray().put(day.date).put(day.start).put(day.end).put(0).put(0).put(0).put("")))
                .put("Goal", JSONArray())
                .put("PeriodGoal", JSONArray())
                .put("Photo", JSONArray())
                .put("PersonalProfile", JSONArray())
                .put("MonthCover", JSONArray())
                .put("Highlight", JSONArray())
            ZipOutputStream(legacyZip.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("daynu.json"))
                z.write(manifest.toString().toByteArray())
                z.closeEntry()
            }
            val emptyRepo = newRepo()
            emptyRepo.setup(240, zone)
            Archive(ctx, emptyRepo).restore(Uri.fromFile(legacyZip))
            val restoredV7 = emptyRepo.read()
            assertEquals(1, restoredV7.days.size)
            assertTrue(restoredV7.routines.isEmpty())
            assertTrue(restoredV7.routineSkips.isEmpty())
        } finally {
            legacyZip.delete()
        }
    }

    @Test
    fun cloudSyncRoutinesAndGracefulFallbackBeforeRemoteMigration() = runBlocking {
        val userId = UUID.randomUUID().toString()
        val account = PersonalSpace.Account(userId)
        val routine = repo.addRoutine("Estirar", daysMask = 31)
        repo.skipRoutineForDay(routine.id, "2026-11-20")
        repo.add("2026-11-20", "Objetivo normal", done = false)

        // 1. Pre-migration remote backend rejects 'routine' with HTTP 400 -> non-routine records still sync cleanly!
        val legacyTransport = object : CloudSyncTransport {
            val pushedTypes = mutableListOf<String>()
            override suspend fun pull(owner: String, afterSeq: Long, limit: Int) =
                CloudPullPage(afterSeq, false, emptyList(), 0L, 262_144_000L)
            override suspend fun push(owner: String, mutations: List<SyncRecord>): CloudPushResult {
                if (mutations.any { it.entityType == SyncEntityType.ROUTINE || it.entityType == SyncEntityType.ROUTINE_SKIP }) {
                    throw SocialError(400, "check constraint records_entity_type_check")
                }
                pushedTypes += mutations.map { it.entityType }
                return CloudPushResult(mutations.size, 0, mutations.size.toLong())
            }
            override suspend fun uploadPhoto(owner: String, photoId: String, bytes: ByteArray, sha256: String) =
                PhotoQuotaInfo(0L, 262_144_000L)
            override suspend fun downloadPhoto(owner: String, photoId: String): ByteArray? = null
            override suspend fun deletePhoto(owner: String, photoId: String) {}
        }

        val fallbackOutcome = CloudSyncEngine.sync(ctx, account, repo, legacyTransport, nowMs = { 1_000L }, force = true)
        assertTrue("Expected Success with fallback, got $fallbackOutcome", fallbackOutcome is SyncOutcome.Success)
        assertTrue(SyncEntityType.GOAL in legacyTransport.pushedTypes)
        assertFalse(SyncEntityType.ROUTINE in legacyTransport.pushedTypes)

        // 2. Once remote migration is applied, routines & skips push and pull cleanly onto a second device!
        val store = linkedMapOf<String, SyncRecord>()
        var seq = 0L
        val migratedTransport = object : CloudSyncTransport {
            override suspend fun pull(owner: String, afterSeq: Long, limit: Int) =
                CloudPullPage(seq, false, store.values.filter { it.serverSeq > afterSeq }, 0L, 262_144_000L)
            override suspend fun push(owner: String, mutations: List<SyncRecord>): CloudPushResult {
                mutations.forEach { m ->
                    seq++
                    store[m.compositeKey] = m.copy(serverSeq = seq)
                }
                return CloudPushResult(mutations.size, 0, seq)
            }
            override suspend fun uploadPhoto(owner: String, photoId: String, bytes: ByteArray, sha256: String) =
                PhotoQuotaInfo(0L, 262_144_000L)
            override suspend fun downloadPhoto(owner: String, photoId: String): ByteArray? = null
            override suspend fun deletePhoto(owner: String, photoId: String) {}
        }

        val pushOutcome = CloudSyncEngine.sync(ctx, account, repo, migratedTransport, nowMs = { 2_000L }, force = true)
        assertTrue(pushOutcome is SyncOutcome.Success)
        assertTrue(store.values.any { it.entityType == SyncEntityType.ROUTINE })
        assertTrue(store.values.any { it.entityType == SyncEntityType.ROUTINE_SKIP })

        val device2 = newRepo()
        val device2Account = PersonalSpace.Account(UUID.randomUUID().toString())
        val pullOutcome = CloudSyncEngine.sync(ctx, device2Account, device2, migratedTransport, nowMs = { 3_000L }, force = true)
        assertTrue(pullOutcome is SyncOutcome.Success)
        val pulled = device2.read()
        assertEquals(1, pulled.routines.size)
        assertEquals("Estirar", pulled.routines.single().title)
        assertEquals(1, pulled.routineSkips.size)
    }
}
