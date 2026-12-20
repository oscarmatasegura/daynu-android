package app.daynu.data

import androidx.room.*
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()
const val PENDING = "pendiente"
const val DONE = "hecho"
const val NOT_DONE = "no_realizado"
const val CANCELLED = "cancelado"

@Entity
data class CutRule(@PrimaryKey val fromDay: Long, val minute: Int, val zone: String)

@Entity
data class Preferences(@PrimaryKey val id: Int = 1, val latestDay: String, val showTitles: Boolean = false,
    val haptics: Boolean = true, val widgetTip: Boolean = true, val memoryPromptDismissedDay: String? = null)

@Entity
data class Day(@PrimaryKey val date: String, val start: Long, val end: Long, val removed: Int = 0,
    val celebrated: Boolean = false, val edited: Boolean = false, val note: String = "")

@Entity(foreignKeys = [ForeignKey(entity = Day::class, parentColumns = ["date"], childColumns = ["day"])],
    indices = [Index("day")])
data class Goal(@PrimaryKey val id: String = newId(), val day: String, val title: String,
    val status: String = PENDING, val created: Long, val finished: Long? = null, val revision: Long = 0)

@Entity(indices = [Index("start")])
data class PeriodGoal(@PrimaryKey val id: String = newId(), val kind: String, val start: String,
    val title: String, val unit: String, val target: Int, val value: Int = 0) {
    val complete get() = value >= target
}

@Entity(foreignKeys = [
    ForeignKey(entity = Day::class, parentColumns = ["date"], childColumns = ["day"]),
    ForeignKey(entity = Goal::class, parentColumns = ["id"], childColumns = ["goal"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = PeriodGoal::class, parentColumns = ["id"], childColumns = ["periodGoal"], onDelete = ForeignKey.CASCADE)
], indices = [Index("day"), Index("goal"), Index(value = ["periodGoal", "memoryDay"])])
data class Photo(@PrimaryKey val id: String = newId(), val day: String?, val goal: String?,
    val savedAt: Long? = null, @ColumnInfo(defaultValue = "''") val note: String = "",
    val legacyDay: String? = null, val periodGoal: String? = null, val memoryDay: String? = null)

@Entity
data class WidgetOption(@PrimaryKey val instance: Int, val titles: Boolean)

@Entity
data class PersonalProfile(@PrimaryKey val id: Int = 1, val name: String = "", val bio: String = "",
    val avatar: String = "")

@Entity
data class MonthCover(@PrimaryKey val month: String)

@Entity(primaryKeys = ["month", "position"], foreignKeys = [
    ForeignKey(entity = MonthCover::class, parentColumns = ["month"], childColumns = ["month"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = Photo::class, parentColumns = ["id"], childColumns = ["photoId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("photoId", unique = true)])
data class Highlight(val month: String, val position: Int, val photoId: String)

/**
 * Soft recurring daily routine (P1 D+1 retention).
 * [daysMask] is a 7-bit Monday..Sunday mask (bit 0 = Monday .. bit 6 = Sunday; 127 = every day).
 * Skipping a routine on a given day records a [RoutineSkip] with zero penalty and zero retroactive backlog.
 */
@Entity
data class Routine(
    @PrimaryKey val id: String = newId(),
    val title: String,
    val daysMask: Int = 127,
    val active: Boolean = true,
    val createdAt: Long = 0L
) {
    fun appliesOn(date: java.time.LocalDate): Boolean {
        if (!active) return false
        val bit = 1 shl (date.dayOfWeek.value - 1)
        return (daysMask and bit) != 0
    }
}

@Entity(
    primaryKeys = ["routineId", "day"],
    foreignKeys = [
        ForeignKey(entity = Routine::class, parentColumns = ["id"], childColumns = ["routineId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("day")]
)
data class RoutineSkip(val routineId: String, val day: String)

@Dao
interface DayDao {
    @Query("SELECT * FROM PersonalProfile WHERE id = 1") suspend fun profile(): PersonalProfile?
    @Upsert suspend fun put(profile: PersonalProfile)
    @Query("SELECT * FROM MonthCover") suspend fun covers(): List<MonthCover>
    @Query("SELECT * FROM Highlight ORDER BY month, position") suspend fun highlights(): List<Highlight>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(cover: MonthCover)
    @Insert suspend fun add(highlights: List<Highlight>)
    @Query("DELETE FROM Highlight WHERE month = :month") suspend fun clearHighlights(month: String)
    @Query("DELETE FROM Highlight WHERE photoId IN (SELECT id FROM Photo WHERE goal = :goal)")
    suspend fun clearHighlightsForGoal(goal: String)
    @Query("SELECT titles FROM WidgetOption WHERE instance = :instance") suspend fun widgetTitles(instance: Int): Boolean?
    @Upsert suspend fun put(option: WidgetOption)
    @Query("DELETE FROM WidgetOption WHERE instance = :instance") suspend fun deleteWidget(instance: Int)
    @Query("SELECT * FROM CutRule ORDER BY fromDay") suspend fun rules(): List<CutRule>
    @Query("DELETE FROM CutRule WHERE fromDay > :day") suspend fun clearPendingRules(day: Long)
    @Insert suspend fun addRule(rule: CutRule)
    @Query("SELECT * FROM Preferences WHERE id = 1") suspend fun prefs(): Preferences?
    @Upsert suspend fun put(prefs: Preferences)
    @Query("SELECT * FROM Day WHERE date = :date") suspend fun day(date: String): Day?
    @Query("SELECT * FROM Day ORDER BY date DESC") suspend fun days(): List<Day>
    @Upsert suspend fun put(day: Day)
    @Query("SELECT * FROM Goal ORDER BY created, id") suspend fun goals(): List<Goal>
    @Query("SELECT * FROM Goal WHERE day = :day ORDER BY created, id") suspend fun goals(day: String): List<Goal>
    @Query("SELECT * FROM Goal WHERE id = :id") suspend fun goal(id: String): Goal?
    @Upsert suspend fun put(goal: Goal)
    @Delete suspend fun delete(goal: Goal)
    @Query("SELECT * FROM PeriodGoal ORDER BY start DESC, rowid") suspend fun periods(): List<PeriodGoal>
    @Query("SELECT * FROM PeriodGoal WHERE id = :id") suspend fun period(id: String): PeriodGoal?
    @Upsert suspend fun put(period: PeriodGoal)
    @Query("""
        SELECT DISTINCT Goal.day FROM Goal JOIN Day ON Day.date = Goal.day
        WHERE Goal.day <= :through AND Goal.status = 'hecho'
          AND Goal.finished >= Day.start AND Goal.finished < Day.end
          AND EXISTS (
              SELECT 1 FROM Photo WHERE Photo.goal = Goal.id
                AND ((Photo.savedAt >= Day.start AND Photo.savedAt < Day.end)
                  OR (Photo.savedAt IS NULL AND Photo.legacyDay = Day.date))
          )
    """)
    suspend fun documentStreakDays(through: String): List<String>
    @Query("SELECT * FROM Photo WHERE periodGoal = :id")
    suspend fun photosForPeriod(id: String): List<Photo>
    @Query("SELECT * FROM Photo WHERE goal = :goal") suspend fun photosForGoal(goal: String): List<Photo>
    @Query("SELECT * FROM Photo WHERE id = :id") suspend fun photo(id: String): Photo?
    @Query("SELECT * FROM Photo") suspend fun photos(): List<Photo>
    @Query("SELECT * FROM Photo WHERE periodGoal = :goal AND memoryDay = :day")
    suspend fun photosForPeriodDay(goal: String, day: String): List<Photo>
    @Query("UPDATE Highlight SET photoId = :replacement WHERE photoId = :old")
    suspend fun replaceHighlight(old: String, replacement: String)
    @Update suspend fun update(photo: Photo)
    @Insert suspend fun add(photo: Photo)
    @Delete suspend fun delete(period: PeriodGoal)
    @Delete suspend fun delete(photo: Photo)
    @Query("SELECT * FROM Routine ORDER BY createdAt, id") suspend fun routines(): List<Routine>
    @Query("SELECT * FROM Routine WHERE id = :id") suspend fun routine(id: String): Routine?
    @Upsert suspend fun put(routine: Routine)
    @Delete suspend fun delete(routine: Routine)
    @Query("SELECT * FROM RoutineSkip ORDER BY day DESC, routineId") suspend fun routineSkips(): List<RoutineSkip>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(skip: RoutineSkip)
    @Delete suspend fun delete(skip: RoutineSkip)
}
internal const val ANCHOR_LEGACY_PHOTOS = """
    UPDATE Photo SET legacyDay = (SELECT Goal.day FROM Goal WHERE Goal.id = Photo.goal)
    WHERE savedAt IS NULL
"""

class AnchorLegacyPhotos : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        db.execSQL(ANCHOR_LEGACY_PHOTOS)
    }
}

@Database(entities = [CutRule::class, Preferences::class, Day::class, Goal::class, PeriodGoal::class, Photo::class, WidgetOption::class, PersonalProfile::class, MonthCover::class, Highlight::class, Routine::class, RoutineSkip::class],
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4, spec = AnchorLegacyPhotos::class),
        AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7, spec = AnchorPeriodMemories::class),
        AutoMigration(from = 7, to = 8)], version = 8, exportSchema = true)
abstract class DayDatabase : RoomDatabase() { abstract fun dao(): DayDao }

fun progress(day: Day?, goals: List<Goal>) = Progress(goals.count { it.status == DONE },
    goals.count { it.status == PENDING }, goals.count { it.status == CANCELLED }, day?.removed ?: 0, goals.count { it.status == NOT_DONE })

