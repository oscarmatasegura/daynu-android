package app.daynu.data

import java.time.YearMonth
import java.time.LocalDate

data class StoryPhoto(val photo: Photo, val date: String, val title: String, val period: PeriodGoal? = null)
data class MonthStory(
    val month: YearMonth, val activeDays: Int, val completed: Int, val documented: Int,
    val photos: List<StoryPhoto>, val highlights: List<StoryPhoto>, val manual: Boolean, val hasEntries: Boolean, val periods: List<PeriodGoal>
)

class StoryIndex(model: Model) {
    private val goals = model.goals.associateBy { it.id }
    private val periods = model.periods.associateBy { it.id }
    private val periodsByMonth = model.periods.filter { period ->
        period.start <= (model.prefs?.latestDay ?: model.span?.key.orEmpty())
    }.flatMap { period ->
        val start = YearMonth.from(LocalDate.parse(period.start)).toString()
        val end = YearMonth.from(period.endDate()).toString()
        listOf(start,end).distinct().map { it to period }
    }.groupBy({ it.first }, { it.second })
    private val manualMonths = model.covers.mapTo(mutableSetOf()) { it.month }
    private val selections = model.highlights.groupBy { it.month }
    private val activity = model.goals.filter { it.status == DONE }.groupBy { it.day.take(7) }
    private val documented = model.streakDays.groupingBy { it.take(7) }.eachCount()
    private val recorded = model.days.mapTo(mutableSetOf()) { it.date.take(7) }
    private val photos = model.photos.mapNotNull { photo ->
        val goal = goals[photo.goal]
        val period = periods[photo.periodGoal]
        val date = photo.day ?: goal?.day ?: period?.let(photo::periodDate) ?: return@mapNotNull null
        StoryPhoto(photo, date, goal?.title ?: period?.title ?: "Foto de la jornada", period)
    }.sortedWith(compareByDescending<StoryPhoto> { it.date }.thenByDescending { it.photo.savedAt }.thenBy { it.photo.id })
    private val byMonth = photos.groupBy { it.date.take(7) }
    private val periodPhotosByDay = photos.filter { it.period != null && it.photo.memoryDay != null }.groupBy { it.date }
    fun periodPhotosOn(date: String) = periodPhotosByDay[date].orEmpty()
    val months = (recorded + byMonth.keys + manualMonths + periodsByMonth.keys).sortedDescending().map(YearMonth::parse)

    fun month(month: YearMonth): MonthStory {
        val key = month.toString()
        val items = byMonth[key].orEmpty()
        val done = activity[key].orEmpty()
        val manual = key in manualMonths
        val cover = if (manual) {
            val byId = items.associateBy { it.photo.id }
            selections[key].orEmpty().sortedBy(Highlight::position).mapNotNull { byId[it.photoId] }
        } else {
            val differentDays = items.distinctBy { it.date }.take(3)
            (differentDays + items.asSequence().filterNot { it in differentDays }.take(3 - differentDays.size)).take(3)
        }
        val monthlyPeriods = periodsByMonth[key].orEmpty()
        return MonthStory(month, done.map { it.day }.distinct().size, done.size, documented[key] ?: 0,
            items, cover, manual, key in recorded || items.isNotEmpty() || monthlyPeriods.isNotEmpty(), monthlyPeriods)
    }
}
