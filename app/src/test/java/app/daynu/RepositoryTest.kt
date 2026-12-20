package app.daynu

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import app.daynu.data.*
import app.daynu.widget.widgetRefreshData
import java.io.File
import java.time.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RepositoryTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var db: DayDatabase
    private lateinit var repo: Repository
    private val zone = ZoneId.of("Europe/Madrid")
    private var time = Instant.parse("2026-11-21T12:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?) = this
        override fun instant() = time
    }
    private val key = "2026-11-21"
    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(ctx, DayDatabase::class.java).allowMainThreadQueries().build()
        repo = Repository(db,clock)
        runBlocking { repo.setup(240,zone) }
    }
    @After fun close() = db.close()

    @Test fun cancellingAndRemovingNeverConferCompletion() = runBlocking {
        repo.add(key,"Pasear",false); repo.add(key,"Leer",false); repo.add(key,"Llamar",false)
        val (a,b,c) = repo.read().goals
        repo.edit(a,a.title,DONE); repo.edit(b,b.title,DONE)
        assertFalse(repo.edit(c,c.title,CANCELLED))
        repo.remove(repo.dao.goal(c.id)!!,false)
        val m = repo.read()
        assertEquals(Progress(2,0,0,1),m.score(key))
        assertFalse(m.score(key).complete)
        assertFalse(m.day(key)!!.celebrated)
        assertFalse(m.goals.any { it.id == c.id })
    }

    @Test fun staleConcurrentAndPrivateWidgetActions() = runBlocking {
        repo.add(key,"Caminar",false)
        val g = repo.read().goals.single()
        repo.markFromWidget(key,g.id,0)
        assertEquals(PENDING,repo.dao.goal(g.id)?.status)
        repo.dao.put(WidgetOption(7,true))
        repo.edit(g,"Pasear",PENDING)
        repo.markFromWidget(key,g.id,0,7)
        assertEquals(PENDING,repo.dao.goal(g.id)?.status)
        coroutineScope { repeat(6) { launch(Dispatchers.Default) { repo.markFromWidget(key,g.id,1,7) } } }
        val done = repo.dao.goal(g.id)!!
        assertEquals(2L,done.revision)
        assertTrue(repo.read().day(key)!!.celebrated)
        repo.edit(done,done.title,PENDING)
        time = time.plusSeconds(86400)
        assertFalse(repo.markFromWidget(key,g.id,3,7))
        assertEquals(PENDING,repo.dao.goal(g.id)?.status)
        val refreshed = repo.widgetData(7)
        assertEquals("2026-11-22", refreshed.span?.key)
        assertTrue(refreshed.pending.isEmpty())
    }

    @Test fun archivedCorrectionsAreExplicitAndAtomic() = runBlocking {
        repo.add(key,"Concierto",true)
        val before = repo.read().day(key)!!
        time = time.plusSeconds(86400L*14)
        val current = repo.read()
        repo.cut(360,current.calendar!!.change(time.toEpochMilli(),360))
        assertEquals(before,repo.read().day(key))
        val g = repo.read().goals.single()
        assertTrue(runCatching { repo.edit(g,g.title,PENDING) }.isFailure)
        repo.edit(g,g.title,DONE,true,"2026-11-20")
        val corrected = repo.read()
        assertEquals(null, corrected.goals.single().finished)
        assertEquals(g.id, corrected.goals.single().id)
        assertTrue(corrected.day(key)!!.edited && corrected.day("2026-11-20")!!.edited)
        time = time.minusSeconds(86400L*14)
        assertTrue(repo.read().locked)
        assertTrue(runCatching { repo.add(key,"Reabrir",false) }.isFailure)
    }

    @Test fun historicalRecordsKeepRealOutcomesAndNeverInventACompletedInstant() = runBlocking {
        repo.add(key,"Pendiente anterior",false)
        val previous = repo.read().goals.single()
        time = time.plusSeconds(86_400)
        assertTrue(runCatching { repo.add(key,"Pendiente sin corrección",false) }.isFailure)
        repo.add(key,"Lo hice",true,history=true)
        repo.add(key,"No lo hice",false,history=true)
        val byTitle = repo.read().goals.associateBy { it.title }
        assertEquals(PENDING,byTitle.getValue(previous.title).status)
        assertEquals(DONE,byTitle.getValue("Lo hice").status)
        assertNull(byTitle.getValue("Lo hice").finished)
        val missing = byTitle.getValue("No lo hice")
        assertEquals(NOT_DONE,missing.status)
        assertEquals(Progress(1,1,0,0,1),repo.read().score(key))
        val picture = Photo(day=null,goal=byTitle.getValue("Lo hice").id,note="Recuerdo tardío",savedAt=time.toEpochMilli())
        repo.addPhoto(picture,key)
        repo.edit(missing,"Corregido",DONE,true)
        assertNull(repo.dao.goal(missing.id)?.finished)
        assertEquals(0,repo.read().streak.days)
        val today = repo.read().span!!.key
        repo.add(today,"Hoy por hacer",false)
        assertEquals(PENDING,repo.reminderDay()?.goals?.single()?.status)
    }

    @Test fun backupsPreserveHistoricalOutcomesWithoutConflatingThem() = runBlocking {
        repo.add(key,"Pendiente original",false)
        repo.add(key,"Cancelado original",false)
        val cancelled = repo.read().goals.first { it.title == "Cancelado original" }
        repo.edit(cancelled,cancelled.title,CANCELLED)
        time = time.plusSeconds(86_400)
        repo.add(key,"No realizado registrado",false,history=true)
        val backup = File.createTempFile("daynu-outcomes", ".zip",ctx.cacheDir)
        val clean = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
        try {
            Archive(ctx,repo).export(Uri.fromFile(backup))
            val restored = Repository(clean,clock)
            Archive(ctx,restored).restore(Uri.fromFile(backup))
            assertEquals(setOf(PENDING,CANCELLED,NOT_DONE),restored.read().goals.map { it.status }.toSet())
            assertEquals(0,restored.read().streak.days)
        } finally {
            clean.close()
            backup.delete()
        }
    }

    @Test fun backupRoundTripAndInvalidImportRollback() = runBlocking {
        repo.add(key,"Paseo",true)
        repo.note(key,"Con Ana",false)
        repo.addPeriod("Semana","Entrenar","sesiones",3)
        repo.preferences { it.copy(showTitles = true, haptics = false) }
        val goal = repo.read().goals.single()
        val dayPhoto = Photo(day=null,goal=goal.id,savedAt=time.toEpochMilli(),note="Con Ana en el parque")
        val image = android.graphics.Bitmap.createBitmap(12,12,android.graphics.Bitmap.Config.ARGB_8888)
        val file = photoFile(ctx,dayPhoto.id)
        file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it) }
        repo.addPhoto(dayPhoto,key)
        val avatar = AvatarStyle.decode("").with(AvatarFeature.Hair,3).with(AvatarFeature.Accessory,1).with(AvatarFeature.Beard,3).with(AvatarFeature.Backdrop,4)
        repo.saveProfile("Luz","Salir y volver",avatar)
        val month = YearMonth.from(LocalDate.parse(key))
        repo.saveHighlights(month,listOf(dayPhoto.id))
        val backup = File.createTempFile("daynu", ".zip",ctx.cacheDir)
        Archive(ctx,repo).export(Uri.fromFile(backup))
        file.delete()
        val clean = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
        try {
            val other = Repository(clean,clock)
            other.setup(120,zone)
            val bad = File.createTempFile("bad",".zip",ctx.cacheDir)
            ZipOutputStream(bad.outputStream()).use { it.putNextEntry(ZipEntry("daynu.json")); it.write("""{"version":1}""".toByteArray()) }
            assertTrue(runCatching { Archive(ctx,other).restore(Uri.fromFile(bad)) }.isFailure)
            assertEquals(120,other.dao.rules().single().minute)
            val truncated = File.createTempFile("daynu-truncated", ".zip",ctx.cacheDir)
            truncated.writeBytes(backup.readBytes().dropLast(22).toByteArray())
            assertTrue(runCatching { Archive(ctx,other).restore(Uri.fromFile(truncated)) }.isFailure)
            assertTrue(other.dao.days().isEmpty())
            val lowSpace = Archive(ctx,other) { 0L }
            assertTrue(runCatching { lowSpace.restore(Uri.fromFile(backup)) }.exceptionOrNull() is java.io.IOException)
            assertTrue(other.dao.days().isEmpty())
            other.dao.put(WidgetOption(7,false))
            Archive(ctx,other).restore(Uri.fromFile(backup))
            assertEquals(false,other.dao.widgetTitles(7))
            assertTrue(other.dao.prefs()!!.showTitles)
            assertFalse(other.dao.prefs()!!.haptics)
            val actual = other.read(); val original = repo.read()
            assertEquals(original.days,actual.days); assertEquals(original.goals,actual.goals)
            assertEquals(Streak(1,true),actual.streak)
            assertEquals(original.periods,actual.periods); assertEquals(original.photos,actual.photos)
            assertEquals(original.profile,actual.profile)
            assertEquals(avatar,AvatarStyle.decode(actual.profile.avatar))
            assertEquals(listOf(dayPhoto.id),actual.story.month(month).highlights.map { it.photo.id })
            assertTrue(actual.story.month(month).manual)
            assertTrue(photoFile(ctx,dayPhoto.id).length()>0)
            assertTrue(runCatching { Archive(ctx,other).restore(Uri.fromFile(backup)) }.isFailure)

            for (version in 1..6) {
                val legacy = File.createTempFile("daynu-v$version", ".zip",ctx.cacheDir)
                java.util.zip.ZipInputStream(backup.inputStream()).use { input ->
                    ZipOutputStream(legacy.outputStream()).use { output ->
                        while (true) {
                            val entry = input.nextEntry ?: break
                            output.putNextEntry(ZipEntry(entry.name))
                            if (entry.name == "daynu.json") {
                                val json = JSONObject(input.readBytes().decodeToString()).put("version",version)
                                val photo = json.getJSONArray("Photo").getJSONArray(0)
                                if (version < 5) { json.remove("PersonalProfile"); json.remove("MonthCover"); json.remove("Highlight") }
                                photo.remove(7)
                                if (version < 4) photo.remove(6)
                                if (version < 3) photo.remove(5)
                                if (version == 1) {
                                    photo.remove(4)
                                    photo.remove(3)
                                }
                                output.write(json.toString().toByteArray())
                            } else input.copyTo(output)
                            output.closeEntry()
                        }
                    }
                }
                val oldDb = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
                try {
                    assertTrue(file.delete())
                    val restored = Repository(oldDb,clock)
                    Archive(ctx,restored).restore(Uri.fromFile(legacy))
                    val expected = if (version == 1) dayPhoto.copy(savedAt=null,note="",legacyDay=key) else dayPhoto
                    assertEquals(expected,restored.dao.photos().single())
                    assertEquals(Streak(1,true), restored.read().streak)
                    assertEquals(if (version < 5) PersonalProfile() else original.profile,restored.read().profile)
                    assertEquals(version >= 5,restored.read().story.month(month).manual)
                    assertTrue(file.length() > 0)
                } finally { oldDb.close() }
            }
        } finally { clean.close() }
    }

    @Test fun undoRemovalRestoresReferencesAndInvalidatesStaleTaps() = runBlocking {
        repo.add(key,"Leer",false)
        val goal = repo.read().goals.single()
        val photo = Photo(day = null, goal = goal.id)
        repo.addPhoto(photo,key)
        val removal = repo.remove(goal,false)
        assertTrue(repo.dao.photos().isEmpty())
        repo.undoRemoval(removal)
        assertEquals(listOf(photo), repo.dao.photos())
        assertEquals(Progress(0,1,0,0),repo.read().score(key))
        assertTrue(repo.dao.goal(goal.id)!!.revision > goal.revision)
    }

    @Test fun replacingPendingCutPreservesAdjacentBoundaries() = runBlocking {
        repo.add(key,"Leer",false)
        val cal = repo.read().calendar!!
        repo.cut(360,cal.change(time.toEpochMilli(),360))
        val revised = repo.read().calendar!!
        repo.cut(180,revised.change(time.toEpochMilli(),180))
        assertEquals(2,repo.dao.rules().size)
        val end = repo.dao.day(key)!!.end
        time = Instant.ofEpochMilli(end)
        assertEquals(end,repo.read().span!!.start)
        repo.add("2026-11-22","Paseo",false)
        assertEquals(end,repo.dao.day("2026-11-22")!!.start)
    }

    @Test fun closedPeriodsAndManualCorrectionsKeepIndependentTotals() = runBlocking {
        repo.addPeriod("Semana","Entrenar","sesiones",3)
        val period = repo.dao.periods().single()
        repo.step(period.id,1); repo.step(period.id,1); repo.step(period.id,-1)
        time = time.plusSeconds(8 * 86400L)
        assertTrue(runCatching { repo.step(period.id,1) }.isFailure)
        assertEquals(1,repo.dao.period(period.id)!!.value)
        repo.addPeriod("Semana","Entrenar","sesiones",3)
        assertEquals(0,repo.dao.periods().first().value)
    }

    @Test fun explicitWidgetPrivacyAndRotationSurviveDefaultChanges() = runBlocking {
        repo.dao.put(WidgetOption(1,false))
        repo.dao.put(WidgetOption(2,true))
        assertTrue(repo.widgetData(2).pending.isEmpty())
        repo.add(key,"Uno",false)
        assertEquals(1,repo.widgetData(2).pending.size)
        repo.add(key,"Dos",false)
        for (default in listOf(true,false)) {
            repo.preferences { it.copy(showTitles = default) }
            assertTrue(repo.widgetData(1).pending.isEmpty())
            assertEquals(2,repo.widgetData(2).pending.size)
            assertEquals(if (default) 2 else 0,repo.widgetData(3).pending.size)
        }
        val items = repo.widgetData(2).pending
        val view = app.daynu.widget.carousel(ctx,2,items).apply(ctx,android.widget.FrameLayout(ctx)) as android.widget.ViewFlipper
        assertEquals(9000, view.flipInterval)
        assertEquals(2,view.childCount)
        view.showNext()
        assertTrue(view.currentView.findViewById<android.widget.TextView>(R.id.goal_title).text.toString() == items[1].title)
        repo.markFromWidget(key,items[1].id,items[1].revision,2)
        assertEquals(listOf(items[0].id),repo.widgetData(2).pending.map { it.id })
    }

    @Test fun metaEditsAndPhotoDeletionAreScoped() = runBlocking {
        repo.addPeriod("Mes","Leer","libros",3)
        val meta = repo.dao.periods().single()
        repo.revisePeriod(meta,"Lecturas",5,2)
        val updated = repo.dao.periods().single()
        assertEquals(2,updated.value)
        repo.revisePeriod(updated,updated.title,5,2,true)
        assertTrue(repo.dao.periods().isEmpty())
        val a = Photo(day=key,goal=null)
        val b = Photo(day=key,goal=null)
        repo.addPhoto(a,key); repo.addPhoto(b,key)
        photoFile(ctx,a.id).writeBytes(byteArrayOf(1))
        photoFile(ctx,b.id).writeBytes(byteArrayOf(2))
        Archive(ctx,repo).removePhoto(a,key,false)
        assertFalse(photoFile(ctx,a.id).exists())
        assertTrue(photoFile(ctx,b.id).exists())
        assertEquals(listOf(b),repo.dao.photos())
    }

    @Test fun savingAcrossTheCutPreservesTheMemoryWithoutBackdatingEvidence() = runBlocking {
        repo.add(key,"Paseo",false)
        val goal = repo.read().goals.single()
        val end = repo.read().span!!.end
        time = Instant.ofEpochMilli(end - 120_000)
        repo.edit(goal,goal.title,DONE)
        assertEquals(Streak(),repo.read().streak)
        assertEquals(1,repo.read().activeDays)
        assertTrue(repo.read().documentedDays.isEmpty())

        // The editor selected key when the camera opened. The file arrives after the cut.
        time = Instant.ofEpochMilli(end + 60_000)
        val source = File.createTempFile("camera", ".jpg",ctx.cacheDir)
        writeTestJpeg(source)
        try {
            Archive(ctx,repo).attach(Uri.fromFile(source), key, goal.id, "Al amanecer")
        } finally { source.delete() }
        val model = repo.read()
        val photo = model.goalPhotos(goal.id).single()
        assertEquals(end + 60_000,photo.savedAt)
        assertEquals("Al amanecer",photo.note)
        assertEquals(setOf(key),model.documentedDays)
        assertTrue(model.goals(model.span!!.key).isEmpty())
        assertEquals(Streak(),repo.widgetData().streak)

        val next = model.span!!.key
        repo.add(next,"Leer",false)
        val pending = repo.read().goals(next).single()
        repo.edit(pending,pending.title,CANCELLED)
        repo.note(next,"Una frase",false)
        assertEquals(setOf(key,next),repo.read().documentedDays)
        assertEquals(Streak(),repo.read().streak)
        Archive(ctx,repo).removePhoto(photo,key,true)
        assertEquals(setOf(next),repo.read().documentedDays)
        assertEquals(Streak(),repo.widgetData().streak)
        assertFalse(photoFile(ctx,photo.id).exists())
    }

    @Test fun latePhotoForAnExplicitOlderDayNeverChangesTheStreak() = runBlocking {
        val previous = LocalDate.parse(key).minusDays(1).toString()
        repo.addPhoto(Photo(day=previous,goal=null,savedAt=time.toEpochMilli()),previous)
        assertEquals(setOf(previous),repo.read().documentedDays)
        assertEquals(Streak(),repo.read().streak)
        assertEquals(Streak(),repo.widgetData().streak)
        assertTrue(repo.read().day(previous)!!.edited)
    }

    @Test fun restoresPopulatedRoomSchemas() {
        for (version in 1..6) assertMigration(version)
    }

    @Test fun movingCompletedGoalMovesItsMemoriesAndRecalculatesActivity() = runBlocking {
        repo.add(key,"Paseo",true)
        val goal = repo.read().goals.single()
        val photo = Photo(day=null,goal=goal.id,savedAt=time.toEpochMilli())
        repo.addPhoto(photo,key)
        time = time.plusSeconds(2*86_400)
        val next = LocalDate.parse(key).plusDays(1).toString()
        repo.edit(goal,goal.title,DONE,history=true,destination=next)
        assertEquals(listOf(photo),repo.dao.photos())
        assertEquals(setOf(next),repo.read().documentedDays)
        assertEquals(Streak(),repo.widgetData().streak)
        assertTrue(runCatching { repo.addPhoto(photo.copy(id=newId()),key) }.isFailure)
        val moved = repo.dao.goal(goal.id)!!
        repo.edit(moved,moved.title,PENDING,history=true)
        assertEquals(setOf(next),repo.read().documentedDays)
        assertEquals(Streak(),repo.read().streak)
    }

    @Test fun documentedStreakCrossesDstAndChangesToTheNextCut() = runBlocking {
        val calendar = repo.read().calendar!!
        val days = listOf("2027-03-27", "2027-03-28", "2027-03-29")
        for (date in days) {
            val span = calendar.span(LocalDate.parse(date))
            time = Instant.ofEpochMilli(span.start)
            repo.add(date,"Paseo",true)
            val goal = repo.read().goals(date).single()
            repo.addPhoto(Photo(day=null,goal=goal.id,savedAt=time.toEpochMilli()),date)
        }
        assertEquals(Streak(3,true),repo.widgetData().streak)
        assertEquals(days.toSet(),repo.read().streakDays)
        val previous = repo.dao.day(days[1])
        repo.cut(360,calendar.change(time.toEpochMilli(),360))
        assertEquals(previous,repo.dao.day(days[1]))
        time = Instant.ofEpochMilli(repo.read().span!!.end - 1)
        assertEquals(Streak(3,true),repo.read().streak)
        time = time.plusMillis(1)
        assertEquals(Streak(3,false),repo.widgetData().streak)
        time = time.plusSeconds(86_400)
        assertEquals(Streak(),repo.widgetData().streak)
    }

    @Test fun missingPhotosAndLowStorageNeverPublishAnArchive() = runBlocking {
        val photo = Photo(day=key,goal=null)
        repo.addPhoto(photo,key)
        val destination = File.createTempFile("daynu-export-failure", ".zip",ctx.cacheDir)
        val archive = Archive(ctx,repo)
        assertTrue(runCatching { archive.export(Uri.fromFile(destination)) }.isFailure)
        assertEquals(0L,destination.length())
        val image = photoFile(ctx,photo.id)
        writeTestJpeg(image)
        val lowSpace = Archive(ctx,repo) { 0L }
        assertTrue(runCatching { lowSpace.export(Uri.fromFile(destination)) }.exceptionOrNull() is java.io.IOException)
        assertEquals(0L,destination.length())
        assertTrue(image.isFile)
        assertEquals(photo,repo.dao.photo(photo.id))
    }

    @Test fun restoreRollsBackWhenAPhotoCannotBeInstalled() = runBlocking {
        val first = Photo(day=key,goal=null)
        val second = Photo(day=key,goal=null)
        repo.addPhoto(first,key)
        repo.addPhoto(second,key)
        val firstFile = photoFile(ctx,first.id)
        val secondFile = photoFile(ctx,second.id)
        writeTestJpeg(firstFile)
        writeTestJpeg(secondFile)
        val backup = File.createTempFile("daynu-rollback", ".zip",ctx.cacheDir)
        Archive(ctx,repo).export(Uri.fromFile(backup))
        assertTrue(firstFile.delete())
        val untouched = secondFile.readBytes()
        val target = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
        try {
            val restored = Repository(target,clock)
            restored.setup(180,zone)
            assertTrue(runCatching { Archive(ctx,restored).restore(Uri.fromFile(backup)) }.isFailure)
            assertTrue(restored.read().days.isEmpty())
            assertTrue(restored.dao.photos().isEmpty())
            assertEquals(180,restored.dao.rules().single().minute)
            assertFalse(firstFile.exists())
            assertArrayEquals(untouched,secondFile.readBytes())
        } finally { target.close() }
    }

    @Test fun documentationRequiresAnInTimePhotoAndCompletionAndCountsEachDayOnce() = runBlocking {
        repo.add(key,"Paseo",false)
        val goal = repo.read().goals.single()
        val saved = time.toEpochMilli()
        val generic = Photo(day=key,goal=null,savedAt=saved)
        val first = Photo(day=null,goal=goal.id,savedAt=saved)
        val second = first.copy(id=newId())
        repo.addPhoto(generic,key)
        repo.addPhoto(first,key)
        assertEquals(Streak(),repo.widgetData().streak)
        repo.edit(goal,goal.title,DONE)
        repo.addPhoto(second,key)
        assertEquals(Streak(1,true),repo.read().streak)
        assertEquals(Streak(1,true),repo.widgetData().streak)
        repo.removePhoto(first,key,false)
        assertEquals(Streak(1,true),repo.read().streak)
        repo.removePhoto(second,key,false)
        assertEquals(Streak(),repo.read().streak)
        assertEquals(setOf(key),repo.read().documentedDays)
        repo.addPhoto(first,key)
        val finished = repo.dao.goal(goal.id)!!
        repo.edit(finished,finished.title,PENDING)
        assertEquals(Streak(),repo.widgetData().streak)
        time = Instant.ofEpochMilli(repo.read().span!!.end)
        val undone = repo.dao.goal(goal.id)!!
        repo.edit(undone,undone.title,DONE,history=true)
        assertEquals(Streak(),repo.read().streak)
    }

    @Test fun aDayWithCompletionButNoPhotoBreaksTheDocumentedStreak() = runBlocking {
        val date = LocalDate.parse(key)
        val calendar = repo.read().calendar!!
        repeat(3) { index ->
            val span = calendar.span(date.plusDays(index.toLong()))
            time = Instant.ofEpochMilli(span.start)
            repo.add(span.key,"Paseo",true)
            if (index != 1) {
                val target = repo.read().goals(span.key).single()
                repo.addPhoto(Photo(day=null,goal=target.id,savedAt=span.start),span.key)
            }
        }
        assertEquals(3,repo.read().activeDays)
        assertEquals(Streak(1,true),repo.widgetData().streak)
        assertEquals(Streak(1,true),repo.read().streak)
    }

    @Test fun futurePeriodsCanBeEditedMovedAndDeletedWithoutChangingActiveGoals() = runBlocking {
        repo.addPeriod("Semana", "Activa", "sesiones", 3)
        val active = repo.dao.periods().single()
        repo.step(active.id, 1)

        val monday = LocalDate.parse("2026-11-23")
        val moved = LocalDate.parse("2026-12-07")
        repo.addPeriod("Semana", "Programada", "sesiones", 2, monday)
        val future = Repository(db, clock).read().periods.single { it.start == monday.toString() }
        assertEquals(0, future.value)
        assertTrue(runCatching { repo.step(future.id, 1) }.isFailure)
        assertTrue(runCatching { repo.startPeriodCapture(future.id) }.isFailure)
        assertTrue(runCatching { repo.addPeriod("Semana", "Desalineada", "", 1, monday.plusDays(1)) }.isFailure)
        assertTrue(runCatching { repo.addPeriod("Semana", "Actual", "", 1, monday.minusWeeks(1)) }.isFailure)

        repo.revisePeriod(future, "Reprogramada", 4, 0, scheduledStart = moved, unit = "clases")
        val edited = requireNotNull(repo.dao.period(future.id))
        assertEquals(future.copy(title = "Reprogramada", target = 4, start = moved.toString(), unit = "clases"), edited)
        assertTrue(runCatching { repo.revisePeriod(future, "Desactualizada", 2, 0, scheduledStart = monday) }.isFailure)
        assertTrue(runCatching { repo.revisePeriod(edited, edited.title, 4, 1, scheduledStart = moved) }.isFailure)
        repo.revisePeriod(edited, edited.title, edited.target, edited.value, delete = true, scheduledStart = moved)
        assertEquals(listOf(active.copy(value = 1)), repo.read().periods)
    }

    @Test fun scheduledWeekAndMonthActivateAtTheirLogicalCutWithTheSameIds() = runBlocking {
        val monday = LocalDate.parse("2026-11-30")
        val december = LocalDate.parse("2026-12-01")
        repo.addPeriod("Semana", "Semana futura", "", 2, monday)
        repo.addPeriod("Mes", "Mes futuro", "", 2, december)
        val weekly = repo.dao.periods().single { it.kind == "Semana" }
        val monthly = repo.dao.periods().single { it.kind == "Mes" }

        time = Instant.parse("2026-11-30T02:59:59Z")
        val before = repo.read()
        assertEquals("2026-11-29", before.span!!.key)
        assertTrue(before.story.month(YearMonth.of(2026, 12)).periods.isEmpty())
        assertTrue(runCatching { repo.step(weekly.id, 1) }.isFailure)

        time = time.plusSeconds(1)
        val reopened = Repository(db, clock)
        val after = reopened.read(before)
        assertEquals(monday, after.span!!.date)
        assertEquals(listOf(weekly.id), after.story.month(YearMonth.of(2026, 12)).periods.map { it.id })
        assertTrue(runCatching {
            reopened.revisePeriod(weekly, weekly.title, weekly.target, 0, scheduledStart = monday.plusWeeks(1))
        }.isFailure)
        reopened.step(weekly.id, 1)
        assertTrue(runCatching { reopened.step(monthly.id, 1) }.isFailure)

        time = Instant.parse("2026-12-01T03:00:00Z")
        reopened.step(monthly.id, 1)
        assertEquals(setOf(weekly.copy(value = 1), monthly.copy(value = 1)), reopened.read().periods.toSet())
    }

    @Test fun completedWeeklyAndMonthlyMemoriesRoundTripAndStayOutsideTheDailyStreak() = runBlocking {
        val source = File.createTempFile("period", ".jpg",ctx.cacheDir)
        writeTestJpeg(source)
        val archive = Archive(ctx,repo)
        val day = repo.read().span!!.key
        for (kind in listOf("Semana","Mes")) {
            repo.addPeriod(kind,"Lecturas de $kind","",1)
            val period = repo.read().periods.single { it.kind == kind }
            archive.attachPeriod(Uri.fromFile(source),period.id,"Recuerdo de ${period.kind}")
            assertEquals(0,repo.dao.period(period.id)?.value)
            assertTrue(runCatching { archive.attachPeriod(Uri.fromFile(source),period.id) }.isFailure)
            repo.step(period.id,1)
        }
        val historical = repo.read().periods
        time = time.plusSeconds(45L*86_400)
        val currentDay = repo.read().span!!.date
        for (kind in listOf("Semana", "Mes")) {
            val start = periodStart(currentDay, kind)
            val next = if (kind == "Semana") start.plusWeeks(1) else start.plusMonths(1)
            repo.addPeriod(kind, "Activa $kind", "sesiones", 5)
            val active = repo.dao.periods().single { it.kind == kind && it.start == start.toString() }
            repo.step(active.id, 2)
            archive.attachPeriod(Uri.fromFile(source), active.id, "Nota activa $kind")
            repo.addPeriod(kind, "Programada $kind", "sesiones", 3, next)
        }
        val periods = repo.dao.periods().toSet()
        assertEquals(6, periods.size)
        assertTrue(runCatching { archive.attachPeriod(Uri.fromFile(source),historical.first().id) }.isFailure)
        assertEquals(Streak(),repo.widgetData().streak)
        assertEquals(setOf(day, currentDay.toString()),repo.read().documentedDays)
        assertTrue(repo.read().goals(day).isEmpty())
        val backup = File.createTempFile("daynu-periods", ".zip",ctx.cacheDir)
        archive.export(Uri.fromFile(backup))
        val photos = repo.dao.photos().toSet()
        val targetSpace = PersonalSpace.Account("33333333-3333-4333-8333-333333333333")
        val target = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
        try {
            val restored = Repository(target,clock)
            val restoredArchive = Archive(ctx,restored,targetSpace)
            restoredArchive.restore(Uri.fromFile(backup))
            val restoredModel = restored.read()
            assertEquals(periods, restoredModel.periods.toSet())
            assertEquals(photos, restored.dao.photos().toSet())
            photos.forEach { photo ->
                val original = photoFile(ctx,photo.id).readBytes()
                assertArrayEquals(original, photoFile(ctx,photo.id,targetSpace).readBytes())
                restoredArchive.removePeriodPhoto(photo)
                assertTrue(photoFile(ctx,photo.id).isFile)
            }
            assertTrue(restored.dao.photos().isEmpty())
        } finally { target.close(); source.delete(); backup.delete() }
    }

    @Test fun periodCaptureKeepsItsDayAcrossTheCutAndIsUniqueAcrossConcurrentWrites() = runBlocking {
        time = Instant.parse("2026-11-30T22:00:00Z")
        repo.addPeriod("Semana","Proyecto","pasos",5)
        repo.addPeriod("Mes","Entrenar","sesiones",5)
        val weekly = repo.read().periods.first { it.kind == "Semana" }
        val monthly = repo.read().periods.first { it.kind == "Mes" }
        // 02:30 local on December 1 still belongs to November 30.
        time = Instant.parse("2026-12-01T01:30:00Z")
        val weekCapture = repo.startPeriodCapture(weekly.id)
        val monthCapture = repo.startPeriodCapture(monthly.id)
        assertEquals("2026-11-30",weekCapture.day)
        repo.step(weekly.id,1)
        time = Instant.parse("2026-12-01T03:30:00Z")
        val photo = Photo(day=null,goal=null,periodGoal=weekly.id,savedAt=time.toEpochMilli())
        val successes = coroutineScope {
            List(8) { async(Dispatchers.Default) {
                runCatching { repo.addPeriodPhoto(photo.copy(id=newId()),weekCapture) }.isSuccess
            } }.awaitAll()
        }
        assertEquals(1,successes.count { it })
        repo.addPeriodPhoto(photo.copy(id=newId(),periodGoal=monthly.id),monthCapture)
        assertTrue(runCatching { repo.startPeriodCapture(monthly.id) }.isFailure)
        val decemberCapture = repo.startPeriodCapture(weekly.id)
        assertEquals("2026-12-01",decemberCapture.day)
        repo.addPeriodPhoto(photo,decemberCapture)
        val model = repo.read()
        val november = model.story.month(YearMonth.parse("2026-11"))
        val december = model.story.month(YearMonth.parse("2026-12"))
        assertEquals(2,november.photos.size)
        assertEquals(1,december.photos.size)
        assertEquals(listOf(weekly.id),december.periods.map { it.id })
        assertEquals(0,december.completed)
        assertEquals(0,december.documented)
        assertEquals(1,model.story.periodPhotosOn(decemberCapture.day).size)
        assertEquals(1,repo.dao.period(weekly.id)?.value)
    }

    @Test fun replacingAHighlightedMemoryIsAtomicAndRetainsItsPlace() = runBlocking {
        val good = File.createTempFile("daynu-good",".jpg",ctx.cacheDir).also(::writeTestJpeg)
        val bad = File.createTempFile("daynu-bad",".jpg",ctx.cacheDir)
        val archive = Archive(ctx,repo)
        try {
            repo.addPeriod("Mes","Entrenar","sesiones",1)
            val goal = repo.read().periods.single()
            repo.step(goal.id,1)
            archive.attachPeriod(Uri.fromFile(good),goal.id,"Primera nota")
            val original = repo.dao.photosForPeriod(goal.id).single()
            val month = YearMonth.parse(key.take(7))
            repo.saveHighlights(month,listOf(original.id))
            val capture = repo.startPeriodCapture(goal.id)
            assertTrue(runCatching { archive.attachPeriod(Uri.fromFile(bad),goal.id,"",capture,original.id) }.isFailure)
            assertTrue(photoFile(ctx,original.id).isFile)
            assertEquals(original,repo.dao.photo(original.id))
            archive.attachPeriod(Uri.fromFile(good),goal.id,"Otra",capture,original.id)
            val replacement = repo.dao.photosForPeriod(goal.id).single()
            assertFalse(photoFile(ctx,original.id).exists())
            assertEquals(replacement.id,repo.read().story.month(month).highlights.single().photo.id)
            repo.editPeriodPhotoNote(replacement.id,"Nota editada")
            assertEquals("Nota editada",repo.dao.photo(replacement.id)?.note)
            archive.removePeriodPhoto(requireNotNull(repo.dao.photo(replacement.id)))
            assertTrue(repo.read().story.month(month).manual)
            assertTrue(repo.read().story.month(month).highlights.isEmpty())
            assertEquals(1,repo.dao.period(goal.id)?.value)
        } finally {
            good.delete(); bad.delete()
        }
    }

    @Test fun longMonthGalleriesAndPeriodOnlyChaptersUseLogicalDates() = runBlocking {
        for (start in listOf("2027-01-01","2028-02-01","2028-04-01")) {
            val month = YearMonth.from(LocalDate.parse(start))
            time = month.atDay(1).atTime(12,0).atZone(zone).toInstant()
            repo.addPeriod("Mes","Entrenar","sesiones",40)
            val goal = repo.read().periods.single { it.start == start }
            assertTrue(repo.read().story.month(month).hasEntries)
            assertEquals(0,repo.read().story.month(month).completed)
            repeat(month.lengthOfMonth()) { index ->
                time = month.atDay(index+1).atTime(12,0).atZone(zone).toInstant()
                val picked = repo.startPeriodCapture(goal.id)
                repo.addPeriodPhoto(Photo(day=null,goal=null,periodGoal=goal.id),picked)
            }
            assertEquals(month.lengthOfMonth(),repo.read().story.month(month).photos.size)
        }
        assertEquals(90,repo.read().photos.size)
    }

    @Test fun legacyZipKeepsDuplicatePeriodPhotosAndDropsOnlyAnIncoherentHighlight() = runBlocking {
        time = Instant.parse("2026-12-02T12:00:00Z")
        repo.addPeriod("Semana","Proyecto","pasos",3)
        val goal = repo.read().periods.single()
        val duplicates = List(2) { Photo(day=null,goal=null,periodGoal=goal.id,savedAt=time.toEpochMilli(),note="Legado") }
        duplicates.forEach { photo -> repo.dao.add(photo); writeTestJpeg(photoFile(ctx,photo.id)) }
        repo.saveHighlights(YearMonth.parse("2026-11"),listOf(duplicates.first().id))
        val archive = File.createTempFile("period-legacy-source",".zip",ctx.cacheDir)
        val legacy = File.createTempFile("period-v6",".zip",ctx.cacheDir)
        val target = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
        try {
            Archive(ctx,repo).export(Uri.fromFile(archive))
            java.util.zip.ZipInputStream(archive.inputStream()).use { input ->
                ZipOutputStream(legacy.outputStream()).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        output.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "daynu.json") {
                            val manifest = JSONObject(input.readBytes().decodeToString()).put("version",6)
                            val photos = manifest.getJSONArray("Photo")
                            repeat(photos.length()) { photos.getJSONArray(it).remove(7) }
                            manifest.remove("reminders")
                            output.write(manifest.toString().toByteArray())
                        } else input.copyTo(output)
                        output.closeEntry()
                    }
                }
            }
            duplicates.forEach { assertTrue(photoFile(ctx,it.id).delete()) }
            val restored = Repository(target,clock)
            Archive(ctx,restored).restore(Uri.fromFile(legacy))
            assertEquals(duplicates.map { it.id }.toSet(),
                restored.dao.photosForPeriodDay(goal.id,"2026-12-02").map { it.id }.toSet())
            assertTrue(restored.read().story.month(YearMonth.parse("2026-11")).manual)
            assertTrue(restored.dao.highlights().isEmpty())
            assertTrue(duplicates.all { photoFile(ctx,it.id).length() > 0 })
            val capture = restored.startPeriodCapture(goal.id)
            assertTrue(runCatching { restored.addPeriodPhoto(Photo(day=null,goal=null,periodGoal=goal.id),capture) }.isFailure)
        } finally {
            target.close(); archive.delete(); legacy.delete()
        }
    }

    @Test fun notificationBackupRestoresChoicesButNotConsent() = runBlocking {
        val prefs = ctx.getSharedPreferences("daynu-reminders",0)
        val store = app.daynu.reminders.ReminderStore(ctx)
        assertTrue(store.showInvitation())
        store.dismissInvitation()
        assertFalse(app.daynu.reminders.ReminderStore(ctx).showInvitation())
        prefs.edit().putBoolean("enabled",true).putBoolean("pending",true).putBoolean("newDay",false)
            .putInt("hours",3).putInt("quietStart",1260).putInt("quietEnd",510)
            .putBoolean("titles",true).putString("tone","Playful").apply()
        val expected = store.settings().copy(enabled=false)
        val file = File.createTempFile("daynu-reminders",".zip",ctx.cacheDir)
        val target = Room.inMemoryDatabaseBuilder(ctx,DayDatabase::class.java).allowMainThreadQueries().build()
        try {
            Archive(ctx,repo).export(Uri.fromFile(file))
            prefs.edit().clear().apply()
            Archive(ctx,Repository(target,clock)).restore(Uri.fromFile(file))
            assertEquals(expected,store.settings())
            assertEquals(app.daynu.reminders.Delivery(),store.delivery())
        } finally { target.close(); file.delete() }
    }

    @Test fun profileAndAvatarSurviveDatabaseReopenAndDraftDoesNotWrite() {
        val name = "profile-reopen.db"
        val initial = Room.databaseBuilder(ctx,DayDatabase::class.java,name).build()
        val avatar = AvatarStyle.decode("").with(AvatarFeature.Skin,5).with(AvatarFeature.Top,2).with(AvatarFeature.Eyes,3)
        try { runBlocking {
            val local = Repository(initial,clock)
            local.setup(240,zone)
            assertEquals(PersonalProfile(),local.read().profile)
            local.saveProfile("  Ari  "," Recuerdos ",avatar)
            val draft = avatar.with(AvatarFeature.Hair,4)
            assertNotEquals(avatar.encode(),draft.encode())
            assertEquals(avatar.encode(),local.read().profile.avatar)
        } } finally { initial.close() }
        val reopened = Room.databaseBuilder(ctx,DayDatabase::class.java,name).build()
        try { runBlocking {
            val result = Repository(reopened,clock).read().profile
            assertEquals("Ari",result.name)
            assertEquals("Recuerdos",result.bio)
            assertEquals(avatar,AvatarStyle.decode(result.avatar))
            val future = AvatarStyle.decode("Skin=500,Hair=2,NewFeature=1,Eyes=-3")
            assertEquals(2,future[AvatarFeature.Skin])
            assertEquals(2,future[AvatarFeature.Hair])
            assertEquals(0,future[AvatarFeature.Eyes])
            assertEquals(future,AvatarStyle.decode(future.encode()))
        } } finally { reopened.close() }
    }

    @Test fun storyUsesJournalOwnershipAcrossTheMonthCut() = runBlocking {
        time = ZonedDateTime.of(2026,12,1,2,30,0,0,zone).toInstant()
        val previous = "2026-11-30"
        assertEquals(previous,repo.read().span!!.key)
        repo.add(previous,"Cerrar el mes",true)
        val goal = repo.read().goals(previous).single()
        val end = repo.read().span!!.end
        repo.addPhoto(Photo(day=null,goal=goal.id,savedAt=time.toEpochMilli(),note="A tiempo"),previous)
        time = Instant.ofEpochMilli(end + 2000)
        repo.addPhoto(Photo(day=null,goal=goal.id,savedAt=time.toEpochMilli(),note="Más tarde"),previous)
        val current = repo.read().span!!.key
        repo.addPhoto(Photo(day=current,goal=null,note="Solo recuerdo"),current)
        repo.note(current,"Nota general",false)
        val model = repo.read()
        val november = model.story.month(YearMonth.of(2026,11))
        val december = model.story.month(YearMonth.of(2026,12))
        assertEquals(listOf(1,1,1,2),listOf(november.activeDays,november.completed,november.documented,november.photos.size))
        assertEquals(listOf(0,0,0,1),listOf(december.activeDays,december.completed,december.documented,december.photos.size))
        assertEquals("Nota general",model.day(current)?.note)
        assertFalse(model.story.month(YearMonth.of(2025,1)).hasEntries)
        assertEquals(listOf(YearMonth.of(2026,12),YearMonth.of(2026,11)),model.story.months)
        repo.edit(goal,goal.title,DONE,history=true,destination=current)
        val moved = repo.read().story
        assertEquals(0,moved.month(YearMonth.of(2026,11)).photos.size)
        assertEquals(3,moved.month(YearMonth.of(2026,12)).photos.size)
        assertEquals(0,moved.month(YearMonth.of(2026,12)).documented)
    }

    @Test fun manualHighlightsAreOrderedAndRemainManualAfterDeletionAndMoves() = runBlocking {
        repo.add(key,"Paseo",true)
        val goal = repo.read().goals.single()
        val photos = List(4) { Photo(day=null,goal=goal.id,savedAt=time.toEpochMilli()+it) }
        photos.forEach { repo.addPhoto(it,key) }
        val november = YearMonth.of(2026,11)
        fun idList(summary: MonthStory) = summary.highlights.map { it.photo.id }
        assertEquals(3,repo.read().story.month(november).highlights.size)
        assertFalse(repo.read().story.month(november).manual)
        repo.saveHighlights(november,listOf(photos[1].id,photos[0].id))
        repo.saveHighlights(november,listOf(photos[0].id,photos[2].id,photos[1].id))
        assertEquals(listOf(photos[0].id,photos[2].id,photos[1].id),idList(repo.read().story.month(november)))
        repo.removePhoto(photos[2],key,false)
        assertEquals(listOf(photos[0].id,photos[1].id),idList(repo.read().story.month(november)))
        val removed = repo.remove(goal,false)
        assertTrue(idList(repo.read().story.month(november)).isEmpty())
        repo.undoRemoval(removed)
        assertEquals(listOf(photos[0].id,photos[1].id),idList(repo.read().story.month(november)))
        assertEquals(3,repo.dao.photos().size)
        time = Instant.parse("2026-12-03T12:00:00Z")
        repo.edit(repo.dao.goal(goal.id)!!,goal.title,DONE,history=true,destination="2026-12-02")
        val december = YearMonth.of(2026,12)
        assertTrue(repo.read().story.month(november).manual)
        assertTrue(idList(repo.read().story.month(november)).isEmpty())
        assertEquals(3,idList(repo.read().story.month(december)).size)
        assertTrue(runCatching { repo.saveHighlights(november,listOf(photos[0].id)) }.isFailure)
        repo.saveHighlights(december,emptyList())
        assertTrue(repo.read().story.month(december).manual)
        assertTrue(repo.read().story.month(december).highlights.isEmpty())
        assertEquals(3,repo.dao.photos().size)
    }

    private fun writeTestJpeg(file: File) {
        val bitmap = android.graphics.Bitmap.createBitmap(12,12,android.graphics.Bitmap.Config.ARGB_8888)
        try { file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it) } }
        finally { bitmap.recycle() }
    }

    @Test fun widgetRefreshDataIgnoresUnrelatedChangesAndKeepsVisibleActionRevisions() = runBlocking {
        repo.add(key, "Primer objetivo", false)
        val initial = repo.read()
        val snapshot = initial.widgetRefreshData()
        repo.preferences { it.copy(haptics = !it.haptics) }
        repo.addPeriod("Semana", "Entrenar", "sesiones", 3)
        assertEquals(snapshot, repo.read().widgetRefreshData())

        val goal = initial.goals(key).single()
        repo.edit(goal, "Objetivo editado", PENDING)
        val edited = repo.read().widgetRefreshData()
        assertEquals(snapshot.progress, edited.progress)
        assertEquals(goal.revision + 1, edited.pending.single().revision)
        assertNotEquals(snapshot, edited)
        repo.dao.put(WidgetOption(7, true))
        assertFalse(repo.markFromWidget(key, goal.id, goal.revision, 7))
        assertTrue(repo.markFromWidget(key, goal.id, edited.pending.single().revision, 7))
        assertEquals(1, repo.read().widgetRefreshData().progress.done)
    }

    @Test fun widgetProfilesAndRowsKeepIdentityAtDifferentSizes() {
        val sizes = listOf(100f to 100f, 100f to 168f, 192f to 100f, 260f to 162f)
        assertEquals(app.daynu.widget.WidgetLayout.entries, sizes.map { (w,h) -> app.daynu.widget.widgetLayout(w,h) })
        val longTitle = "Leer y documentar un relato especialmente largo"
        val goals = listOf(Goal(day=key,title=longTitle,created=0), Goal(day=key,title="Paseo",created=1))
        for (typography in listOf(app.daynu.widget.WidgetTypography(false), app.daynu.widget.WidgetTypography(true),
            app.daynu.widget.WidgetTypography(false,1.6f))) {
            val view = app.daynu.widget.carousel(ctx,7,goals,typography)
                .apply(ctx,android.widget.FrameLayout(ctx)) as android.widget.ViewFlipper
            assertEquals(9000,view.flipInterval)
            val title = view.currentView.findViewById<android.widget.TextView>(R.id.goal_title)
            assertEquals(longTitle,title.text)
            assertEquals(typography.titleLines,title.maxLines)
            assertTrue(view.currentView.contentDescription.contains(longTitle))
            view.showNext()
            assertEquals("Paseo",view.currentView.findViewById<android.widget.TextView>(R.id.goal_title).text)
        }
    }

    private fun assertMigration(version: Int) {
        val filename = "upgrade-$version.db"
        val path = ctx.getDatabasePath(filename)
        path.parentFile!!.mkdirs()
        val schema = JSONObject(requireNotNull(javaClass.classLoader!!.getResourceAsStream("app.daynu.data.DayDatabase/$version.json")).bufferedReader().readText()).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(path,null).use { old ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val entity = tables.getJSONObject(i)
                val table = entity.getString("tableName")
                fun expand(sql: String) = sql.replace("${'$'}{TABLE_NAME}",table)
                old.execSQL(expand(entity.getString("createSql")))
                val indexes = entity.optJSONArray("indices") ?: org.json.JSONArray()
                for (j in 0 until indexes.length()) old.execSQL(expand(indexes.getJSONObject(j).getString("createSql")))
            }
            val setup = schema.getJSONArray("setupQueries")
            for(i in 0 until setup.length()) old.execSQL(setup.getString(i))
            old.execSQL("INSERT INTO Day VALUES ('2026-11-21',100,200,0,0,0,'recuerdo')")
            old.execSQL("INSERT INTO Goal VALUES ('id','2026-11-21','Leer','hecho',110,120,1)")
            if (version >= 4) {
                old.execSQL("INSERT INTO Photo(id,day,goal,savedAt,note,legacyDay) VALUES ('photo',NULL,'id',NULL,'nota antigua','2026-11-21')")
                old.execSQL("INSERT INTO Photo(id,day,goal,savedAt,note,legacyDay) VALUES ('timed',NULL,'id',110,'nota reciente',NULL)")
                old.execSQL("INSERT INTO Preferences VALUES (1,'2026-11-21',1,0,0,'2026-11-21')")
            } else if (version == 3) {
                old.execSQL("INSERT INTO Photo VALUES ('photo',NULL,'id',NULL,'nota antigua')")
                old.execSQL("INSERT INTO Photo VALUES ('timed',NULL,'id',110,'nota reciente')")
            } else old.execSQL("INSERT INTO Photo VALUES ('photo',NULL,'id')")
            if (version >= 2) old.execSQL("INSERT INTO WidgetOption VALUES (7,1)")
            if (version >= 6) {
                old.execSQL("INSERT INTO CutRule VALUES (-9223372036854775808,240,'Europe/Madrid')")
                old.execSQL("UPDATE Preferences SET latestDay = '2026-12-02'")
                for (goal in migrationPeriods) {
                    old.execSQL("INSERT INTO PeriodGoal VALUES (?,?,?,?,?,?,?)",
                        arrayOf<Any>(goal.id, goal.kind, goal.start, goal.title, goal.unit, goal.target, goal.value))
                }
                val saved = Instant.parse("2026-12-02T13:00:00Z").toEpochMilli()
                for (id in listOf("duplicate1","duplicate2")) {
                    old.execSQL("INSERT INTO Photo(id,savedAt,periodGoal,note) VALUES ('$id',$saved,'weekly','Original')")
                }
                for ((id, date) in listOf("weekly-past" to "2026-11-24", "monthly-past" to "2026-11-18", "monthly" to "2026-12-02")) {
                    val capture = Instant.parse("${date}T13:00:00Z").toEpochMilli()
                    old.execSQL("INSERT INTO Photo(id,savedAt,periodGoal,note) VALUES (?,?,?,?)",
                        arrayOf<Any>("memory-$id", capture, id, "Nota $id"))
                }
                old.execSQL("INSERT INTO MonthCover VALUES ('2026-11')")
                old.execSQL("INSERT INTO Highlight VALUES ('2026-11',0,'duplicate1')")
            }
            old.version = version
        }
        val upgraded = Room.databaseBuilder(ctx,DayDatabase::class.java,filename).allowMainThreadQueries().build()
        try { runBlocking {
            assertEquals("Leer",upgraded.dao().goal("id")?.title)
            assertEquals("recuerdo",upgraded.dao().day(key)?.note)
            assertEquals(if (version >= 2) true else null,upgraded.dao().widgetTitles(7))
            val oldNote = if (version >= 3) "nota antigua" else ""
            assertEquals(Photo(id="photo",day=null,goal="id",legacyDay=key,note=oldNote),upgraded.dao().photo("photo"))
            if (version >= 3) assertEquals(Photo(id="timed",day=null,goal="id",savedAt=110,note="nota reciente"),upgraded.dao().photo("timed"))
            assertEquals(listOf(key),upgraded.dao().documentStreakDays(key))
            if (version >= 4) assertEquals(Preferences(latestDay=if (version >= 6) "2026-12-02" else key,showTitles=true,haptics=false,widgetTip=false,
                memoryPromptDismissedDay=key),upgraded.dao().prefs())
            if (version >= 6) {
                assertEquals(migrationPeriods.toSet(), upgraded.dao().periods().toSet())
                val duplicates = upgraded.dao().photosForPeriodDay("weekly","2026-12-02")
                assertEquals(setOf("duplicate1","duplicate2"),duplicates.map { it.id }.toSet())
                for ((id, date) in listOf("weekly-past" to "2026-11-24", "monthly-past" to "2026-11-18", "monthly" to "2026-12-02")) {
                    val photo = upgraded.dao().photosForPeriodDay(id, date).single()
                    assertEquals("Nota $id", photo.note)
                    assertEquals(Instant.parse("${date}T13:00:00Z").toEpochMilli(), photo.savedAt)
                }
                assertTrue(upgraded.dao().highlights().isEmpty())
                assertEquals(listOf(MonthCover("2026-11")),upgraded.dao().covers())
            }
        } } finally { upgraded.close() }
    }

    private val migrationPeriods = listOf(
        PeriodGoal("weekly-past", "Semana", "2026-11-23", "Leer antes", "páginas", 10, 9),
        PeriodGoal("weekly", "Semana", "2026-11-30", "Leer", "páginas", 10, 2),
        PeriodGoal("weekly-next", "Semana", "2026-12-07", "Leer después", "páginas", 10, 0),
        PeriodGoal("monthly-past", "Mes", "2026-11-01", "Caminar antes", "rutas", 5, 4),
        PeriodGoal("monthly", "Mes", "2026-12-01", "Caminar", "rutas", 5, 1),
        PeriodGoal("monthly-next", "Mes", "2027-01-01", "Caminar después", "rutas", 5, 0),
    )
}

