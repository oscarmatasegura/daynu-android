package app.daynu.data

import app.daynu.R
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import app.daynu.reminders.toBackup
import app.daynu.reminders.reminderSettingsFromBackup
import android.net.Uri
import androidx.room.withTransaction
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import app.daynu.widget.DaynuReceiver
import java.io.*
import java.time.LocalDate
import java.nio.file.Files
import java.util.UUID
import java.util.zip.*
import org.json.*

private val columns = linkedMapOf(
    "CutRule" to "fromDay minute zone",
    "Preferences" to "id latestDay showTitles haptics widgetTip",
    "Day" to "date start end removed celebrated edited note",
    "Goal" to "id day title status created finished revision",
    "PeriodGoal" to "id kind start title unit target value",
    "Photo" to "id day goal savedAt note legacyDay periodGoal memoryDay",
    "PersonalProfile" to "id name bio avatar",
    "MonthCover" to "month",
    "Highlight" to "month position photoId",
    "Routine" to "id title daysMask active createdAt",
    "RoutineSkip" to "routineId day"
).mapValues { it.value.split(" ") }

fun photoFile(context: Context, id: String, space: PersonalSpace = context.activePersonalSpace): File {
    require(UUID.fromString(id).toString() == id)
    return File(space.photosDir(context).apply { mkdirs() }, "$id.jpg")
}

internal suspend fun InputStream.copyBounded(output: OutputStream, limit: Long): Long {
    val buffer = ByteArray(32768)
    var total = 0L
    while (true) {
        coroutineContext.ensureActive()
        val n = read(buffer)
        if (n < 0) return total
        total += n
        require(total <= limit) { failWithMessage(R.string.error_backup_oversize) }
        output.write(buffer, 0, n)
    }
}

private fun orientPhoto(bitmap: Bitmap, source: File): Bitmap {
    val orientation = try {
        ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }
    val transform = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { transform.setRotate(90f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { transform.setRotate(-90f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
}

class Archive(
    private val context: Context,
    private val repo: Repository,
    private val space: PersonalSpace = context.activePersonalSpace,
    private val freeSpace: (File) -> Long = { it.usableSpace }
) {
    private fun requireSpace(directory: File, bytes: Long) {
        if (freeSpace(directory) < bytes) throw FileMessage(R.string.error_backup_free_space)
    }

    private val resolver = context.contentResolver

    suspend fun attach(uri: Uri, date: String, goal: String?, note: String = "") {
        val photo = Photo(day = if (goal == null) date else null, goal = goal, note = note.trim().take(2000))
        storePhoto(uri, photo) { repo.addPhoto(it, date) }
    }

    suspend fun attachPeriod(uri: Uri, periodId: String, note: String = "",
        capture: PeriodCapture? = null, replace: String? = null) {
        val target = capture ?: repo.startPeriodCapture(periodId)
        val photo = Photo(day = null, goal = null, periodGoal = periodId, note = note.trim().take(2000))
        storePhoto(uri, photo) { repo.addPeriodPhoto(it, target, replace) }
        if (replace != null) withContext(NonCancellable) { photoFile(context, replace, space).delete() }
    }

    private suspend fun storePhoto(uri: Uri, photo: Photo, commit: suspend (Photo) -> Unit) {
        val target = photoFile(context, photo.id, space)
        val source = File.createTempFile("daynu-image-", ".tmp", context.cacheDir)
        try {
            source.outputStream().use { out -> requireNotNull(resolver.openInputStream(uri)).use { it.copyBounded(out, 64L shl 20) } }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.path, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { failWithMessage(R.string.error_photo_invalid) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight).toLong() > 2048L * sample) sample *= 2
            val bitmap = requireNotNull(BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample }))
            try {
                val oriented = orientPhoto(bitmap, source)
                try {
                    target.outputStream().use { check(oriented.compress(Bitmap.CompressFormat.JPEG, 86, it)) }
                } finally {
                    if (oriented !== bitmap) oriented.recycle()
                }
            } finally {
                bitmap.recycle()
            }
            withContext(NonCancellable) {
                commit(photo.copy(savedAt = repo.clock.millis()))
            }
        } catch (e: Exception) {
            withContext(NonCancellable) {
                if (repo.dao.photo(photo.id) == null) target.delete()
            }
            throw e
        }
        finally { source.delete() }
    }

    suspend fun removePhoto(photo: Photo, date: String, history: Boolean) {
        val file = photoFile(context, photo.id, space)
        repo.removePhoto(photo, date, history)
        check(!file.exists() || file.delete()) { failWithMessage(R.string.error_photo_cleanup) }
    }

    suspend fun removePeriodPhoto(photo: Photo) {
        val file = photoFile(context, photo.id, space)
        repo.removePeriodPhoto(photo)
        check(!file.exists() || file.delete()) { failWithMessage(R.string.error_photo_cleanup) }
    }

    suspend fun export(uri: Uri, forTransition: Boolean = false) {
        val stage = Files.createTempDirectory(context.filesDir.toPath(), "daynu-export-").toFile()
        try {
            val (manifest, photos) = repo.db.withTransaction {
                require(repo.dao.prefs() != null)
                val photos = repo.dao.photos()
                val manifest = exportManifest(forTransition)
                var size = manifest.size.toLong()
                photos.forEach { photo ->
                    val file = photoFile(context, photo.id, space)
                    val length = file.length()
                    require(length in 1..(16L shl 20)) { failWithMessage(R.string.error_backup_photo) }
                    size += length
                    require(size <= 1024L shl 20) { failWithMessage(R.string.error_backup_limit) }
                    val pinned = File(stage, file.name)
                    try {
                        Files.createLink(pinned.toPath(), file.toPath())
                    } catch (_: IOException) {
                        // Keep the same snapshot on filesystems that do not support hard links.
                        requireSpace(stage, length)
                        file.copyTo(pinned)
                    } catch (_: UnsupportedOperationException) {
                        requireSpace(stage, length)
                        file.copyTo(pinned)
                    }
                }
                manifest to photos
            }
            val archive = File(stage, "daynu.zip")
            requireSpace(stage, manifest.size.toLong() + photos.sumOf { File(stage, "${it.id}.jpg").length() })
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("daynu.json"))
                zip.write(manifest)
                zip.closeEntry()
                photos.forEach { photo ->
                    val filename = "${photo.id}.jpg"
                    val file = File(stage, filename)
                    validateJpeg(file)
                    zip.putNextEntry(ZipEntry("photos/$filename"))
                    file.inputStream().use { it.copyBounded(zip, file.length()) }
                    zip.closeEntry()
                }
            }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { out ->
                archive.inputStream().use { it.copyBounded(out, archive.length()) }
            }
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun exportManifest(forTransition: Boolean): ByteArray {
        val sql = repo.db.openHelper.readableDatabase
        val json = JSONObject().put("version", 8)
            .put("reminders", app.daynu.reminders.ReminderStore(context, space).settings().toBackup())
        if (forTransition) json.put("sourceSpace", space.key)
        columns.forEach { (table, fields) ->
            val rows = JSONArray()
            sql.query("SELECT " + fields.joinToString(",") + " FROM " + table).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = JSONArray()
                    fields.indices.forEach { index ->
                        row.put(when {
                            cursor.isNull(index) -> JSONObject.NULL
                            cursor.getType(index) == android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                            else -> cursor.getString(index)
                        })
                    }
                    rows.put(row)
                }
            }
            json.put(table, rows)
        }
        return json.toString().toByteArray().also {
            require(it.size <= 32 shl 20) { failWithMessage(R.string.error_backup_history_size) }
        }
    }

    suspend fun restore(uri: Uri) = restore({ requireNotNull(resolver.openInputStream(uri)) }, space, false)

    internal suspend fun restoreImported(file: File, owner: PersonalSpace) =
        restore(file::inputStream, owner, true)

    private suspend fun restore(open: () -> InputStream, owner: PersonalSpace, isolated: Boolean) {
        val stage = Files.createTempDirectory(context.filesDir.toPath(), "daynu-restore-").toFile()
        val moved = mutableListOf<File>()
        try {
            val names = mutableSetOf<String>()
            var total = 0L
            val archive = File(stage, "input.zip")
            requireSpace(stage, 1)
            archive.outputStream().buffered().use { out ->
                open().use { input ->
                    // Allow room for ZIP headers in addition to the uncompressed data limit.
                    input.copyBounded(out, (1024L shl 20) + (32L shl 20))
                }
            }
            ZipFile(archive).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    require(!entry.isDirectory && names.add(name) && names.size <= 100000)
                    val manifest = name == "daynu.json"
                    require(manifest || Regex("photos/[0-9a-f-]{36}\\.jpg").matches(name))
                    val limit = if (manifest) 32L shl 20 else 16L shl 20
                    require(entry.size in 1..limit && entry.size <= (1024L shl 20) - total)
                    requireSpace(stage, entry.size)
                    val file = File(stage, name.substringAfterLast('/'))
                    val crc = CRC32()
                    val bytes = file.outputStream().buffered().use { out ->
                        CheckedInputStream(zip.getInputStream(entry), crc).use { input -> input.copyBounded(out, entry.size) }
                    }
                    require(bytes == entry.size && crc.value == entry.crc) { failWithMessage(R.string.error_backup_corrupt) }
                    total += bytes
                }
            }
            archive.delete()
            val json = JSONObject(File(stage, "daynu.json").readText())
            val version = json.getInt("version")
            require(version in 1..8) { failWithMessage(R.string.error_backup_version) }
            if (json.has("sourceSpace")) {
                require(json.get("sourceSpace") == owner.key) { failWithMessage(R.string.error_backup_space) }
            } else if (isolated) {
                require(owner == PersonalSpace.Local) { failWithMessage(R.string.error_backup_legacy) }
            }
            val reminders = if (version >= 7) reminderSettingsFromBackup(json.getJSONObject("reminders")) else null
            names.asSequence().filter { it != "daynu.json" }.forEach { name ->
                validateJpeg(File(stage, name.substringAfterLast('/')))
            }
            repo.db.withTransaction {
                check(repo.dao.days().isEmpty() && repo.dao.periods().isEmpty() && repo.dao.photos().isEmpty() &&
                    repo.dao.profile()?.let { it.name.isNotBlank() || it.bio.isNotBlank() || it.avatar.isNotBlank() } != true
                ) { failWithMessage(R.string.error_backup_empty) }
                val sql = repo.db.openHelper.writableDatabase
                val oldDefault = repo.dao.prefs()?.showTitles == true
                if (!isolated) {
                    val widgetIds = AppWidgetManager.getInstance(context)
                        .getAppWidgetIds(ComponentName(context, DaynuReceiver::class.java))
                    widgetIds.forEach { id ->
                        if (repo.dao.widgetTitles(id) == null) repo.dao.put(WidgetOption(id, oldDefault))
                    }
                }
                sql.execSQL("DELETE FROM Preferences")
                sql.execSQL("DELETE FROM CutRule")
                if (version >= 5) {
                    sql.execSQL("DELETE FROM PersonalProfile")
                    sql.execSQL("DELETE FROM MonthCover")
                }
                if (version >= 8) {
                    sql.execSQL("DELETE FROM RoutineSkip")
                    sql.execSQL("DELETE FROM Routine")
                }
                columns.forEach { (table, fields) ->
                    if (version < 5 && table in setOf("PersonalProfile","MonthCover","Highlight")) return@forEach
                    if (version < 8 && table in setOf("Routine","RoutineSkip")) return@forEach
                    val rows = json.getJSONArray(table)
                    val placeholders = fields.joinToString(",") { "?" }
                    val stmt = "INSERT INTO $table (" + fields.joinToString(",") + ") VALUES ($placeholders)"
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONArray(i)
                        if (version == 1 && table == "Photo" && row.length() == 3) row.put(JSONObject.NULL).put("")
                        if (version < 3 && table == "Photo") row.put(JSONObject.NULL)
                        if (version < 4 && table == "Photo") row.put(JSONObject.NULL)
                        if (version < 7 && table == "Photo") row.put(JSONObject.NULL)
                        require(row.length() == fields.size)
                        if (table == "Photo") {
                            require(row.isNull(3) || row.get(3) is Int || row.get(3) is Long)
                            require(row.get(4) is String && row.getString(4).length <= 2000)
                            if (!row.isNull(5)) {
                                require(row.isNull(3) && !row.isNull(2) && row.get(5) is String)
                                LocalDate.parse(row.getString(5))
                            }
                        }
                        val args = Array<Any?>(fields.size) { index ->
                            if (row.isNull(index)) null else row.get(index).also { require(it is String || it is Number) }
                        }
                        sql.execSQL(stmt, args)
                    }
                }
                if (version < 3) sql.execSQL(ANCHOR_LEGACY_PHOTOS)
                val rules = repo.dao.rules()
                require(rules.first().fromDay == Long.MIN_VALUE && rules.all { it.zone == rules.first().zone && it.minute in 0..1439 })
                java.time.ZoneId.of(rules.first().zone)
                require(json.getJSONArray("Preferences").length() == 1)
                rules.drop(1).forEach { LocalDate.ofEpochDay(it.fromDay) }
                val prefs = requireNotNull(repo.dao.prefs())
                LocalDate.parse(prefs.latestDay)
                val days = repo.dao.days().associateBy { it.date }
                var nextStart: Long? = null
                days.values.forEach {
                    LocalDate.parse(it.date)
                    require(it.date <= prefs.latestDay && it.start < it.end && it.removed >= 0)
                    require(nextStart == null || it.end <= nextStart!!)
                    nextStart = it.start
                    require(it.note.length <= 2000)
                }
                val goals = repo.dao.goals().associateBy { it.id }
                goals.values.forEach {
                    require(it.title.isNotBlank() && it.title.length <= 200 && it.status in listOf(DONE, CANCELLED, PENDING, NOT_DONE) && it.revision >= 0)
                    val day = days.getValue(it.day)
                    require(it.finished == null || (it.status == DONE && it.finished >= day.start && it.finished < day.end))
                }
                repo.dao.periods().forEach {
                    val start = LocalDate.parse(it.start)
                    require(it.title.isNotBlank() && it.title.length <= 200 && it.unit.length <= 32)
                    require(it.kind in listOf("Semana", "Mes") && periodStart(start, it.kind) == start && it.target in 1..99999 && it.value in 0..it.target)
                }
                val profiles = json.optJSONArray("PersonalProfile")
                if (profiles != null) {
                    require(profiles.length() <= 1)
                    if (profiles.length() == 1) {
                        require(profiles.getJSONArray(0).getInt(0) == 1)
                        val profile = requireNotNull(repo.dao.profile())
                        require(profile.name.length <= 40 && profile.bio.length <= 120 && profile.avatar.length <= 1024)
                    }
                }
                repo.dao.covers().forEach { require(java.time.YearMonth.parse(it.month).toString() == it.month) }
                val periods = repo.dao.periods().associateBy { it.id }
                val photos = repo.dao.photos()
                val photosById = photos.associateBy { it.id }
                repo.dao.highlights().forEach { entry ->
                    val photo = requireNotNull(photosById[entry.photoId])
                    val date = photo.day ?: goals[photo.goal]?.day ?: periods[photo.periodGoal]?.let { photo.periodDate(it) }
                    require(entry.position in 0..2 && date?.take(7) == entry.month) { failWithMessage(R.string.error_backup_cover) }
                }
                val routinesById = repo.dao.routines().associateBy { it.id }
                routinesById.values.forEach { routine ->
                    require(routine.title.isNotBlank() && routine.title.length <= 200 && routine.daysMask in 1..127)
                }
                repo.dao.routineSkips().forEach { skip ->
                    require(skip.routineId in routinesById)
                    LocalDate.parse(skip.day)
                }
                require(names == photos.map { "photos/${it.id}.jpg" }.toSet() + "daynu.json")
                photos.forEach { photo ->
                    require(listOfNotNull(photo.day, photo.goal, photo.periodGoal).size == 1)
                    photo.memoryDay?.let { date ->
                        val period = requireNotNull(periods[photo.periodGoal])
                        require(period.contains(LocalDate.parse(date)) && date <= prefs.latestDay)
                    }
                    val source = File(stage, "${photo.id}.jpg")
                    val dest = photoFile(context, photo.id, space)
                    check(!dest.exists() && source.renameTo(dest)); moved.add(dest)
                }
                if (version < 7) anchorPeriodMemories(sql)
            }
            if (!isolated && reminders != null) withContext(NonCancellable) {
                app.daynu.reminders.ReminderStore(context, space).restore(reminders)
            }
        } catch (e: Exception) {
            withContext(NonCancellable) {
                val retained = repo.dao.photos().mapTo(mutableSetOf()) { it.id }
                moved.filterNot { it.nameWithoutExtension in retained }.forEach { it.delete() }
            }
            throw e
        }
        finally { stage.deleteRecursively() }
    }
}

private fun validateJpeg(file: File) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val tail = RandomAccessFile(file, "r").use { input ->
        require(input.length() >= 4) { failWithMessage(R.string.error_backup_jpeg) }
        input.seek(input.length() - 2)
        input.readUnsignedShort()
    }
    require(tail == 0xffd9) { failWithMessage(R.string.error_backup_jpeg) }
    require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
}
