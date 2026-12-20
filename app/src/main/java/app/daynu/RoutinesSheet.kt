package app.daynu

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.data.Model
import app.daynu.data.Repository
import app.daynu.data.Routine
import java.time.DayOfWeek
import java.time.format.TextStyle

/**
 * Formats a 7-bit Monday..Sunday routine bitmask into a short human label.
 */
@Composable
fun routineScheduleLabel(daysMask: Int): String {
    if (daysMask == 127) return stringResource(R.string.routine_every_day)
    if (daysMask == 31) return stringResource(R.string.routine_weekdays)
    val locale = AppLanguage.effective(LocalContext.current)
    return DayOfWeek.entries
        .filter { (daysMask and (1 shl (it.value - 1))) != 0 }
        .joinToString(" · ") { it.getDisplayName(TextStyle.SHORT, locale).replace(".", "") }
}

@Composable
fun DayOfWeekSelector(
    daysMask: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = AppLanguage.effective(LocalContext.current)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DayOfWeek.entries.forEach { day ->
            val bit = 1 shl (day.value - 1)
            val selected = (daysMask and bit) != 0
            val label = day.getDisplayName(TextStyle.NARROW, locale).uppercase(locale)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(if (selected) Gold else SurfaceHigh)
                    .clickable(role = Role.Checkbox) {
                        val next = if (selected) daysMask and bit.inv() else daysMask or bit
                        if (next != 0) onChange(next)
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (selected) Night else Muted,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutinesManagerSheet(
    model: Model,
    repo: Repository,
    run: RunAction,
    onDismiss: () -> Unit
) {
    var editingRoutine by remember { mutableStateOf<Routine?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RoutineIcon(tint = Gold, size = 20.dp)
                    Text(
                        stringResource(R.string.routines_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Paper
                    )
                }
                DaynuPill(
                    text = stringResource(R.string.routine_add_action),
                    containerColor = Gold,
                    contentColor = Night,
                    onClick = { creating = true }
                )
            }
            if (model.routines.isEmpty()) {
                DaynuCard(color = SurfaceLow, border = null) {
                    Text(
                        stringResource(R.string.routines_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Muted
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(model.routines, key = { it.id }) { routine ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = DaynuRowShape,
                            color = SurfaceLow,
                            border = BorderStroke(0.75.dp, Hairline),
                            onClick = { editingRoutine = routine }
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        routine.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (routine.active) Paper else Muted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        routineScheduleLabel(routine.daysMask),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (routine.active) Lavender else Muted
                                    )
                                }
                                Switch(
                                    checked = routine.active,
                                    onCheckedChange = { active ->
                                        run { repo.updateRoutine(routine, routine.title, routine.daysMask, active) }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (creating || editingRoutine != null) {
        val current = editingRoutine
        var title by rememberSaveable(current?.id) { mutableStateOf(current?.title ?: "") }
        var daysMask by rememberSaveable(current?.id) { mutableIntStateOf(current?.daysMask ?: 127) }
        var active by rememberSaveable(current?.id) { mutableStateOf(current?.active ?: true) }
        ModalBottomSheet(
            onDismissRequest = { creating = false; editingRoutine = null },
            containerColor = Panel,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    stringResource(if (current == null) R.string.routine_add_action else R.string.routine_edit_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = Paper
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(200) },
                    label = { Text(stringResource(R.string.common_goal)) },
                    singleLine = true,
                    shape = DaynuRowShape,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.routine_days_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = Muted
                )
                DayOfWeekSelector(daysMask = daysMask, onChange = { daysMask = it })
                if (current != null) {
                    Toggle(stringResource(R.string.routine_active), active) { active = it }
                }
                DaynuPrimaryButton(
                    onClick = {
                        run {
                            if (current == null) repo.addRoutine(title, daysMask)
                            else repo.updateRoutine(current, title, daysMask, active)
                            creating = false
                            editingRoutine = null
                        }
                    },
                    enabled = title.isNotBlank() && daysMask in 1..127,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.common_save), fontWeight = FontWeight.Bold)
                }
                if (current != null) {
                    TextButton(
                        onClick = {
                            run {
                                repo.deleteRoutine(current)
                                editingRoutine = null
                            }
                        },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text(stringResource(R.string.routine_delete), color = DangerTint)
                    }
                }
            }
        }
    }
}
