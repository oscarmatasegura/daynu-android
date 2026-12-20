package app.daynu.data

import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.LocalDate

data class PeriodCapture(val day: String, val openedAt: Long)

fun PeriodGoal.endDate(): LocalDate = LocalDate.parse(start).let {
    if (kind == "Semana") it.plusDays(6) else it.withDayOfMonth(it.lengthOfMonth())
}
internal fun PeriodGoal.contains(date: LocalDate) = date >= LocalDate.parse(start) && date <= endDate()
fun Photo.periodDate(period: PeriodGoal) = memoryDay ?: period.start

class AnchorPeriodMemories : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) = anchorPeriodMemories(db)
}

/** Legacy photos may share a day. Keep every row and reserve the occupied day for new writes. */
internal fun anchorPeriodMemories(db: SupportSQLiteDatabase) {
    val rules = db.query("SELECT fromDay, minute, zone FROM CutRule ORDER BY fromDay").use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(CutRule(cursor.getLong(0), cursor.getInt(1), cursor.getString(2)))
        }
    }
    if (rules.isEmpty()) return
    val calendar = DayCalendar(rules)
    val resolved = db.query("""
        SELECT Photo.id, Photo.savedAt, PeriodGoal.start, PeriodGoal.kind
        FROM Photo JOIN PeriodGoal ON Photo.periodGoal = PeriodGoal.id
        WHERE Photo.memoryDay IS NULL AND Photo.savedAt IS NOT NULL
    """.trimIndent()).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val start = LocalDate.parse(cursor.getString(2))
                val date = calendar.at(cursor.getLong(1)).date
                if (date >= start && periodStart(date, cursor.getString(3)) == start)
                    add(cursor.getString(0) to date.toString())
            }
        }
    }
    for ((id, date) in resolved) db.execSQL("UPDATE Photo SET memoryDay = ? WHERE id = ?", arrayOf(date, id))
    db.execSQL("""
        DELETE FROM Highlight WHERE EXISTS (
            SELECT 1 FROM Photo WHERE Photo.id = Highlight.photoId AND Photo.memoryDay IS NOT NULL
                AND substr(Photo.memoryDay, 1, 7) != Highlight.month
        )
    """.trimIndent())
}
