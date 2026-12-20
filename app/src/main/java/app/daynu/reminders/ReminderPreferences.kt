package app.daynu.reminders

import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.daynu.R
import app.daynu.Lavender
import app.daynu.Muted
import app.daynu.SheetCard
import app.daynu.Toggle
import app.daynu.data.activePersonalSpace
import app.daynu.pickTime

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReminderPreferences(
    guided: Boolean = false,
    space: app.daynu.data.PersonalSpace = LocalContext.current.activePersonalSpace
) {
    val context = LocalContext.current
    val store = remember(context, space.key) { ReminderStore(context, space) }
    var settings by remember(store) { mutableStateOf(store.settings()) }
    var expanded by rememberSaveable { mutableStateOf(guided) }
    var allowed by remember { mutableStateOf(canNotify(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = canNotify(context)
                settings = store.settings()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = canNotify(context)
        requestReminderCheck(context, force = true)
    }
    fun update(value: ReminderSettings) {
        settings = value
        store.save(value)
    }
    fun systemSettings() {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    SheetCard {
        Text(stringResource(R.string.reminders_title), fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.reminders_intro), color = Muted)
        Toggle(stringResource(R.string.reminders_enable), settings.enabled) { checked ->
            update(settings.copy(enabled = checked))
            if (checked && Build.VERSION.SDK_INT >= 33 &&
                androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (settings.enabled && !allowed) {
            Text(stringResource(R.string.reminders_blocked), color = Lavender)
            TextButton(onClick = ::systemSettings) { Text(stringResource(R.string.reminders_open_settings)) }
        }
        if (!expanded) {
            val newDay = stringResource(if (settings.newDay) R.string.reminders_new_enabled else R.string.reminders_new_disabled)
            val pending = if (settings.pending) stringResource(R.string.reminders_pending_interval, settings.hours)
                else stringResource(R.string.reminders_pending_disabled)
            val summary = stringResource(R.string.reminders_summary, newDay, pending)
            Text(if (settings.enabled) summary else stringResource(R.string.reminders_when_enabled, summary), color = Muted)
        }
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) stringResource(R.string.reminders_hide) else stringResource(R.string.today_reminder_config))
        }
        if (expanded) {
            Text(stringResource(R.string.reminders_modes), color = Muted)
            Toggle(stringResource(R.string.reminders_new_day), settings.newDay) { update(settings.copy(newDay = it)) }
            Toggle(stringResource(R.string.reminders_pending), settings.pending) { update(settings.copy(pending = it)) }
            Toggle(stringResource(R.string.reminders_shared_goal_start), settings.sharedGoalStart) {
                update(settings.copy(sharedGoalStart = it))
            }
            if (settings.pending) {
                Text(stringResource(R.string.reminders_frequency))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (1..4).forEach { hour ->
                        FilterChip(settings.hours == hour, { update(settings.copy(hours = hour)) },
                            label = { Text(if (hour == 1) stringResource(R.string.reminders_hourly) else stringResource(R.string.reminders_interval, hour)) })
                    }
                }
            }
            Text(stringResource(R.string.reminders_quiet))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    pickTime(context, settings.quietStart) { update(settings.copy(quietStart = it)) }
                }) { Text(stringResource(R.string.reminders_from, app.daynu.localizedTime(context, java.time.LocalTime.ofSecondOfDay(settings.quietStart * 60L)))) }
                OutlinedButton(onClick = {
                    pickTime(context, settings.quietEnd) { update(settings.copy(quietEnd = it)) }
                }) { Text(stringResource(R.string.reminders_until, app.daynu.localizedTime(context, java.time.LocalTime.ofSecondOfDay(settings.quietEnd * 60L)))) }
            }
            if (settings.quietStart == settings.quietEnd) Text(stringResource(R.string.reminders_no_quiet), color = Muted)
            Text(stringResource(R.string.reminders_tone))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tone.entries.forEach { tone ->
                    FilterChip(settings.tone == tone, { update(settings.copy(tone = tone)) },
                        label = { Text(stringResource(when (tone) { Tone.Kind -> R.string.tone_kind; Tone.Playful -> R.string.tone_playful; Tone.Wry -> R.string.tone_wry })) })
                }
            }
            Toggle(stringResource(R.string.reminders_show_titles), settings.titles) { update(settings.copy(titles = it)) }
            Text(stringResource(R.string.reminders_lockscreen), color = Muted)
        }
    }
}
