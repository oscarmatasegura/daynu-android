package app.daynu

import app.daynu.data.*
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class StoryIndexTest {
    @Test fun suggestionsPreferDistinctDaysAndChaptersOmitEmptyGaps() {
        val newest = "2026-11-28"
        val earlier = "2026-11-25"
        val previous = "2024-02-29"
        val goal = Goal(id="day-goal",day=newest,title="Pasear",status=DONE,created=0)
        val period = PeriodGoal(id="period",kind="Mes",start="2026-11-01",title="Lecturas",unit="",target=1,value=1)
        val photos = listOf(
            Photo(id="latest",day=null,goal=goal.id,savedAt=3),
            Photo(id="same-day",day=newest,goal=null,savedAt=2),
            Photo(id="earlier",day=earlier,goal=null,savedAt=1),
            Photo(id="period-photo",day=null,goal=null,periodGoal=period.id),
            Photo(id="old",day=previous,goal=null)
        )
        val model = Model(null,null,null,emptyList(),listOf(goal),listOf(period),photos,
            setOf(newest),PersonalProfile(),emptyList(),emptyList())
        val month = model.story.month(YearMonth.of(2026,11))
        assertEquals(listOf("latest","earlier","period-photo"),month.highlights.map { it.photo.id })
        assertEquals(period,month.highlights.last().period)
        assertEquals(newest,month.highlights.first().date)
        assertFalse(month.manual)
        assertEquals(listOf(YearMonth.of(2026,11),YearMonth.of(2024,2)),model.story.months)
        assertTrue(model.story.month(YearMonth.of(2025,1)).photos.isEmpty())
    }
}
