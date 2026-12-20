package app.daynu.data

import java.time.*

data class Span(val date: LocalDate, val start: Long, val end: Long) {
    val key get() = date.toString()
}

class DayCalendar(private val rules: List<CutRule>) {
    val zone: ZoneId = ZoneId.of(rules.first().zone)

    fun rule(date: LocalDate) = rules.last { it.fromDay <= date.toEpochDay() }

    fun boundary(date: LocalDate, minute: Int = rule(date).minute): Long {
        val local = date.atStartOfDay().plusMinutes(minute.toLong())
        val offsets = zone.rules.getValidOffsets(local)
        val instant = if (offsets.isEmpty()) zone.rules.getTransition(local).instant
            else local.toInstant(offsets.first())
        return instant.toEpochMilli()
    }

    fun span(date: LocalDate) = Span(date, boundary(date), boundary(date.plusDays(1)))

    fun at(millis: Long): Span {
        val civil = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        return span(if (millis < boundary(civil)) civil.minusDays(1) else civil)
    }

    fun change(now: Long, minute: Int): CutRule {
        require(minute in 0..1439)
        val next = at(now).date.plusDays(1)
        val date = if (boundary(next, minute) > now) next else next.plusDays(1)
        return CutRule(date.toEpochDay(), minute, zone.id)
    }
}

data class Progress(val done: Int, val pending: Int, val cancelled: Int, val removed: Int, val notDone: Int = 0) {
    val total get() = done + pending + cancelled + removed + notDone
    val complete get() = total > 0 && done == total
    val fraction get() = if (total == 0) 0f else done.toFloat() / total
    val label get() = when {
        total == 0 -> "Sin objetivos"
        cancelled + removed + notDone == 0 -> "$done de $total"
        else -> listOf(done to "hechos", pending to "pendientes", cancelled to "cancelados", removed to "retirados", notDone to "no realizados")
            .filter { it.first > 0 }.joinToString(" · ") { "${it.first} ${it.second}" }
    }
}

