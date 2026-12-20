package app.daynu.data

import app.daynu.R
import androidx.room.withTransaction
import java.time.*
import java.time.temporal.TemporalAdjusters

data class Model(val prefs: Preferences?, val calendar: DayCalendar?, val span: Span?, val days: List<Day>,
    val goals: List<Goal>, val periods: List<PeriodGoal>, val photos: List<Photo>,
    val streakDays: Set<String>, val profile: PersonalProfile, val covers: List<MonthCover>,
    val highlights: List<Highlight>, val routines: List<Routine> = emptyList(),
    val routineSkips: List<RoutineSkip> = emptyList()) {
    val locked get() = span != null && prefs != null && span.key < prefs.latestDay
    private val goalsByDay by lazy { goals.groupBy { it.day } }
    private val daysByDate by lazy { days.associateBy { it.date } }
    private val skippedByDay by lazy { routineSkips.groupBy({ it.day }, { it.routineId }).mapValues { it.value.toSet() } }
    fun goals(date: String) = goalsByDay[date].orEmpty()
    fun day(date: String) = daysByDate[date]
    fun dueRoutines(date: String): List<Routine> {
        val localDate = runCatching { LocalDate.parse(date) }.getOrNull() ?: return emptyList()
        val skipped = skippedByDay[date].orEmpty()
        val existingTitles = goals(date).mapTo(mutableSetOf()) { it.title.trim().lowercase() }
        return routines.filter { routine ->
            routine.appliesOn(localDate) &&
                routine.id !in skipped &&
                routine.title.trim().lowercase() !in existingTitles
        }
    }
    private val photosByGoal by lazy { photos.filter { it.goal != null }.groupBy { it.goal } }
    private val dayPhotos by lazy { photos.filter { it.day != null }.groupBy { it.day } }
    fun goalPhotos(id: String) = photosByGoal[id].orEmpty()
    private val periodPhotos by lazy { photos.filter { it.periodGoal != null }.groupBy { it.periodGoal } }
    fun periodPhotos(id: String) = periodPhotos[id].orEmpty()
    fun photosOn(date: String) = dayPhotos[date].orEmpty()
    val documentedDays by lazy {
        val goalDays = goals.associate { it.id to it.day }
        buildSet {
            days.filter { it.note.isNotBlank() }.forEach { add(it.date) }
            photos.mapNotNullTo(this) { photo -> photo.day ?: goalDays[photo.goal] ?: photo.memoryDay }
        }
    }
    internal var previousStory: Lazy<StoryIndex>? = null
    internal val storyIndex: Lazy<StoryIndex> = lazy { previousStory?.value ?: StoryIndex(this) }
    val story by storyIndex
    val activeDays by lazy { goals.asSequence().filter { it.status == DONE }.map { it.day }.toSet().size }
    val completedGoals by lazy { goals.count { it.status == DONE } }
    val streak by lazy { span?.let { streak(it.date, streakDays) } ?: Streak() }
    val bestStreak by lazy { maxOf(streak.days, longestStreak(streakDays)) }
    fun score(date: String) = progress(day(date), goals(date))
}

fun periodStart(date: LocalDate, kind: String): LocalDate =
    if (kind == "Semana") date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) else date.withDayOfMonth(1)

class Repository(val db: DayDatabase, val clock: Clock = Clock.systemUTC()) {
    val dao = db.dao()
    suspend fun setup(minute: Int, zone: ZoneId) = db.withTransaction {
        if (dao.prefs() == null) {
            require(minute in 0..1439)
            val first = CutRule(Long.MIN_VALUE, minute, zone.id)
            dao.addRule(first)
            dao.put(Preferences(latestDay = DayCalendar(listOf(first)).at(clock.millis()).key))
        }
    }

    private suspend fun current(now: Long = clock.millis()): Pair<DayCalendar, Span> {
        val calendar = DayCalendar(dao.rules())
        val span = calendar.at(now)
        val prefs = requireNotNull(dao.prefs())
        if (span.key > prefs.latestDay) dao.put(prefs.copy(latestDay = span.key))
        return calendar to span
    }

    suspend fun read(previous: Model? = null, changed: Set<String> = emptySet()): Model = db.withTransaction {
        val current = if (dao.prefs() != null) current() else null
        Model(dao.prefs(), current?.first, current?.second,
            previous?.days?.takeUnless { "Day" in changed } ?: dao.days(),
            previous?.goals?.takeUnless { "Goal" in changed } ?: dao.goals(),
            previous?.periods?.takeUnless { "PeriodGoal" in changed } ?: dao.periods(),
            previous?.photos?.takeUnless { "Photo" in changed } ?: dao.photos(),
            if (current != null) {
                previous?.streakDays?.takeIf { previous.span?.key == current.second.key &&
                    changed.none { it == "Goal" || it == "Photo" || it == "Day" } }
                    ?: dao.documentStreakDays(current.second.key).toSet()
            } else emptySet(),
            if (previous != null && "PersonalProfile" !in changed) previous.profile else dao.profile() ?: PersonalProfile(),
            previous?.covers?.takeUnless { "MonthCover" in changed } ?: dao.covers(),
            previous?.highlights?.takeUnless { "Highlight" in changed } ?: dao.highlights(),
            previous?.routines?.takeUnless { "Routine" in changed } ?: dao.routines(),
            previous?.routineSkips?.takeUnless { "RoutineSkip" in changed } ?: dao.routineSkips()).also { model ->
            if (previous != null && changed.none { it in setOf("Day", "Goal", "Photo", "PeriodGoal", "MonthCover", "Highlight") } &&
                previous.streakDays == model.streakDays && previous.prefs?.latestDay == model.prefs?.latestDay &&
                previous.storyIndex.isInitialized()) {
                model.previousStory = previous.storyIndex
            }
        }
    }

    suspend fun reminderDay(): app.daynu.reminders.ReminderDay? = db.withTransaction {
        if (dao.prefs() == null) return@withTransaction null
        val (_, span) = current()
        app.daynu.reminders.ReminderDay(span, dao.goals(span.key), dao.day(span.key)?.removed ?: 0,
            open = span.key == dao.prefs()?.latestDay)
    }

    suspend fun dayCalendar(): DayCalendar? = db.withTransaction {
        if (dao.prefs() == null) return@withTransaction null
        val rules = dao.rules()
        if (rules.isEmpty()) null else DayCalendar(rules)
    }

    suspend fun widgetData(instance: Int = -1): WidgetData = db.withTransaction {
        if (dao.prefs() == null) return@withTransaction WidgetData()
        val (_, span) = current()
        val prefs = requireNotNull(dao.prefs())
        val goals = dao.goals(span.key)
        WidgetData(span, progress(dao.day(span.key), goals),
            streak(span.date, dao.documentStreakDays(span.key).toSet()),
            if ((dao.widgetTitles(instance) ?: prefs.showTitles) && span.key >= prefs.latestDay) goals.filter { it.status == PENDING } else emptyList(),
            open = span.key >= prefs.latestDay)
    }

    suspend fun cut(minute: Int, expected: CutRule) = db.withTransaction {
        val (calendar, span) = current()
        check(span.key == dao.prefs()?.latestDay) { failWithMessage(R.string.error_clock) }
        val rule = calendar.change(clock.millis(), minute)
        check(rule == expected) { failWithMessage(R.string.error_day_hour) }
        dao.clearPendingRules(span.date.toEpochDay())
        dao.addRule(rule)
        dao.day(span.key)?.let {
            val end = DayCalendar(dao.rules()).span(span.date).end
            dao.put(it.copy(end = end))
        }
    }

    suspend fun saveProfile(name: String, bio: String, avatar: AvatarStyle) = db.withTransaction {
        check(dao.prefs() != null)
        dao.put(PersonalProfile(name = name.trim().take(40), bio = bio.trim().take(120), avatar = avatar.encode()))
    }

    suspend fun saveHighlights(month: YearMonth, ids: List<String>) = db.withTransaction {
        require(ids.size <= 3 && ids.toSet().size == ids.size)
        val key = month.toString()
        for (id in ids) {
            val photo = requireNotNull(dao.photo(id)) { failWithMessage(R.string.error_old_photo) }
            val date = photo.day ?: photo.goal?.let { dao.goal(it)?.day }
                ?: photo.periodGoal?.let { id -> dao.period(id)?.let { photo.periodDate(it) } }
            require(date?.take(7) == key) { failWithMessage(R.string.error_photo_month) }
        }
        dao.add(MonthCover(key))
        dao.clearHighlights(key)
        dao.add(ids.mapIndexed { position, id -> Highlight(key, position, id) })
    }

    suspend fun preferences(change: (Preferences) -> Preferences) = db.withTransaction {
        val previous = requireNotNull(dao.prefs())
        val next = change(previous)
        dao.put(next)
    }

    private suspend fun writable(date: String, history: Boolean, now: Long = clock.millis()): Day {
        val (calendar, span) = current(now)
        val latest = requireNotNull(dao.prefs()).latestDay
        check(if (history) date < latest else date == span.key && date == latest) {
            failWithMessage(R.string.error_day_date)
        }
        val range = calendar.span(LocalDate.parse(date))
        val day = dao.day(date) ?: Day(date, range.start, range.end)
        val result = if (history) day.copy(edited = true) else day
        dao.put(result)
        return result
    }

    suspend fun add(date: String, title: String, done: Boolean, history: Boolean = false): Boolean = db.withTransaction {
        val now = clock.millis()
        val day = writable(date, history, now)
        dao.put(Goal(day = date, title = clean(title), created = now,
            status = if (done) DONE else if (history) NOT_DONE else PENDING, finished = if (done && !history) now else null))
        done && celebrate(day, history)
    }

    private suspend fun celebrate(day: Day, history: Boolean): Boolean {
        if (history || day.celebrated || !progress(day, dao.goals(day.date)).complete) return false
        dao.put(day.copy(celebrated = true))
        return true
    }

    private fun clean(title: String) = title.trim().also { require(it.isNotEmpty() && it.length <= 200) { failWithMessage(R.string.error_goal_title) } }

    suspend fun edit(original: Goal, title: String, status: String, history: Boolean = false,
        destination: String = original.day): Boolean = db.withTransaction {
        require(status in listOf(PENDING, DONE, CANCELLED) || (history && status == NOT_DONE))
        val now = clock.millis()
        val day = writable(original.day, history, now)
        check(dao.goal(original.id) == original) { failWithMessage(R.string.error_changed_goal) }
        var historicalTarget = history
        if (destination != original.day) {
            check(history)
            val active = current(now).second
            val today = destination == active.key && destination == dao.prefs()?.latestDay
            historicalTarget = !today
            val targetDay = writable(destination, history = historicalTarget, now = now)
            dao.put(targetDay.copy(edited = true))
            if (destination.take(7) != original.day.take(7)) dao.clearHighlightsForGoal(original.id)
        }
        val performed = when {
            status != DONE -> null
            original.status == DONE && destination == original.day -> original.finished
            history -> null
            else -> now
        }
        val correctedStatus = when {
            historicalTarget && status == PENDING && (original.status != PENDING || destination != original.day) -> NOT_DONE
            !historicalTarget && status == NOT_DONE -> PENDING
            else -> status
        }
        dao.put(original.copy(day = destination, title = clean(title), status = correctedStatus,
            revision = original.revision + 1, finished = performed))
        status == DONE && original.status != DONE && celebrate(day, history)
    }

    suspend fun markFromWidget(day: String, id: String, revision: Long, instance: Int = -1) = db.withTransaction {
        if ((dao.widgetTitles(instance) ?: dao.prefs()?.showTitles) != true) return@withTransaction false
        val now = clock.millis()
        val (_, span) = current(now)
        if (span.key != day || dao.prefs()?.latestDay != day) return@withTransaction false
        val goal = dao.goal(id) ?: return@withTransaction false
        if (goal.day != day || goal.revision != revision || goal.status != PENDING) return@withTransaction false
        dao.put(goal.copy(status = DONE, revision = goal.revision + 1, finished = now))
        celebrate(requireNotNull(dao.day(day)), history = false)
        true
    }

    suspend fun remove(goal: Goal, history: Boolean): Removal = db.withTransaction {
        val day = writable(goal.day, history)
        check(dao.goal(goal.id) == goal) { failWithMessage(R.string.error_changed_goal) }
        val photos = dao.photosForGoal(goal.id)
        val ids = photos.mapTo(mutableSetOf()) { it.id }
        val highlights = if (ids.isEmpty()) emptyList() else dao.highlights().filter { it.photoId in ids }
        dao.delete(goal)
        dao.put(day.copy(removed = day.removed + 1))
        Removal(goal, photos, history, highlights)
    }

    suspend fun undoRemoval(removal: Removal) = db.withTransaction {
        val goal = removal.goal
        val day = writable(goal.day, removal.history)
        check(dao.goal(goal.id) == null && day.removed > 0)
        dao.put(day.copy(removed = day.removed - 1))
        dao.put(goal.copy(revision = goal.revision + 1))
        removal.photos.forEach { dao.add(it) }
        if (removal.highlights.isNotEmpty()) {
            val occupied = dao.highlights().mapTo(mutableSetOf()) { it.month to it.position }
            dao.add(removal.highlights.filterNot { (it.month to it.position) in occupied })
        }
    }

    suspend fun note(date: String, text: String, history: Boolean) = db.withTransaction {
        val day = writable(date, history)
        dao.put(day.copy(note = text.take(2000)))
    }

    suspend fun addPhoto(photo: Photo, selectedDay: String) = db.withTransaction {
        val now = clock.millis()
        current(now)
        val latest = requireNotNull(dao.prefs()).latestDay
        require(photo.periodGoal == null && photo.memoryDay == null)
        require(if (photo.goal != null) dao.goal(photo.goal)?.day == selectedDay && photo.day == null
            else photo.day == selectedDay) { "El objetivo ya no pertenece a esa jornada." }
        // Keep the target selected before opening the camera or picker, even if the cut has passed.
        writable(selectedDay, history = selectedDay < latest, now = now)
        dao.add(photo)
    }

    suspend fun startPeriodCapture(id: String): PeriodCapture = db.withTransaction {
        val now = clock.millis()
        val (_, span) = current(now)
        val period = requireNotNull(dao.period(id)) { failWithMessage(R.string.error_period_unavailable) }
        check(span.key == dao.prefs()?.latestDay && period.contains(span.date)) { failWithMessage(R.string.error_period_inactive) }
        PeriodCapture(span.key, now)
    }

    suspend fun addPeriodPhoto(photo: Photo, capture: PeriodCapture, replace: String? = null): Unit = db.withTransaction {
        require(photo.day == null && photo.goal == null && photo.legacyDay == null && photo.memoryDay == null)
        val id = requireNotNull(photo.periodGoal)
        val period = requireNotNull(dao.period(id)) { failWithMessage(R.string.error_period_unavailable) }
        val now = clock.millis()
        val (calendar, currentSpan) = current(now)
        val picked = calendar.at(capture.openedAt)
        check(capture.openedAt <= now && currentSpan.key == dao.prefs()?.latestDay &&
            picked.key == capture.day && period.contains(picked.date)) { failWithMessage(R.string.error_memory_date) }
        val existing = dao.photosForPeriodDay(id, capture.day)
        val original = if (replace == null) {
            check(existing.isEmpty()) { failWithMessage(R.string.error_memory_exists) }
            null
        } else requireNotNull(existing.find { it.id == replace }) { failWithMessage(R.string.error_changed_memory) }
        dao.add(photo.copy(memoryDay = capture.day))
        if (original != null) {
            dao.replaceHighlight(original.id, photo.id)
            dao.delete(original)
        }
    }

    suspend fun editPeriodPhotoNote(id: String, note: String) = db.withTransaction {
        val photo = requireNotNull(dao.photo(id)) { failWithMessage(R.string.error_missing_memory) }
        require(photo.periodGoal != null)
        dao.update(photo.copy(note = note.trim().take(2000)))
    }

    suspend fun removePeriodPhoto(photo: Photo) = db.withTransaction {
        require(photo.periodGoal != null && dao.photo(photo.id) == photo)
        dao.delete(photo)
    }

    suspend fun addPeriod(kind: String, title: String, unit: String, target: Int, scheduledStart: LocalDate? = null) = db.withTransaction {
        require(kind in listOf("Semana", "Mes") && target in 1..99999)
        val date = current().second.date
        check(date.toString() == dao.prefs()?.latestDay)
        val activeStart = periodStart(date, kind)
        val start = scheduledStart?.let { validateFuturePeriod(it, kind, activeStart) } ?: activeStart
        dao.put(PeriodGoal(kind = kind, start = start.toString(),
            title = clean(title), unit = unit.trim().take(32), target = target))
    }

    suspend fun revisePeriod(original: PeriodGoal, title: String, target: Int, value: Int,
        delete: Boolean = false, scheduledStart: LocalDate? = null, unit: String = original.unit) = db.withTransaction {
        val date = current().second.date
        val activeStart = periodStart(date, original.kind)
        val originalStart = LocalDate.parse(original.start)
        check(date.toString() == dao.prefs()?.latestDay && originalStart >= activeStart) { failWithMessage(R.string.error_period_ended) }
        val nextStart = if (scheduledStart != null) {
            check(originalStart > activeStart) { failWithMessage(R.string.error_period_activated) }
            validateFuturePeriod(scheduledStart, original.kind, activeStart)
        } else originalStart
        if (!delete && originalStart > activeStart) {
            require(value == original.value) { failWithMessage(R.string.error_progress_period) }
            if (nextStart != originalStart) {
                check(dao.photosForPeriod(original.id).isEmpty()) { failWithMessage(R.string.error_period_with_memories) }
            }
        }
        check(dao.period(original.id) == original) { failWithMessage(R.string.error_period_changed) }
        require(target in 1..99999 && value in 0..target)
        if (delete) {
            val photos = dao.photosForPeriod(original.id)
            dao.delete(original)
            photos
        } else {
            dao.put(original.copy(start = nextStart.toString(), title = clean(title), target = target, value = value, unit = unit.trim().take(32)))
            emptyList()
        }
    }

    private fun validateFuturePeriod(start: LocalDate, kind: String, activeStart: LocalDate): LocalDate {
        require(start == periodStart(start, kind) && start > activeStart) { failWithMessage(R.string.error_future_period) }
        return start
    }

    suspend fun removePhoto(photo: Photo, date: String, history: Boolean) = db.withTransaction {
        writable(date, history)
        require(photo.periodGoal == null && (photo.day == date || photo.goal?.let { dao.goal(it)?.day } == date))
        dao.delete(photo)
    }

    suspend fun step(id: String, amount: Int) = db.withTransaction {
        val goal = requireNotNull(dao.period(id))
        val date = current().second.date
        check(date.toString() == dao.prefs()?.latestDay && goal.start == periodStart(date, goal.kind).toString()) { failWithMessage(R.string.error_period_ended) }
        dao.put(goal.copy(value = (goal.value + amount).coerceIn(0, goal.target)))
    }

    suspend fun addRoutine(title: String, daysMask: Int = 127): Routine = db.withTransaction {
        require(daysMask in 1..127)
        val routine = Routine(title = clean(title), daysMask = daysMask, active = true, createdAt = clock.millis())
        dao.put(routine)
        routine
    }

    suspend fun updateRoutine(routine: Routine, title: String, daysMask: Int, active: Boolean) = db.withTransaction {
        require(daysMask in 1..127)
        check(dao.routine(routine.id) != null)
        dao.put(routine.copy(title = clean(title), daysMask = daysMask, active = active))
    }

    suspend fun deleteRoutine(routine: Routine) = db.withTransaction {
        dao.delete(routine)
    }

    /**
     * Skips [routineId] for logical [day] with zero penalty, zero removal counter increment,
     * and zero retroactive accumulation on future or missed days.
     */
    suspend fun skipRoutineForDay(routineId: String, day: String) = db.withTransaction {
        LocalDate.parse(day)
        check(dao.routine(routineId) != null)
        dao.add(RoutineSkip(routineId, day))
    }

    /**
     * Materializes a due routine into a standard [Goal] for the current logical day.
     * Returns true if completing it triggered a full-day celebration.
     */
    suspend fun acceptRoutineForDay(routine: Routine, date: String, doneNow: Boolean): Boolean =
        add(date, routine.title, done = doneNow, history = false)
}
data class Removal(val goal: Goal, val photos: List<Photo>, val history: Boolean, val highlights: List<Highlight>)
data class WidgetData(val span: Span? = null, val progress: Progress = Progress(0,0,0,0), val streak: Streak = Streak(), val pending: List<Goal> = emptyList(), val open: Boolean = false)

