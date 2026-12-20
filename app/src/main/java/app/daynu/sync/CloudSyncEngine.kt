package app.daynu.sync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import app.daynu.AppLanguage
import app.daynu.R
import app.daynu.data.*
import app.daynu.reminders.ReminderStore
import app.daynu.social.SocialClient
import app.daynu.social.SocialError
import app.daynu.social.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

internal data class CloudPullPage(
    val serverSeq: Long,
    val hasMore: Boolean,
    val records: List<SyncRecord>,
    val quotaUsedBytes: Long,
    val quotaLimitBytes: Long
)

internal data class CloudPushResult(
    val applied: Int,
    val skipped: Int,
    val serverSeq: Long
)

internal data class PhotoQuotaInfo(
    val quotaUsedBytes: Long,
    val quotaLimitBytes: Long
)

internal interface CloudSyncTransport {
    suspend fun pull(owner: String, afterSeq: Long, limit: Int = 500): CloudPullPage
    suspend fun push(owner: String, mutations: List<SyncRecord>): CloudPushResult
    suspend fun uploadPhoto(owner: String, photoId: String, bytes: ByteArray, sha256: String): PhotoQuotaInfo
    suspend fun downloadPhoto(owner: String, photoId: String): ByteArray?
    suspend fun deletePhoto(owner: String, photoId: String)
}

internal class SupabaseCloudSyncTransport(
    private val client: SocialClient
) : CloudSyncTransport {

    override suspend fun pull(owner: String, afterSeq: Long, limit: Int): CloudPullPage {
        val raw = client.rpc(owner, "sync_pull", json("p_after_seq" to afterSeq, "p_limit" to limit)) as JSONObject
        val arr = raw.optJSONArray("records") ?: JSONArray()
        val records = List(arr.length()) { SyncRecord.fromRemoteJson(arr.getJSONObject(it)) }
        return CloudPullPage(
            serverSeq = raw.optLong("server_seq", afterSeq),
            hasMore = raw.optBoolean("has_more", false),
            records = records,
            quotaUsedBytes = raw.optLong("quota_used_bytes", 0L),
            quotaLimitBytes = raw.optLong("quota_limit_bytes", 262_144_000L)
        )
    }

    override suspend fun push(owner: String, mutations: List<SyncRecord>): CloudPushResult {
        val arr = JSONArray()
        mutations.forEach { arr.put(it.toMutationJson()) }
        val raw = client.rpc(owner, "sync_push", json("p_mutations" to arr)) as JSONObject
        return CloudPushResult(
            applied = raw.optInt("applied", 0),
            skipped = raw.optInt("skipped", 0),
            serverSeq = raw.optLong("server_seq", 0L)
        )
    }

    override suspend fun uploadPhoto(owner: String, photoId: String, bytes: ByteArray, sha256: String): PhotoQuotaInfo {
        client.uploadPersonalPhoto(owner, photoId, bytes)
        val raw = client.rpc(
            owner,
            "sync_register_photo",
            json("p_photo_id" to photoId, "p_size_bytes" to bytes.size, "p_sha256" to sha256)
        ) as JSONObject
        return PhotoQuotaInfo(
            quotaUsedBytes = raw.optLong("quota_used_bytes", 0L),
            quotaLimitBytes = raw.optLong("quota_limit_bytes", 262_144_000L)
        )
    }

    override suspend fun downloadPhoto(owner: String, photoId: String): ByteArray? = try {
        client.downloadPersonalPhoto(owner, photoId)
    } catch (error: SocialError) {
        if (error.status == 404) null else throw error
    }

    override suspend fun deletePhoto(owner: String, photoId: String) {
        client.deletePersonalPhoto(owner, photoId)
        client.rpc(owner, "sync_delete_photo", json("p_photo_id" to photoId))
    }
}

internal sealed class SyncOutcome {
    data class Success(val pushed: Int, val pulled: Int, val photosUploaded: Int, val photosDownloaded: Int) : SyncOutcome()
    data object Skipped : SyncOutcome()
    data class Retryable(val reason: String) : SyncOutcome()
    data class Failed(val reason: String) : SyncOutcome()
}

internal object CloudSyncEngine {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private const val PUSH_BATCH_SIZE = 150
    private const val CLOUD_PHOTO_OPTIMIZE_THRESHOLD = 512 * 1024
    private const val CLOUD_PHOTO_MAX_DIM = 1600
    private const val CLOUD_PHOTO_MAX_BYTES = 2 * 1024 * 1024

    private fun lockFor(userId: String): Mutex = locks.computeIfAbsent(userId) { Mutex() }

    internal fun preparePhotoForCloudUpload(file: File): ByteArray? {
        if (!file.isFile || file.length() <= 0L) return null
        val raw = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (raw.size <= CLOUD_PHOTO_OPTIMIZE_THRESHOLD) return raw
        val optimized = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) > CLOUD_PHOTO_MAX_DIM * sample) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@runCatching null
            try {
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray()
            } finally {
                bmp.recycle()
            }
        }.getOrNull()
        val chosen = if (optimized != null && optimized.isNotEmpty() && optimized.size < raw.size) optimized else raw
        return chosen.takeIf { it.size <= CLOUD_PHOTO_MAX_BYTES }
    }

    suspend fun sync(
        context: Context,
        account: PersonalSpace.Account,
        repo: Repository,
        transport: CloudSyncTransport,
        nowMs: () -> Long = { System.currentTimeMillis() },
        force: Boolean = false
    ): SyncOutcome = lockFor(account.userId).withLock {
        withContext(Dispatchers.IO) {
            val store = CloudSyncStore(context, account)
            if (!force && !store.isEnabled()) {
                store.publishStatus(store.currentStatus().copy(phase = CloudSyncPhase.DISABLED, enabled = false))
                return@withContext SyncOutcome.Skipped
            }

            val manifest = store.readManifest()
            store.publishStatus(
                CloudSyncStatus(
                    phase = CloudSyncPhase.SYNCING,
                    enabled = store.isEnabled(),
                    lastSyncedAt = manifest.lastSyncedAt,
                    lastError = null,
                    quotaUsedBytes = manifest.quotaUsedBytes,
                    quotaLimitBytes = manifest.quotaLimitBytes
                )
            )

            try {
                val ts = nowMs()
                // 1. Pull all remote changes since manifest.cursor
                var cursor = manifest.cursor
                var quotaUsed = manifest.quotaUsedBytes
                var quotaLimit = manifest.quotaLimitBytes
                val remoteByKey = linkedMapOf<String, SyncRecord>()
                do {
                    val page = transport.pull(account.userId, cursor)
                    page.records.forEach { rec -> remoteByKey[rec.compositeKey] = rec }
                    cursor = maxOf(cursor, page.serverSeq)
                    quotaUsed = page.quotaUsedBytes
                    quotaLimit = page.quotaLimitBytes
                } while (page.hasMore)

                // 2. Capture local snapshot & identify local dirty / deleted keys before merge
                val reminderStore = ReminderStore(context, account)
                val beforeLocal = readLocalSnapshot(repo, reminderStore)
                val prevSynced = manifest.syncedRecords
                val isInitial = manifest.isInitialSync

                val locallyDirty = mutableSetOf<String>()
                beforeLocal.forEach { (key, pair) ->
                    val prev = prevSynced[key]
                    if (prev == null || prev.deleted || prev.hash != pair.second) {
                        locallyDirty += key
                    }
                }
                val locallyDeleted = mutableSetOf<String>()
                if (!isInitial) {
                    prevSynced.forEach { (key, meta) ->
                        if (!meta.deleted && key !in beforeLocal) {
                            locallyDeleted += key
                        }
                    }
                }

                // 3. Apply remote changes with conflict resolution in FK-safe transaction
                if (remoteByKey.isNotEmpty()) {
                    applyRemoteChanges(
                        repo = repo,
                        reminderStore = reminderStore,
                        remoteByKey = remoteByKey,
                        locallyDirty = locallyDirty,
                        locallyDeleted = locallyDeleted,
                        prevSynced = prevSynced,
                        localTs = ts,
                        isInitialMerge = isInitial
                    )
                }

                // 4. Re-read post-merge local snapshot & compute incremental outgoing mutations
                val afterLocal = readLocalSnapshot(repo, reminderStore)
                val mutations = mutableListOf<SyncRecord>()
                val nextSynced = prevSynced.toMutableMap()

                // Record remote deletions that won
                remoteByKey.values.filter { it.deleted }.forEach { rec ->
                    if (rec.compositeKey !in afterLocal) {
                        nextSynced[rec.compositeKey] = SyncedRecordMeta(rec.payloadHash, rec.clientUpdatedAt, deleted = true)
                    }
                }

                // Upserts for records that are new, modified, or merged differently from remote
                afterLocal.forEach { (compositeKey, pair) ->
                    val (payload, hash) = pair
                    val remote = remoteByKey[compositeKey]
                    val prev = prevSynced[compositeKey]
                    val matchesRemote = remote != null && !remote.deleted && remote.payloadHash == hash
                    val unchangedSinceLastSync = prev != null && !prev.deleted && prev.hash == hash && remote == null
                    if (matchesRemote) {
                        nextSynced[compositeKey] = SyncedRecordMeta(hash, remote!!.clientUpdatedAt, deleted = false)
                    } else if (!unchangedSinceLastSync) {
                        val split = compositeKey.indexOf(':')
                        val type = compositeKey.substring(0, split)
                        val entityKey = compositeKey.substring(split + 1)
                        val pushTs = maxOf(ts, (remote?.clientUpdatedAt ?: 0L) + 1L)
                        mutations += SyncRecord(type, entityKey, payload, hash, deleted = false, clientUpdatedAt = pushTs)
                        nextSynced[compositeKey] = SyncedRecordMeta(hash, pushTs, deleted = false)
                    }
                }

                // Tombstones for records deleted locally (never on initial merge!)
                if (!isInitial) {
                    locallyDeleted.forEach { compositeKey ->
                        if (compositeKey !in afterLocal) {
                            val remote = remoteByKey[compositeKey]
                            val remoteAlreadyDeleted = remote != null && remote.deleted
                            if (!remoteAlreadyDeleted) {
                                val split = compositeKey.indexOf(':')
                                val type = compositeKey.substring(0, split)
                                val entityKey = compositeKey.substring(split + 1)
                                val pushTs = maxOf(ts, (remote?.clientUpdatedAt ?: 0L) + 1L)
                                val emptyHash = sha256Hex("{}")
                                mutations += SyncRecord(type, entityKey, JSONObject(), emptyHash, deleted = true, clientUpdatedAt = pushTs)
                                nextSynced[compositeKey] = SyncedRecordMeta(emptyHash, pushTs, deleted = true)
                            }
                        }
                    }
                }

                // Push mutations in bounded batches.
                // Backward-compatibility safeguard: if a remote backend has not yet applied
                // 20261213190000_cloud_sync_routines.sql, retry non-routine records alone so
                // existing user data syncs cleanly and leave routine records pending for next sync.
                val routineTypes = setOf(SyncEntityType.ROUTINE, SyncEntityType.ROUTINE_SKIP)
                var pushedCount = 0
                mutations.chunked(PUSH_BATCH_SIZE).forEach { batch ->
                    try {
                        val result = transport.push(account.userId, batch)
                        pushedCount += result.applied
                        cursor = maxOf(cursor, result.serverSeq)
                    } catch (error: SocialError) {
                        val hasRoutine = batch.any { it.entityType in routineTypes }
                        val looksLikeSchemaConstraint = error.status == 400
                        if (!hasRoutine || !looksLikeSchemaConstraint) throw error
                        batch.filter { it.entityType in routineTypes }.forEach { skipped ->
                            val prevMeta = prevSynced[skipped.compositeKey]
                            if (prevMeta != null) nextSynced[skipped.compositeKey] = prevMeta
                            else nextSynced.remove(skipped.compositeKey)
                        }
                        val fallbackBatch = batch.filterNot { it.entityType in routineTypes }
                        if (fallbackBatch.isNotEmpty()) {
                            val result = transport.push(account.userId, fallbackBatch)
                            pushedCount += result.applied
                            cursor = maxOf(cursor, result.serverSeq)
                        }
                    }
                }

                // 5. Sync private photos (upload new, download missing, clean up deleted)
                val uploadedPhotos = manifest.uploadedPhotos.toMutableSet()
                val livePhotoIds = repo.db.withTransaction { repo.dao.photos().map { it.id }.toSet() }
                var photosUploaded = 0
                var photosDownloaded = 0

                // Upload local photos not yet uploaded
                for (photoId in livePhotoIds) {
                    if (!isValidUuid(photoId)) continue
                    if (photoId !in uploadedPhotos) {
                        val localFile = photoFile(context, photoId, account)
                        if (localFile.isFile && localFile.length() > 0L) {
                            val bytes = preparePhotoForCloudUpload(localFile)
                            if (bytes != null) {
                                val quota = transport.uploadPhoto(account.userId, photoId, bytes, sha256Hex(bytes))
                                quotaUsed = quota.quotaUsedBytes
                                quotaLimit = quota.quotaLimitBytes
                                uploadedPhotos += photoId
                                photosUploaded++
                            }
                        }
                    }
                }

                // Download missing local photos that exist in DB after merge
                for (photoId in livePhotoIds) {
                    if (!isValidUuid(photoId)) continue
                    val localFile = photoFile(context, photoId, account)
                    if (!localFile.isFile || localFile.length() == 0L) {
                        val bytes = transport.downloadPhoto(account.userId, photoId)
                        if (bytes != null && bytes.isNotEmpty()) {
                            val tmp = File(localFile.parentFile, "$photoId.tmp")
                            try {
                                tmp.writeBytes(bytes)
                                Files.move(tmp.toPath(), localFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                uploadedPhotos += photoId
                                photosDownloaded++
                            } finally {
                                tmp.delete()
                            }
                        }
                    }
                }

                // Clean up remote photos that were deleted locally
                val deletedPhotoIds = uploadedPhotos.filterNot { it in livePhotoIds }
                for (photoId in deletedPhotoIds) {
                    val photoKey = "${SyncEntityType.PHOTO}:$photoId"
                    if (nextSynced[photoKey]?.deleted == true) {
                        runCatching { transport.deletePhoto(account.userId, photoId) }
                        uploadedPhotos -= photoId
                    }
                }

                val syncedAt = nowMs()
                val nextManifest = CloudSyncManifest(
                    cursor = cursor,
                    syncedRecords = nextSynced,
                    uploadedPhotos = uploadedPhotos,
                    lastSyncedAt = syncedAt,
                    lastError = null,
                    quotaUsedBytes = quotaUsed,
                    quotaLimitBytes = quotaLimit
                )
                store.writeManifest(nextManifest)
                store.publishStatus(
                    CloudSyncStatus(
                        phase = CloudSyncPhase.SYNCED,
                        enabled = store.isEnabled(),
                        lastSyncedAt = syncedAt,
                        lastError = null,
                        quotaUsedBytes = quotaUsed,
                        quotaLimitBytes = quotaLimit
                    )
                )
                SyncOutcome.Success(pushedCount, remoteByKey.size, photosUploaded, photosDownloaded)
            } catch (error: CancellationException) {
                throw error
            } catch (error: SocialError) {
                val localized = AppLanguage.context(context)
                val isOffline = error.status == 0
                val isTransient = isOffline || error.status >= 500 || error.status == 429
                val message = when {
                    isOffline -> localized.getString(R.string.cloud_sync_error_offline)
                    error.status == 404 -> localized.getString(R.string.cloud_sync_error_unavailable)
                    error.status == 401 || error.status == 403 -> localized.getString(R.string.auth_sign_in_again)
                    else -> error.message ?: localized.getString(R.string.social_unavailable)
                }
                val updated = manifest.copy(lastError = if (isOffline) null else message)
                store.writeManifest(updated)
                store.publishStatus(
                    CloudSyncStatus(
                        phase = if (isOffline) CloudSyncPhase.OFFLINE else CloudSyncPhase.ERROR,
                        enabled = store.isEnabled(),
                        lastSyncedAt = manifest.lastSyncedAt,
                        lastError = message,
                        quotaUsedBytes = manifest.quotaUsedBytes,
                        quotaLimitBytes = manifest.quotaLimitBytes
                    )
                )
                if (isTransient) SyncOutcome.Retryable(message) else SyncOutcome.Failed(message)
            } catch (error: Exception) {
                val message = error.localizedMessage ?: AppLanguage.context(context).getString(R.string.social_unavailable)
                store.writeManifest(manifest.copy(lastError = message))
                store.publishStatus(
                    CloudSyncStatus(
                        phase = CloudSyncPhase.ERROR,
                        enabled = store.isEnabled(),
                        lastSyncedAt = manifest.lastSyncedAt,
                        lastError = message,
                        quotaUsedBytes = manifest.quotaUsedBytes,
                        quotaLimitBytes = manifest.quotaLimitBytes
                    )
                )
                SyncOutcome.Failed(message)
            }
        }
    }

    private suspend fun readLocalSnapshot(
        repo: Repository,
        reminderStore: ReminderStore
    ): Map<String, Pair<JSONObject, String>> {
        val result = linkedMapOf<String, Pair<JSONObject, String>>()
        fun put(type: String, key: String, payload: JSONObject) {
            result["$type:$key"] = payload to canonicalJsonHash(payload)
        }
        repo.db.withTransaction {
            val dao = repo.dao
            dao.rules().forEach { put(SyncEntityType.CUT_RULE, it.fromDay.toString(), it.toSyncJson()) }
            dao.prefs()?.let { put(SyncEntityType.PREFERENCES, "1", it.toSyncJson()) }
            dao.profile()?.let { put(SyncEntityType.PERSONAL_PROFILE, "1", it.toSyncJson()) }
            dao.days().forEach { put(SyncEntityType.DAY, it.date, it.toSyncJson()) }
            dao.periods().forEach { put(SyncEntityType.PERIOD_GOAL, it.id, it.toSyncJson()) }
            dao.goals().forEach { put(SyncEntityType.GOAL, it.id, it.toSyncJson()) }
            dao.covers().forEach { put(SyncEntityType.MONTH_COVER, it.month, it.toSyncJson()) }
            dao.photos().forEach { put(SyncEntityType.PHOTO, it.id, it.toSyncJson()) }
            dao.highlights().forEach { put(SyncEntityType.HIGHLIGHT, "${it.month}:${it.position}", it.toSyncJson()) }
            dao.routines().forEach { put(SyncEntityType.ROUTINE, it.id, it.toSyncJson()) }
            dao.routineSkips().forEach { put(SyncEntityType.ROUTINE_SKIP, "${it.routineId}:${it.day}", it.toSyncJson()) }
        }
        put(SyncEntityType.REMINDER_SETTINGS, "1", reminderStore.settings().toSyncJson())
        return result
    }

    private suspend fun applyRemoteChanges(
        repo: Repository,
        reminderStore: ReminderStore,
        remoteByKey: Map<String, SyncRecord>,
        locallyDirty: Set<String>,
        locallyDeleted: Set<String>,
        prevSynced: Map<String, SyncedRecordMeta>,
        localTs: Long,
        isInitialMerge: Boolean
    ) {
        fun effectiveLocalTs(key: String): Long =
            if (key in locallyDirty || key in locallyDeleted) localTs
            else prevSynced[key]?.updatedAt ?: 0L

        fun shouldApplyDelete(rec: SyncRecord): Boolean {
            if (isInitialMerge && rec.compositeKey !in prevSynced) return false
            return rec.clientUpdatedAt > effectiveLocalTs(rec.compositeKey)
        }

        val upserts = remoteByKey.values.filter { !it.deleted }
        val deletes = remoteByKey.values.filter { it.deleted }

        repo.db.withTransaction {
            val dao = repo.dao

            // 1. CutRules (union by fromDay, never delete historical cut rules)
            val existingRules = dao.rules().associateBy { it.fromDay }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.CUT_RULE }.forEach { rec ->
                val remote = runCatching { cutRuleFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                if (remote.fromDay !in existingRules) {
                    dao.addRule(remote)
                    existingRules[remote.fromDay] = remote
                }
            }

            // 2. Preferences
            upserts.filter { it.entityType == SyncEntityType.PREFERENCES }.forEach { rec ->
                val remote = runCatching { preferencesFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                val local = dao.prefs()
                val merged = if (local == null) remote
                else CloudSyncConflict.mergePreferences(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt)
                dao.put(merged)
            }

            // 3. PersonalProfile
            upserts.filter { it.entityType == SyncEntityType.PERSONAL_PROFILE }.forEach { rec ->
                val remote = runCatching { personalProfileFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                val local = dao.profile()
                val merged = if (local == null) remote
                else CloudSyncConflict.mergeProfile(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt, isInitialMerge)
                dao.put(merged)
            }

            // 4. Days
            val existingDays = dao.days().associateBy { it.date }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.DAY }.forEach { rec ->
                val remote = runCatching { dayFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                val local = existingDays[remote.date]
                val merged = if (local == null) remote
                else CloudSyncConflict.mergeDay(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt)
                dao.put(merged)
                existingDays[merged.date] = merged
            }

            // 5. PeriodGoals
            val existingPeriods = dao.periods().associateBy { it.id }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.PERIOD_GOAL }.forEach { rec ->
                val remote = runCatching { periodGoalFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                val local = existingPeriods[remote.id]
                val merged = if (local == null) remote
                else CloudSyncConflict.mergePeriodGoal(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt, isInitialMerge)
                dao.put(merged)
                existingPeriods[merged.id] = merged
            }

            // 6. Goals (FK -> Day)
            val existingGoals = dao.goals().associateBy { it.id }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.GOAL }.forEach { rec ->
                val remote = runCatching { goalFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                if (remote.day !in existingDays) return@forEach
                val local = existingGoals[remote.id]
                val merged = if (local == null) remote
                else CloudSyncConflict.mergeGoal(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt)
                dao.put(merged)
                existingGoals[merged.id] = merged
            }

            // 7. MonthCovers
            val existingCovers = dao.covers().mapTo(mutableSetOf()) { it.month }
            upserts.filter { it.entityType == SyncEntityType.MONTH_COVER }.forEach { rec ->
                val remote = runCatching { monthCoverFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                if (remote.month !in existingCovers) {
                    dao.add(remote)
                    existingCovers += remote.month
                }
            }

            // 8. Photos (FK -> Day?, Goal?, PeriodGoal?)
            val existingPhotos = dao.photos().associateBy { it.id }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.PHOTO }.forEach { rec ->
                val remote = runCatching { photoFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                if (remote.day != null && remote.day !in existingDays) return@forEach
                if (remote.goal != null && remote.goal !in existingGoals) return@forEach
                if (remote.periodGoal != null && remote.periodGoal !in existingPeriods) return@forEach
                val local = existingPhotos[remote.id]
                if (local == null) {
                    dao.add(remote)
                    existingPhotos[remote.id] = remote
                } else {
                    val merged = CloudSyncConflict.mergePhoto(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt)
                    dao.update(merged)
                    existingPhotos[merged.id] = merged
                }
            }

            // 9. Highlights (FK -> MonthCover, Photo; photoId unique)
            val existingHighlights = dao.highlights().associateBy { "${it.month}:${it.position}" }.toMutableMap()
            val highlightMonthsToRewrite = mutableSetOf<String>()
            val desiredHighlights = existingHighlights.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.HIGHLIGHT }.forEach { rec ->
                val remote = runCatching { highlightFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                if (remote.month !in existingCovers || remote.photoId !in existingPhotos) return@forEach
                val key = "${remote.month}:${remote.position}"
                if (rec.clientUpdatedAt >= effectiveLocalTs(rec.compositeKey)) {
                    desiredHighlights[key] = remote
                    highlightMonthsToRewrite += remote.month
                }
            }
            deletes.filter { it.entityType == SyncEntityType.HIGHLIGHT }.forEach { rec ->
                if (shouldApplyDelete(rec) && rec.entityKey in desiredHighlights) {
                    val removed = desiredHighlights.remove(rec.entityKey)
                    if (removed != null) highlightMonthsToRewrite += removed.month
                }
            }
            highlightMonthsToRewrite.forEach { month ->
                dao.clearHighlights(month)
                val usedPhotos = desiredHighlights.values
                    .filter { it.month != month }
                    .mapTo(mutableSetOf()) { it.photoId }
                val forMonth = desiredHighlights.values
                    .filter { it.month == month && it.photoId !in usedPhotos }
                    .sortedBy { it.position }
                    .distinctBy { it.photoId }
                if (forMonth.isNotEmpty()) dao.add(forMonth)
            }

            // 9b. Routines & RoutineSkips (FK -> Routine)
            val existingRoutines = dao.routines().associateBy { it.id }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.ROUTINE }.forEach { rec ->
                val remote = runCatching { routineFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                val local = existingRoutines[remote.id]
                if (local == null || rec.clientUpdatedAt >= effectiveLocalTs(rec.compositeKey)) {
                    dao.put(remote)
                    existingRoutines[remote.id] = remote
                }
            }
            val existingSkips = dao.routineSkips().associateBy { "${it.routineId}:${it.day}" }.toMutableMap()
            upserts.filter { it.entityType == SyncEntityType.ROUTINE_SKIP }.forEach { rec ->
                val remote = runCatching { routineSkipFromSyncJson(rec.payload) }.getOrNull() ?: return@forEach
                if (remote.routineId !in existingRoutines) return@forEach
                val key = "${remote.routineId}:${remote.day}"
                if (key !in existingSkips) {
                    dao.add(remote)
                    existingSkips[key] = remote
                }
            }

            // Reverse-FK deletes
            deletes.filter { it.entityType == SyncEntityType.ROUTINE_SKIP }.forEach { rec ->
                if (shouldApplyDelete(rec)) {
                    existingSkips.remove(rec.entityKey)?.let { dao.delete(it) }
                }
            }
            deletes.filter { it.entityType == SyncEntityType.ROUTINE }.forEach { rec ->
                if (shouldApplyDelete(rec)) {
                    existingRoutines.remove(rec.entityKey)?.let { dao.delete(it) }
                }
            }
            deletes.filter { it.entityType == SyncEntityType.PHOTO }.forEach { rec ->
                if (shouldApplyDelete(rec)) {
                    existingPhotos.remove(rec.entityKey)?.let { dao.delete(it) }
                }
            }
            deletes.filter { it.entityType == SyncEntityType.GOAL }.forEach { rec ->
                if (shouldApplyDelete(rec)) {
                    existingGoals.remove(rec.entityKey)?.let { dao.delete(it) }
                }
            }
            deletes.filter { it.entityType == SyncEntityType.PERIOD_GOAL }.forEach { rec ->
                if (shouldApplyDelete(rec)) {
                    existingPeriods.remove(rec.entityKey)?.let { dao.delete(it) }
                }
            }
        }

        // 10. ReminderSettings (outside Room transaction, preserving local enabled state)
        upserts.filter { it.entityType == SyncEntityType.REMINDER_SETTINGS }.forEach { rec ->
            val local = reminderStore.settings()
            val remote = runCatching { reminderSettingsFromSyncJson(rec.payload, local.enabled) }.getOrNull() ?: return@forEach
            val merged = CloudSyncConflict.mergeReminderSettings(local, remote, effectiveLocalTs(rec.compositeKey), rec.clientUpdatedAt)
            if (merged != local) {
                reminderStore.writeSynced(merged)
            }
        }
    }
}
