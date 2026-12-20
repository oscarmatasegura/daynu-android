package app.daynu.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import app.daynu.data.*
import app.daynu.reminders.ReminderSettings
import app.daynu.reminders.ReminderStore
import app.daynu.reminders.Tone
import app.daynu.social.SocialError
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudSyncEngineTest {

    private lateinit var context: Context
    private val openDbs = mutableListOf<DayDatabase>()
    private val fixedClock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneId.of("UTC"))

    private fun newRepo(): Repository {
        val db = Room.inMemoryDatabaseBuilder(context, DayDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        openDbs += db
        return Repository(db, fixedClock)
    }

    private class FakeCloudSyncTransport : CloudSyncTransport {
        private var seq = 0L
        private val recordsByUser = mutableMapOf<String, MutableMap<String, SyncRecord>>()
        private val photosByUser = mutableMapOf<String, MutableMap<String, ByteArray>>()
        var failWith: SocialError? = null

        override suspend fun pull(owner: String, afterSeq: Long, limit: Int): CloudPullPage {
            failWith?.let { throw it }
            val list = recordsByUser[owner].orEmpty().values
                .filter { it.serverSeq > afterSeq }
                .sortedBy { it.serverSeq }
                .take(limit)
            val maxSeq = list.maxOfOrNull { it.serverSeq } ?: afterSeq
            val used = photosByUser[owner].orEmpty().values.sumOf { it.size.toLong() }
            return CloudPullPage(maxSeq, hasMore = false, records = list, quotaUsedBytes = used, quotaLimitBytes = 262_144_000L)
        }

        override suspend fun push(owner: String, mutations: List<SyncRecord>): CloudPushResult {
            failWith?.let { throw it }
            val store = recordsByUser.getOrPut(owner) { linkedMapOf() }
            var applied = 0
            var skipped = 0
            for (m in mutations) {
                val existing = store[m.compositeKey]
                if (existing == null || m.clientUpdatedAt >= existing.clientUpdatedAt) {
                    seq++
                    store[m.compositeKey] = m.copy(serverSeq = seq)
                    applied++
                } else {
                    skipped++
                }
            }
            return CloudPushResult(applied, skipped, seq)
        }

        override suspend fun uploadPhoto(owner: String, photoId: String, bytes: ByteArray, sha256: String): PhotoQuotaInfo {
            failWith?.let { throw it }
            val store = photosByUser.getOrPut(owner) { linkedMapOf() }
            store[photoId] = bytes.copyOf()
            val used = store.values.sumOf { it.size.toLong() }
            return PhotoQuotaInfo(used, 262_144_000L)
        }

        override suspend fun downloadPhoto(owner: String, photoId: String): ByteArray? {
            failWith?.let { throw it }
            return photosByUser[owner]?.get(photoId)?.copyOf()
        }

        override suspend fun deletePhoto(owner: String, photoId: String) {
            failWith?.let { throw it }
            photosByUser[owner]?.remove(photoId)
        }

        fun photoCount(owner: String): Int = photosByUser[owner]?.size ?: 0
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @After
    fun tearDown() {
        openDbs.forEach { it.close() }
        openDbs.clear()
    }

    @Test
    fun upgradeFromExistingLocalDataAndRecoverOnSecondDeviceWithoutLossOrDuplicates() = runBlocking {
        val transport = FakeCloudSyncTransport()
        val accountA = PersonalSpace.Account("33333333-3333-4333-8333-333333333333")
        val repoDeviceA = newRepo()
        val repoDeviceB = newRepo()
        var clockMs = 1_700_000_000_000L

        // Populate Device A with existing v0.12.4-like personal data
        repoDeviceA.setup(4 * 60, ZoneId.of("UTC"))
        val modelA = repoDeviceA.read()
        val todayKey = modelA.span!!.key
        repoDeviceA.add(todayKey, "Correr 5 km", done = true)
        repoDeviceA.addPeriod("Semana", "Leer", "páginas", 50)
        repoDeviceA.saveProfile("Óscar", "Every day, something nu.", AvatarStyle())
        val goalId = repoDeviceA.dao.goals().first().id
        val photoId = UUID.randomUUID().toString()
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 5, 0xFF.toByte(), 0xD9.toByte())
        photoFile(context, photoId, accountA).writeBytes(fakeJpeg)
        repoDeviceA.addPhoto(Photo(id = photoId, day = null, goal = goalId, savedAt = fixedClock.millis(), note = "Meta lograda"), todayKey)
        ReminderStore(context, accountA).writeSynced(ReminderSettings(enabled = true, hours = 3, tone = Tone.Playful, titles = true))

        // First sync on Device A -> pushes everything
        val firstSync = CloudSyncEngine.sync(context, accountA, repoDeviceA, transport, nowMs = { clockMs })
        assertTrue(firstSync is SyncOutcome.Success)
        firstSync as SyncOutcome.Success
        assertTrue(firstSync.pushed >= 6)
        assertEquals(1, firstSync.photosUploaded)
        assertEquals(1, transport.photoCount(accountA.userId))

        // Immediate second sync on Device A with no changes -> incremental 0 mutations, 0 photo uploads
        clockMs += 5_000L
        val secondSync = CloudSyncEngine.sync(context, accountA, repoDeviceA, transport, nowMs = { clockMs })
        assertEquals(SyncOutcome.Success(pushed = 0, pulled = 0, photosUploaded = 0, photosDownloaded = 0), secondSync)

        // Simulate Device B (fresh manifest & empty photo file) signing into the same account
        CloudSyncStore(context, accountA).writeManifest(CloudSyncManifest())
        photoFile(context, photoId, accountA).delete()
        assertFalse(photoFile(context, photoId, accountA).exists())

        clockMs += 5_000L
        val deviceBRecover = CloudSyncEngine.sync(context, accountA, repoDeviceB, transport, nowMs = { clockMs })
        assertTrue(deviceBRecover is SyncOutcome.Success)
        deviceBRecover as SyncOutcome.Success
        assertTrue(deviceBRecover.pulled >= 6)
        assertEquals(1, deviceBRecover.photosDownloaded)

        // Verify Device B recovered all data & photo bytes intact
        assertEquals(1, repoDeviceB.dao.goals().size)
        assertEquals("Correr 5 km", repoDeviceB.dao.goals().first().title)
        assertEquals(DONE, repoDeviceB.dao.goals().first().status)
        assertEquals(1, repoDeviceB.dao.periods().size)
        assertEquals("Leer", repoDeviceB.dao.periods().first().title)
        assertEquals("Óscar", repoDeviceB.dao.profile()?.name)
        assertEquals(1, repoDeviceB.dao.photos().size)
        assertArrayEquals(fakeJpeg, photoFile(context, photoId, accountA).readBytes())
    }

    @Test
    fun resolvesConflictsPreservesMonotonicProgressAndIsolatesAccounts() = runBlocking {
        val transport = FakeCloudSyncTransport()
        val accountA = PersonalSpace.Account("44444444-4444-4444-8444-444444444444")
        val accountB = PersonalSpace.Account("55555555-5555-4555-8555-555555555555")
        val repoA = newRepo()
        val repoB = newRepo()

        // Account A pushes a goal
        repoA.setup(4 * 60, ZoneId.of("UTC"))
        val dayKey = repoA.read().span!!.key
        repoA.add(dayKey, "Privado de A", done = false)
        assertTrue(CloudSyncEngine.sync(context, accountA, repoA, transport, nowMs = { 1000L }) is SyncOutcome.Success)

        // Account B syncs -> must see 0 records from Account A
        repoB.setup(4 * 60, ZoneId.of("UTC"))
        val syncB = CloudSyncEngine.sync(context, accountB, repoB, transport, nowMs = { 2000L })
        assertTrue(syncB is SyncOutcome.Success)
        assertEquals(0, (syncB as SyncOutcome.Success).pulled)
        assertTrue(repoB.dao.goals().isEmpty())

        // Conflict resolution unit checks
        val prefMerged = CloudSyncConflict.mergePreferences(
            local = Preferences(latestDay = "2026-12-05", haptics = true),
            remote = Preferences(latestDay = "2026-12-02", haptics = false),
            localTs = 100L,
            remoteTs = 200L
        )
        assertEquals("2026-12-05", prefMerged.latestDay) // Never regresses latestDay
        assertFalse(prefMerged.haptics) // Newer timestamp wins for haptics

        val goalMerged = CloudSyncConflict.mergeGoal(
            local = Goal(id = "g1", day = dayKey, title = "Walk", status = DONE, created = 10L, finished = 20L, revision = 1L),
            remote = Goal(id = "g1", day = dayKey, title = "Walk", status = PENDING, created = 10L, finished = null, revision = 1L),
            localTs = 100L,
            remoteTs = 200L
        )
        assertEquals(DONE, goalMerged.status) // DONE beats PENDING on same revision
    }

    @Test
    fun offlineFailurePreservesLocalDataAndReturnsRetryable() = runBlocking {
        val transport = FakeCloudSyncTransport().apply {
            failWith = SocialError(0, "Offline")
        }
        val account = PersonalSpace.Account("66666666-6666-4666-8666-666666666666")
        val repo = newRepo()
        repo.setup(4 * 60, ZoneId.of("UTC"))
        repo.add(repo.read().span!!.key, "Meta offline", done = false)

        val outcome = CloudSyncEngine.sync(context, account, repo, transport, nowMs = { 3000L })
        assertTrue(outcome is SyncOutcome.Retryable)
        assertEquals(CloudSyncPhase.OFFLINE, CloudSyncStore(context, account).statusFlow().value.phase)
        assertEquals(1, repo.dao.goals().size)
        assertEquals("Meta offline", repo.dao.goals().first().title)
    }
}
