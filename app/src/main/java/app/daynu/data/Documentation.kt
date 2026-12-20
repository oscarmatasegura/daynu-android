package app.daynu.data

import java.time.LocalDate

data class Streak(val days: Int = 0, val todayDocumented: Boolean = false) {
    val label get() = if (days == 1) "1 día de racha" else "$days días de racha"
}

fun streak(today: LocalDate, documented: Set<String>): Streak {
    val countedToday = today.toString() in documented
    var day = if (countedToday) today else today.minusDays(1)
    var length = 0
    while (day.toString() in documented) {
        length++
        day = day.minusDays(1)
    }
    return Streak(length, countedToday)
}

fun longestStreak(documented: Set<String>): Int {
    if (documented.isEmpty()) return 0
    val dates = documented.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.sorted()
    if (dates.isEmpty()) return 0
    var best = 1
    var current = 1
    for (i in 1 until dates.size) {
        if (dates[i] == dates[i - 1].plusDays(1)) {
            current++
            if (current > best) best = current
        } else if (dates[i] != dates[i - 1]) {
            current = 1
        }
    }
    return best
}
