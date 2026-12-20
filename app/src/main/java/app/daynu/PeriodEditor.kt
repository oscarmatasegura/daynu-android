package app.daynu

import androidx.compose.ui.res.stringResource
import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.daynu.data.PeriodGoal
import app.daynu.data.endDate
import app.daynu.data.periodStart
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun PeriodEditor(goal: PeriodGoal, hasPhotos: Boolean, currentStart: LocalDate, close: () -> Unit,
    save: (String, Int, Int, Boolean, LocalDate?, String) -> Unit) {
    val start = LocalDate.parse(goal.start)
    val upcoming = start > currentStart
    var title by rememberSaveable(goal.id) { mutableStateOf(goal.title) }
    var target by rememberSaveable(goal.id) { mutableStateOf(goal.target.toString()) }
    var value by rememberSaveable(goal.id) { mutableStateOf(goal.value.toString()) }
    var unit by rememberSaveable(goal.id) { mutableStateOf(goal.unit) }
    var selectedStart by rememberSaveable(goal.id) { mutableStateOf(goal.start) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val max = target.toIntOrNull() ?: 0
    val count = value.toIntOrNull() ?: -1
    val scheduled = LocalDate.parse(selectedStart).takeIf { upcoming }
    AlertDialog(onDismissRequest = close, title = { Text(if (deleting) stringResource(R.string.period_confirm_remove) else stringResource(R.string.goals_edit)) },
        text = { if (deleting) Text(
            if (hasPhotos) stringResource(R.string.period_remove_with_photos, goal.title) else goal.title
        ) else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it.take(200) }, label = { Text(stringResource(R.string.goals_title)) })
            OutlinedTextField(target, { target = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.goals_target)) })
            if (upcoming) {
                OutlinedTextField(unit, { unit = it.take(32) }, label = { Text(stringResource(R.string.goals_unit)) })
                if (!hasPhotos) FuturePeriodPicker(goal.kind, currentStart, scheduled) {
                    selectedStart = it.toString()
                }
            } else {
                OutlinedTextField(value, { value = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.goals_progress)) })
            }
            TextButton(onClick = { deleting = true }) { Text(stringResource(R.string.goals_remove)) }
        } },
        confirmButton = { TextButton(enabled = deleting || title.isNotBlank() && max > 0 && count in 0..max &&
            (scheduled == null || scheduled > currentStart),
            onClick = {
                if (deleting) save(goal.title, goal.target, goal.value, true, start.takeIf { upcoming }, goal.unit)
                else save(title, max, count, false, scheduled, unit)
            }) {
            Text(if (deleting) stringResource(R.string.common_delete) else stringResource(R.string.common_save))
        } }, dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.common_back)) } })
}

internal fun periodRangeLabel(context: android.content.Context, start: LocalDate, kind: String): String {
    val end = if (kind == "Semana") start.plusDays(6) else start.withDayOfMonth(start.lengthOfMonth())
    val style = java.time.format.FormatStyle.MEDIUM
    return context.getString(R.string.localized_range, localizedDate(context, start, style), localizedDate(context, end, style))
}

@Composable
internal fun FuturePeriodPicker(kind: String, currentStart: LocalDate, selected: LocalDate?, onSelect: (LocalDate) -> Unit) {
    val context = LocalContext.current
    val first = if (kind == "Semana") currentStart.plusWeeks(1) else currentStart.plusMonths(1)
    OutlinedButton(
        onClick = {
            val initial = selected?.coerceAtLeast(first) ?: first
            DatePickerDialog(context, { _, year, month, day ->
                onSelect(periodStart(LocalDate.of(year, month + 1, day), kind))
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
                datePicker.minDate = first.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                setTitle(if (kind == "Semana") context.getString(R.string.period_select_week_day) else context.getString(R.string.period_select_month_day))
            }.show()
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(selected?.let { periodRangeLabel(context, it, kind) } ?: if (kind == "Semana") stringResource(R.string.period_future_week) else stringResource(R.string.period_future_month))
    }
}
