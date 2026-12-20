package app.daynu

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.daynu.data.*
import app.daynu.widget.refreshInheritedWidgets
import app.daynu.widget.requestRefresh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String? = null,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = { ChevronRightIcon(tint = Muted) }
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SurfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            leading()
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Paper)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun Settings(
    model: Model,
    repo: Repository,
    run: RunAction,
    close: () -> Unit,
    guidedReminders: Boolean,
    space: PersonalSpace = PersonalSpace.Local,
    accountEmail: String? = null,
    openRoutines: () -> Unit = {},
    changeLanguage: (String) -> Unit,
    message: (String) -> Unit
) {
    val context = LocalContext.current
    var showImports by remember(space.key) { mutableStateOf(false) }
    var showAdvancedScreen by rememberSaveable(space.key) { mutableStateOf(false) }
    if (showImports) {
        key(space.key) { ImportedArchiveScreen(space, { showImports = false }, message) }
        return
    }
    val archive = remember(context, repo, space.key) { Archive(context, repo, space) }
    val prefs = model.prefs!!
    val cal = model.calendar!!
    val span = model.span!!
    val minute = cal.rule(span.date).minute
    var proposed by remember { mutableStateOf<CutRule?>(null) }
    var help by rememberSaveable { mutableStateOf(false) }
    var showReminders by rememberSaveable(guidedReminders) { mutableStateOf(guidedReminders) }
    var restoring by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var restoredSettings by remember { mutableIntStateOf(0) }
    var canCopyLocal by remember(space.key, model.days.size, model.periods.size) { mutableStateOf(false) }
    var confirmingLocalCopy by remember { mutableStateOf(false) }
    LaunchedEffect(space.key, model.days.size, model.periods.size) {
        canCopyLocal = if (space is PersonalSpace.Account && model.days.isEmpty() && model.periods.isEmpty()) {
            try { context.spaceManager.inspectSpace(PersonalSpace.Local).hasData } catch (_: Exception) { false }
        } else false
    }
    fun transfer(isRestore: Boolean, uri: Uri, forTransition: Boolean = false) {
        if (busy) return
        busy = true
        run {
            try {
                withContext(Dispatchers.IO) { if (isRestore) archive.restore(uri) else archive.export(uri, forTransition) }
                if (isRestore) {
                    restoredSettings++
                    requestRefresh(context)
                }
                message(context.getString(if (isRestore) R.string.restore_success else R.string.export_success))
            } finally { busy = false }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let { transfer(false, it) } }
    val exportForTransition = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        it?.let { transfer(false, it, forTransition = true) }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoring = it }

    // Dedicated Advanced & Backups sub-screen (keeps developer/ZIP jargon out of everyday Settings)
    if (showAdvancedScreen) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DaynuTopBar(
                title = stringResource(R.string.settings_advanced_title),
                onBack = { showAdvancedScreen = false },
                backDescription = stringResource(R.string.common_back_nav)
            )
            DaynuCard {
                Text(stringResource(R.string.personal_space), style = MaterialTheme.typography.titleMedium, color = Paper)
                Text(
                    when (space) {
                        PersonalSpace.Local -> stringResource(R.string.local_space)
                        is PersonalSpace.Account -> accountEmail?.takeIf { it.isNotBlank() }
                            ?.let { stringResource(R.string.active_account_email, it) }
                            ?: stringResource(R.string.active_account)
                    },
                    color = Lavender,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(stringResource(R.string.space_description), color = Muted, style = MaterialTheme.typography.bodySmall)
                if (canCopyLocal && space is PersonalSpace.Account) {
                    OutlinedButton(onClick = { confirmingLocalCopy = true }, enabled = !busy) {
                        Text(stringResource(R.string.copy_local))
                    }
                }
            }
            DaynuCard {
                Text(stringResource(R.string.backups), style = MaterialTheme.typography.titleMedium, color = Paper)
                Text(stringResource(R.string.backup_warning), color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { export.launch("Daynu-${span.key}.zip") }, enabled = !busy) { Text(stringResource(R.string.export_archive)) }
                Text(stringResource(R.string.backup_export_hint), color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { exportForTransition.launch("Daynu-transfer-${span.key}.zip") }, enabled = !busy) {
                    Text(stringResource(R.string.export_transition))
                }
                Text(stringResource(R.string.backup_transition_hint), color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    onClick = { restore.launch(arrayOf("application/zip", "application/octet-stream")) },
                    enabled = !busy && model.days.isEmpty() && model.periods.isEmpty()
                ) { Text(stringResource(R.string.restore_empty)) }
                Text(stringResource(R.string.backup_restore_hint), color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { showImports = true }, enabled = !busy) {
                    Text(stringResource(R.string.imported_archives))
                }
                Text(stringResource(R.string.backup_imported_hint), color = Muted, style = MaterialTheme.typography.bodySmall)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DaynuTopBar(
                title = stringResource(R.string.settings),
                onBack = close,
                backDescription = stringResource(R.string.common_back_nav)
            )

            // Section 1: Your day (cut-off, routines, reminders, widget)
            DaynuSectionLabel(stringResource(R.string.settings_section_your_day), color = Lavender)
            DaynuCard(padding = 12.dp, spacing = 6.dp) {
                val cutLabel = localizedTime(context, LocalTime.ofSecondOfDay(minute * 60L))
                val pending = cal.rule(span.date.plusDays(2))
                val cutSub = if (pending.fromDay > span.date.toEpochDay()) {
                    stringResource(
                        R.string.settings_day_pending,
                        localizedDate(context, LocalDate.ofEpochDay(pending.fromDay)),
                        localizedTime(context, LocalTime.ofSecondOfDay(pending.minute * 60L))
                    )
                } else {
                    stringResource(R.string.settings_next_day, localizedInstant(context, span.end, cal.zone))
                }
                SettingsRow(
                    title = stringResource(R.string.settings_day),
                    subtitle = "$cutLabel · $cutSub",
                    leading = { ClockIcon(tint = Gold) },
                    onClick = { if (!model.locked) pickTime(context, minute) { proposed = cal.change(repo.clock.millis(), it) } }
                )
                HorizontalDivider(color = Hairline)
                SettingsRow(
                    title = stringResource(R.string.routines_title),
                    subtitle = stringResource(R.string.settings_routines_subtitle, model.routines.count { it.active }),
                    leading = { RoutineIcon(tint = Lavender) },
                    onClick = openRoutines
                )
                HorizontalDivider(color = Hairline)
                SettingsRow(
                    title = stringResource(R.string.settings_section_reminders),
                    subtitle = stringResource(R.string.today_reminder_tone),
                    leading = { BellIcon(tint = Lavender) },
                    onClick = { showReminders = !showReminders }
                )
                if (showReminders) {
                    Box(Modifier.padding(top = 6.dp)) {
                        key(restoredSettings, space.key) {
                            app.daynu.reminders.ReminderPreferences(guided = guidedReminders, space = space)
                        }
                    }
                }
            }

            // Section 2: Widget & Haptics
            DaynuSectionLabel(stringResource(R.string.settings_section_widget), color = Lavender)
            DaynuCard(padding = 14.dp, spacing = 8.dp) {
                Toggle(stringResource(R.string.settings_widget_titles), prefs.showTitles) { on ->
                    run {
                        repo.preferences { it.copy(showTitles = on) }
                        refreshInheritedWidgets(context, clearTitles = !on)
                    }
                }
                HorizontalDivider(color = Hairline)
                Toggle(stringResource(R.string.settings_haptics), prefs.haptics) { on ->
                    run { repo.preferences { it.copy(haptics = on) } }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val manager = android.appwidget.AppWidgetManager.getInstance(context)
                    if (manager.isRequestPinAppWidgetSupported) {
                        DaynuPill(
                            text = stringResource(R.string.today_widget_add),
                            containerColor = GoldSoft,
                            contentColor = Gold,
                            onClick = {
                                manager.requestPinAppWidget(
                                    android.content.ComponentName(context, app.daynu.widget.DaynuReceiver::class.java),
                                    null,
                                    null
                                )
                            },
                            leading = { WidgetIcon(tint = Gold, size = 15.dp) }
                        )
                    }
                    DaynuPill(
                        text = stringResource(R.string.settings_widget_help),
                        containerColor = SurfaceHigh,
                        contentColor = Muted,
                        onClick = { help = !help }
                    )
                }
                if (help) Text(stringResource(R.string.settings_widget_help_body), style = MaterialTheme.typography.bodySmall, color = Muted)
            }

            // Section 3: Account & Cloud Sync
            DaynuSectionLabel(stringResource(R.string.settings_section_account), color = Lavender)
            DaynuCard(padding = 14.dp, spacing = 8.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CloudIcon(tint = Lavender)
                    Text(stringResource(R.string.cloud_sync_title), style = MaterialTheme.typography.titleMedium, color = Paper)
                }
                if (space is PersonalSpace.Account) {
                    val syncStore = remember(context, space.userId) { app.daynu.sync.CloudSyncStore(context, space) }
                    val syncStatus by syncStore.statusFlow().collectAsState()
                    val socialClient = (context.applicationContext as? DaynuApp)?.socialClient
                    var syncBusy by remember(space.userId) { mutableStateOf(false) }

                    Text(stringResource(R.string.cloud_sync_intro), color = Muted, style = MaterialTheme.typography.bodySmall)
                    Toggle(stringResource(R.string.cloud_sync_enable), syncStatus.enabled) { enabled ->
                        syncStore.setEnabled(enabled)
                        if (enabled) app.daynu.sync.CloudSyncScheduler.schedule(context, space.userId, immediate = true)
                        else app.daynu.sync.CloudSyncScheduler.cancel(context, space.userId)
                    }
                    val statusText = when (syncStatus.phase) {
                        app.daynu.sync.CloudSyncPhase.SYNCING -> stringResource(R.string.cloud_sync_status_syncing)
                        app.daynu.sync.CloudSyncPhase.SYNCED -> stringResource(R.string.cloud_sync_status_synced)
                        app.daynu.sync.CloudSyncPhase.OFFLINE -> stringResource(R.string.cloud_sync_status_offline)
                        app.daynu.sync.CloudSyncPhase.DISABLED -> stringResource(R.string.cloud_sync_status_disabled)
                        app.daynu.sync.CloudSyncPhase.ERROR -> stringResource(R.string.cloud_sync_status_error)
                        app.daynu.sync.CloudSyncPhase.IDLE -> stringResource(R.string.cloud_sync_status_idle)
                    }
                    val statusColor = when (syncStatus.phase) {
                        app.daynu.sync.CloudSyncPhase.SYNCED -> Gold
                        app.daynu.sync.CloudSyncPhase.ERROR -> DangerTint
                        else -> Lavender
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(statusText, color = statusColor, style = MaterialTheme.typography.labelLarge)
                        Text(
                            if (syncStatus.lastSyncedAt > 0L) {
                                stringResource(R.string.cloud_sync_last, localizedInstant(context, syncStatus.lastSyncedAt, ZoneId.systemDefault()))
                            } else stringResource(R.string.cloud_sync_never),
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    syncStatus.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        Text(err, color = DangerTint, style = MaterialTheme.typography.bodySmall)
                    }
                    if (syncBusy || syncStatus.phase == app.daynu.sync.CloudSyncPhase.SYNCING) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (socialClient != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DaynuPill(
                                text = stringResource(R.string.cloud_sync_now),
                                containerColor = if (!syncBusy && !busy && syncStatus.enabled) SurfaceHigh else DaynuDisabledContainer,
                                contentColor = Paper,
                                onClick = if (!syncBusy && !busy && syncStatus.enabled) ({
                                    syncBusy = true
                                    run {
                                        try {
                                            val outcome = app.daynu.sync.CloudSyncEngine.sync(
                                                context = context,
                                                account = space,
                                                repo = repo,
                                                transport = app.daynu.sync.SupabaseCloudSyncTransport(socialClient),
                                                force = true
                                            )
                                            if (outcome is app.daynu.sync.SyncOutcome.Success) {
                                                if (outcome.pulled > 0) {
                                                    restoredSettings++
                                                    requestRefresh(context)
                                                }
                                                message(context.getString(R.string.cloud_sync_done))
                                            }
                                        } finally {
                                            syncBusy = false
                                        }
                                    }
                                }) else null
                            )
                            if (canCopyLocal) {
                                DaynuPill(
                                    text = stringResource(R.string.copy_local),
                                    containerColor = LavenderSoft,
                                    contentColor = Lavender,
                                    onClick = { if (!busy && !syncBusy) confirmingLocalCopy = true }
                                )
                            }
                        }
                    }
                } else {
                    Text(stringResource(R.string.cloud_sync_local_only), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }

            // Section 4: General (Language + Advanced subscreen)
            DaynuSectionLabel(stringResource(R.string.settings_section_general), color = Lavender)
            DaynuCard(padding = 12.dp, spacing = 6.dp) {
                var choosingLanguage by remember { mutableStateOf(false) }
                val selectedLanguage = AppLanguage.selected(context)
                val languages = mapOf(
                    "" to stringResource(R.string.system_language),
                    "en" to "English",
                    "es" to "Español",
                    "ca" to "Català"
                )
                Box {
                    SettingsRow(
                        title = stringResource(R.string.app_language),
                        subtitle = languages.getValue(selectedLanguage),
                        leading = { GlobeIcon(tint = Lavender) },
                        onClick = { choosingLanguage = true }
                    )
                    DropdownMenu(expanded = choosingLanguage, onDismissRequest = { choosingLanguage = false }) {
                        languages.forEach { (code, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                choosingLanguage = false
                                if (code != selectedLanguage) changeLanguage(code)
                            })
                        }
                    }
                }
                HorizontalDivider(color = Hairline)
                SettingsRow(
                    title = stringResource(R.string.settings_advanced_title),
                    subtitle = stringResource(R.string.settings_advanced_subtitle),
                    leading = { ArchiveIcon(tint = Muted) },
                    onClick = { showAdvancedScreen = true }
                )
            }
        }
    }

    proposed?.let { rule ->
        AlertDialog(
            onDismissRequest = { proposed = null },
            containerColor = Panel,
            title = { Text(stringResource(R.string.settings_change_day)) },
            text = {
                Text(
                    stringResource(
                        R.string.settings_cut_confirmation,
                        localizedDate(context, LocalDate.ofEpochDay(rule.fromDay)),
                        localizedTime(context, LocalTime.ofSecondOfDay(rule.minute * 60L)),
                        cal.zone.id
                    )
                )
            },
            confirmButton = { TextButton(onClick = { run { repo.cut(rule.minute, rule); proposed = null } }) { Text(stringResource(R.string.common_save), color = Gold) } },
            dismissButton = { TextButton(onClick = { proposed = null }) { Text(stringResource(R.string.common_back)) } }
        )
    }
    restoring?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            containerColor = Panel,
            title = { Text(stringResource(R.string.restore_title)) },
            text = { Text(stringResource(R.string.restore_description)) },
            confirmButton = { TextButton(onClick = { restoring = null; transfer(true, uri) }) { Text(stringResource(R.string.restore_confirm), color = Gold) } },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text(stringResource(R.string.backup_cancel)) } }
        )
    }
    if (confirmingLocalCopy && space is PersonalSpace.Account) {
        AlertDialog(
            onDismissRequest = { confirmingLocalCopy = false },
            containerColor = Panel,
            title = { Text(stringResource(R.string.copy_local_title)) },
            text = { Text(stringResource(R.string.copy_local_description)) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirmingLocalCopy = false
                    busy = true
                    run {
                        try {
                            context.spaceManager.copyLocalToAccount(space)
                            restoredSettings++
                            requestRefresh(context)
                            app.daynu.reminders.requestReminderCheck(context, force = true)
                            app.daynu.sync.CloudSyncScheduler.schedule(context, space.userId, immediate = true)
                            message(context.getString(R.string.copy_local_success))
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.copy_confirm), color = Gold) }
            },
            dismissButton = { TextButton(onClick = { confirmingLocalCopy = false }) { Text(stringResource(R.string.backup_cancel)) } }
        )
    }
}

@Composable
internal fun Toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Paper)
        Switch(checked = value, onCheckedChange = change)
    }
}

internal data class GoalsTabCounts(
    val pendingWeek: Int,
    val pendingMonth: Int,
    val pendingShared: Int
)

internal data class GoalsIconRings(
    val innerWeekly: Boolean,
    val middleMonthly: Boolean,
    val outerShared: Boolean
) {
    val activeColor: Color get() = Gold
    val inactiveColor: Color get() = Muted.copy(alpha = 0.45f)

    fun innerColor(): Color = if (innerWeekly) activeColor else inactiveColor
    fun middleColor(): Color = if (middleMonthly) activeColor else inactiveColor
    fun outerColor(): Color = if (outerShared) activeColor else inactiveColor
}

internal fun GoalsTabCounts.toIconRings(): GoalsIconRings = GoalsIconRings(
    innerWeekly = pendingWeek > 0,
    middleMonthly = pendingMonth > 0,
    outerShared = pendingShared > 0
)

@Composable
internal fun GoalsTabIcon(rings: GoalsIconRings, selected: Boolean) {
    val weeklyLabel = stringResource(R.string.goals_icon_weekly)
    val monthlyLabel = stringResource(R.string.goals_icon_monthly)
    val sharedLabel = stringResource(R.string.goals_icon_shared)
    val pendingCategories = buildList {
        if (rings.innerWeekly) add(weeklyLabel)
        if (rings.middleMonthly) add(monthlyLabel)
        if (rings.outerShared) add(sharedLabel)
    }
    val description = if (pendingCategories.isEmpty()) {
        stringResource(R.string.goals_icon_none_desc)
    } else {
        stringResource(R.string.goals_icon_pending_desc, pendingCategories.joinToString(", "))
    }
    val strokeWidth = if (selected) 1.9.dp else 1.55.dp
    Canvas(
        Modifier
            .size(24.dp)
            .semantics { contentDescription = description }
    ) {
        val stroke = Stroke(width = strokeWidth.toPx())
        val minDim = size.minDimension
        drawCircle(color = rings.outerColor(), radius = minDim * 0.445f, style = stroke)
        drawCircle(color = rings.middleColor(), radius = minDim * 0.295f, style = stroke)
        drawCircle(color = rings.innerColor(), radius = minDim * 0.145f, style = stroke)
    }
}

internal fun computeGoalsTabCounts(
    periods: List<PeriodGoal>,
    today: LocalDate,
    sharedGoals: List<app.daynu.social.SharedGoalItem>
): GoalsTabCounts {
    val weekStart = periodStart(today, "Semana").toString()
    val monthStart = periodStart(today, "Mes").toString()
    return GoalsTabCounts(
        pendingWeek = periods.count { it.kind == "Semana" && it.start == weekStart && it.value < it.target },
        pendingMonth = periods.count { it.kind == "Mes" && it.start == monthStart && it.value < it.target },
        pendingShared = sharedGoals.count { it.isActive || it.isScheduled }
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun Periods(
    model: Model,
    repo: Repository,
    run: RunAction,
    focus: PeriodGoal?,
    publish: ((PeriodGoal) -> Unit)? = null,
    publishedPosts: Map<String, String> = emptyMap(),
    openPublishedPost: ((String) -> Unit)? = null,
    onBeforeInvalidatePublished: ((String, String, suspend () -> Unit) -> Unit)? = null,
    sharedGoals: List<app.daynu.social.SharedGoalItem> = emptyList(),
    openSharedTabTrigger: Long = 0L,
    onOpenSharedGoal: (app.daynu.social.SharedGoalItem) -> Unit = {},
    onRefreshSharedGoals: () -> Unit = {},
    onProposeSharedGoal: ((initialTitle: String) -> Unit)? = null,
    socialSignedIn: Boolean = false,
    onOpenSocial: (() -> Unit)? = null,
    document: (PeriodGoal, Photo?) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val archive = remember(context, repo) { Archive(context, repo) }
    val remove: (Photo) -> Unit = { photo -> run { withContext(Dispatchers.IO) { archive.removePeriodPhoto(photo) } } }
    var galleryId by rememberSaveable(focus?.id) { mutableStateOf(focus?.id) }
    var kind by rememberSaveable(focus?.id) { mutableStateOf(focus?.kind ?: "Semana") }
    LaunchedEffect(openSharedTabTrigger) {
        if (openSharedTabTrigger > 0L) kind = "Conjuntas"
    }
    var editor by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var archived by rememberSaveable(kind, focus?.id) { mutableStateOf<Boolean?>(null) }
    val periodKind = if (kind == "Mes") "Mes" else "Semana"
    val todayDate = model.span!!.date
    val date = periodStart(todayDate, periodKind)
    val end = if (periodKind == "Semana") date.plusDays(6) else date.withDayOfMonth(date.lengthOfMonth())
    val tabCounts = remember(model.periods, todayDate, sharedGoals) {
        computeGoalsTabCounts(model.periods, todayDate, sharedGoals)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Brand()
        Text(
            stringResource(R.string.goals_screen),
            style = MaterialTheme.typography.displaySmall,
            color = Paper
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Semana" to tabCounts.pendingWeek, "Mes" to tabCounts.pendingMonth).forEach { (tabKind, pendingCount) ->
                val selected = kind == tabKind
                DaynuPill(
                    text = stringResource(R.string.goals_tab_count, periodName(tabKind), pendingCount),
                    containerColor = if (selected) Gold else SurfaceLow,
                    contentColor = if (selected) Night else Paper,
                    onClick = { kind = tabKind }
                )
            }
            val sharedSelected = kind == "Conjuntas"
            DaynuPill(
                text = stringResource(R.string.goals_tab_count, stringResource(R.string.shared_goal_tab), tabCounts.pendingShared),
                containerColor = if (sharedSelected) Gold else SurfaceLow,
                contentColor = if (sharedSelected) Night else Paper,
                onClick = {
                    kind = "Conjuntas"
                    onRefreshSharedGoals()
                }
            )
        }

        if (kind == "Conjuntas") {
            val activeShared = sharedGoals.filter { it.isActive }
            val scheduledShared = sharedGoals.filter { it.isScheduled }
            val completedShared = sharedGoals.filter { it.isCompleted }

            // Direct Shared Goal proposal CTA (reusing existing proposal/acceptance system)
            if (socialSignedIn && onProposeSharedGoal != null) {
                DaynuPrimaryButton(
                    onClick = { onProposeSharedGoal("") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.shared_goal_propose_direct), fontWeight = FontWeight.Bold)
                }
            } else if (onOpenSocial != null) {
                DaynuCard(color = Panel, padding = 16.dp, spacing = 10.dp) {
                    Text(stringResource(R.string.shared_goal_empty_goals), style = MaterialTheme.typography.bodyMedium, color = Muted)
                    DaynuPrimaryButton(onClick = onOpenSocial, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.shared_goal_sign_in_cta), fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (sharedGoals.isEmpty()) {
                if (socialSignedIn) {
                    DaynuCard(color = SurfaceLow, border = null) {
                        Text(stringResource(R.string.shared_goal_empty_goals), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else {
                if (activeShared.isNotEmpty()) {
                    DaynuSectionLabel(stringResource(R.string.shared_goal_group_active), color = Gold)
                    activeShared.forEach { shared ->
                        app.daynu.social.SharedGoalCard(shared) { onOpenSharedGoal(shared) }
                    }
                }
                if (scheduledShared.isNotEmpty()) {
                    DaynuSectionLabel(stringResource(R.string.shared_goal_group_scheduled), color = Lavender)
                    scheduledShared.forEach { shared ->
                        app.daynu.social.SharedGoalCard(shared) { onOpenSharedGoal(shared) }
                    }
                }
                if (completedShared.isNotEmpty()) {
                    DaynuSectionLabel(stringResource(R.string.shared_goal_group_completed), color = Muted)
                    completedShared.forEach { shared ->
                        app.daynu.social.SharedGoalCard(shared) { onOpenSharedGoal(shared) }
                    }
                }
            }
        } else {
            if (focus != null && focus.kind == periodKind && focus.start < date.toString()) {
                DaynuCard {
                    Text(focus.title, style = MaterialTheme.typography.titleMedium)
                    Text("${localizedDate(context, LocalDate.parse(focus.start))} · ${focus.value}/${focus.target}", color = Muted)
                    PeriodMemoryActions(focus, model, false, { galleryId = focus.id }, document, publish, publishedPosts, openPublishedPost, null)
                }
            }
            val locale = AppLanguage.effective(context)
            val shortRange = remember(date, end, locale) {
                val formatter = android.icu.text.DateIntervalFormat.getInstance("yMMMd", locale).apply {
                    timeZone = android.icu.util.TimeZone.getTimeZone("UTC")
                }
                formatter.format(
                    android.icu.util.DateInterval(
                        date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                        end.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                    ),
                    StringBuffer(),
                    java.text.FieldPosition(0)
                ).toString()
            }
            val fullRange = stringResource(R.string.localized_range, localizedDate(context, date), localizedDate(context, end))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                DaynuSectionLabel(stringResource(R.string.goals_active), color = Lavender)
                Text(
                    shortRange,
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = fullRange }
                )
            }
            val all = model.periods.filter { it.kind == periodKind }
            val active = all.filter { it.start == date.toString() }
            if (active.isEmpty()) {
                DaynuCard(color = SurfaceLow, border = null) {
                    Text(
                        if (periodKind == "Semana") stringResource(R.string.weekly_prompt) else stringResource(R.string.monthly_prompt),
                        color = Muted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            active.forEach { goal ->
                val targetProgress = (goal.value.toFloat() / goal.target).coerceIn(0f, 1f)
                val animatedProgress by animateFloatAsState(targetProgress, daynuSpring(), label = "Period progress")
                val isComplete = goal.value >= goal.target
                DaynuCard(
                    color = if (isComplete) androidx.compose.ui.graphics.lerp(SurfaceLow, Gold, 0.06f) else SurfaceLow,
                    border = BorderStroke(0.75.dp, if (isComplete) Gold.copy(alpha = 0.28f) else Hairline),
                    padding = 16.dp,
                    spacing = 10.dp
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            goal.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = Paper,
                            modifier = Modifier.weight(1f)
                        )
                        DaynuPill(
                            text = stringResource(R.string.goals_edit),
                            containerColor = SurfaceHigh,
                            contentColor = if (model.locked) Muted else Lavender,
                            onClick = if (!model.locked) ({ editId = goal.id }) else null
                        )
                    }

                    // Thick rounded progress bar
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(DaynuPillShape)
                            .background(SurfaceHigh)
                    ) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(animatedProgress)
                                .clip(DaynuPillShape)
                                .background(if (isComplete) Gold else Lavender)
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.period_progress, goal.value, goal.target, goal.unit),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TabularFeatures, fontWeight = FontWeight.SemiBold),
                            color = if (isComplete) Gold else Paper,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = {
                                if (model.prefs?.haptics == true) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val key = app.daynu.social.PublishedAchievementsStore.periodKey(goal.id)
                                val postId = publishedPosts[key]
                                if (postId != null && app.daynu.social.PublishedAchievementsStore.isPeriodInvalidated(goal.value - 1, goal.target, false) && onBeforeInvalidatePublished != null) {
                                    onBeforeInvalidatePublished(key, postId) { repo.step(goal.id, -1) }
                                } else {
                                    run { repo.step(goal.id, -1) }
                                }
                            },
                            enabled = goal.value > 0 && !model.locked,
                            shape = DaynuPillShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) { Text("−1", fontWeight = FontWeight.Bold) }

                        Button(
                            onClick = {
                                if (model.prefs?.haptics == true) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                run { repo.step(goal.id, 1) }
                            },
                            enabled = goal.value < goal.target && !model.locked,
                            shape = DaynuPillShape,
                            colors = daynuPrimaryButtonColors(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) { Text("+1", fontWeight = FontWeight.Bold) }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PeriodMemoryActions(
                            goal = goal,
                            model = model,
                            active = !model.locked,
                            open = { galleryId = goal.id },
                            document = document,
                            publish = publish,
                            publishedPosts = publishedPosts,
                            openPublishedPost = openPublishedPost,
                            onProposeWithFriend = if (socialSignedIn && onProposeSharedGoal != null) ({ onProposeSharedGoal(goal.title) }) else null
                        )
                    }
                }
            }

            DaynuPrimaryButton(
                onClick = { editor = true },
                enabled = !model.locked,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.goals_create), fontWeight = FontWeight.Bold) }

            DaynuSectionLabel(stringResource(R.string.goals_upcoming), color = Lavender, modifier = Modifier.padding(top = 6.dp))
            val upcoming = all.filter { it.start > date.toString() }.sortedBy { it.start }
            if (upcoming.isEmpty()) {
                Text(stringResource(R.string.goals_upcoming_empty), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            upcoming.forEach { goal ->
                DaynuCard(color = SurfaceLow, padding = 14.dp, spacing = 4.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(goal.title, style = MaterialTheme.typography.titleMedium, color = Paper)
                            Text(periodRangeLabel(context, LocalDate.parse(goal.start), periodKind), color = Muted, style = MaterialTheme.typography.bodySmall)
                            if (goal.target > 1 || goal.unit.isNotBlank()) {
                                Text("${goal.target} ${goal.unit.ifBlank { stringResource(R.string.period_times) }}", color = Lavender, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        DaynuPill(
                            text = stringResource(R.string.goals_edit),
                            containerColor = SurfaceHigh,
                            contentColor = Lavender,
                            onClick = if (!model.locked) ({ editId = goal.id }) else null
                        )
                    }
                }
            }

            val past = all.filter { it.start < date.toString() && it.id != focus?.id }
            val showPast = archived ?: (active.isEmpty() && past.isNotEmpty())
            TextButton(onClick = { archived = !showPast }) {
                Text(
                    if (showPast) stringResource(R.string.period_hide_previous)
                    else stringResource(R.string.period_show_previous, past.size),
                    color = Muted
                )
            }
            if (showPast) {
                if (past.isEmpty()) Text(stringResource(R.string.goals_past_empty), color = Muted, style = MaterialTheme.typography.bodySmall)
                past.forEach { goal ->
                    DaynuCard(padding = 14.dp, spacing = 6.dp) {
                        Text(goal.title, style = MaterialTheme.typography.titleMedium)
                        Text("${localizedDate(context, LocalDate.parse(goal.start))} · ${goal.value}/${goal.target}", color = Muted, style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PeriodMemoryActions(goal, model, false, { galleryId = goal.id }, document, publish, publishedPosts, openPublishedPost, null)
                        }
                    }
                }
            }
        }
    }

    model.periods.find { it.id == galleryId }?.let { goal ->
        val active = !model.locked && goal.start == periodStart(model.span.date, goal.kind).toString()
        val photos = model.periodPhotos(goal.id)
        val today = model.span.key.takeIf { active }
        val add: (() -> Unit)? = if (today != null && photos.none { it.memoryDay == today }) ({ document(goal, null) }) else null
        MemoryCollection(
            goal.title,
            "${if (goal.kind == "Semana") stringResource(R.string.period_weekly) else stringResource(R.string.period_monthly)} · ${periodRangeLabel(context, LocalDate.parse(goal.start), goal.kind)}\n${stringResource(R.string.period_progress, goal.value, goal.target, goal.unit)}",
            photos,
            Photo::memoryDay,
            close = { galleryId = null },
            add = add,
            remove = remove,
            editNote = { photo, note -> run { repo.editPeriodPhotoNote(photo.id, note) } },
            replace = { photo -> document(goal, photo) },
            today = today
        )
    }

    model.periods.find { it.id == editId }?.let { goal ->
        PeriodEditor(
            goal,
            model.periodPhotos(goal.id).isNotEmpty(),
            periodStart(model.span.date, goal.kind),
            { editId = null }
        ) { title, target, value, delete, scheduledStart, unit ->
            val applyChange: suspend () -> Unit = {
                val removed = repo.revisePeriod(goal, title, target, value, delete, scheduledStart, unit)
                editId = null
                if (removed.isNotEmpty()) withContext(Dispatchers.IO) {
                    removed.forEach { photoFile(context, it.id).delete() }
                }
            }
            val key = app.daynu.social.PublishedAchievementsStore.periodKey(goal.id)
            val postId = publishedPosts[key]
            if (postId != null && app.daynu.social.PublishedAchievementsStore.isPeriodInvalidated(value, target, delete) && onBeforeInvalidatePublished != null) {
                editId = null
                onBeforeInvalidatePublished(key, postId, applyChange)
            } else {
                run(applyChange)
            }
        }
    }

    // Modern ModalBottomSheet for creating goals (replaces cramped AlertDialog)
    if (editor) {
        var title by rememberSaveable { mutableStateOf("") }
        var amount by rememberSaveable { mutableStateOf("4") }
        var unit by rememberSaveable { mutableStateOf("") }
        var multiple by rememberSaveable { mutableStateOf(false) }
        var scheduledStart by rememberSaveable(kind) { mutableStateOf<String?>(null) }
        val scheduled = scheduledStart?.let(LocalDate::parse)
        val quickUnits = listOf("días", "págs", "min", "km", "€")

        ModalBottomSheet(
            onDismissRequest = { editor = false },
            containerColor = Panel,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.period_new, periodName(kind)),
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
                FuturePeriodPicker(kind, date, scheduled) { scheduledStart = it.toString() }
                if (scheduled != null) {
                    TextButton(onClick = { scheduledStart = null }) {
                        Text(if (kind == "Semana") stringResource(R.string.period_use_week) else stringResource(R.string.period_use_month))
                    }
                }
                Toggle(stringResource(R.string.period_multiple), multiple) { multiple = it }
                if (multiple) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = amount,
                            onValueChange = { amount = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.goals_amount)) },
                            singleLine = true,
                            shape = DaynuRowShape,
                            modifier = Modifier.weight(0.42f)
                        )
                        OutlinedTextField(
                            value = unit,
                            onValueChange = { unit = it.take(32) },
                            label = { Text(stringResource(R.string.goals_unit_example)) },
                            singleLine = true,
                            shape = DaynuRowShape,
                            modifier = Modifier.weight(0.58f)
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        quickUnits.forEach { preset ->
                            DaynuPill(
                                text = preset,
                                containerColor = if (unit == preset) GoldSoft else SurfaceHigh,
                                contentColor = if (unit == preset) Gold else Muted,
                                onClick = { unit = preset }
                            )
                        }
                    }
                }
                DaynuPrimaryButton(
                    onClick = {
                        run {
                            repo.addPeriod(kind, title, if (multiple) unit else "", if (multiple) requireNotNull(amount.toIntOrNull()) else 1, scheduled)
                            editor = false
                        }
                    },
                    enabled = title.isNotBlank() && (scheduled == null || scheduled > date) && (!multiple || ((amount.toIntOrNull() ?: 0) > 0 && unit.isNotBlank())),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (scheduled == null) stringResource(R.string.period_create) else stringResource(R.string.period_schedule), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun PeriodMemoryActions(
    goal: PeriodGoal,
    model: Model,
    active: Boolean,
    open: () -> Unit,
    document: (PeriodGoal, Photo?) -> Unit,
    publish: ((PeriodGoal) -> Unit)?,
    publishedPosts: Map<String, String> = emptyMap(),
    openPublishedPost: ((String) -> Unit)? = null,
    onProposeWithFriend: (() -> Unit)? = null
) {
    val photos = model.periodPhotos(goal.id)
    val savedToday = active && photos.any { it.memoryDay == model.span?.key }
    if (photos.isNotEmpty()) {
        DaynuPill(
            text = if (savedToday) stringResource(R.string.period_saved_memories, photos.size) else stringResource(R.string.period_view_memories, photos.size),
            containerColor = LavenderSoft,
            contentColor = Lavender,
            onClick = open
        )
    }
    if (active && !savedToday) {
        DaynuPill(
            text = stringResource(R.string.goals_today_memory),
            containerColor = SurfaceHigh,
            contentColor = Gold,
            onClick = { document(goal, null) }
        )
    }
    if (active && onProposeWithFriend != null) {
        DaynuPill(
            text = stringResource(R.string.shared_goal_do_with_friend),
            containerColor = SurfaceHigh,
            contentColor = Lavender,
            onClick = onProposeWithFriend
        )
    }
    if (goal.value >= goal.target && publish != null) {
        val postId = publishedPosts[app.daynu.social.PublishedAchievementsStore.periodKey(goal.id)]
        if (postId != null && openPublishedPost != null) {
            DaynuPill(
                text = stringResource(R.string.today_published_short),
                containerColor = GoldSoft,
                contentColor = Gold,
                onClick = { openPublishedPost(postId) },
                leading = { CheckIcon(tint = Gold, size = 12.dp) }
            )
        } else {
            DaynuPill(
                text = stringResource(R.string.today_share_short),
                containerColor = GoldSoft,
                contentColor = Gold,
                onClick = { publish(goal) },
                leading = { SparkIcon(tint = Gold, size = 12.dp) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DayJournal(
    model: Model,
    repo: Repository,
    run: RunAction,
    selected: String,
    back: () -> Unit,
    edit: (GoalForm) -> Unit,
    document: (String, String?) -> Unit,
    openPeriod: (PeriodGoal) -> Unit,
    publish: ((Goal) -> Unit)? = null,
    publishedPosts: Map<String, String> = emptyMap(),
    openPublishedPost: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val goals = model.goals(selected)
    val day = model.day(selected)
    val history = selected < model.prefs!!.latestDay
    var correction by rememberSaveable(selected) { mutableStateOf(false) }
    var commenting by rememberSaveable(selected) { mutableStateOf(false) }
    val archive = remember { Archive(context, repo) }
    val removePhoto: (Photo) -> Unit = { photo ->
        run { withContext(Dispatchers.IO) { archive.removePhoto(photo, selected, history) } }
    }

    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            DaynuTopBar(
                title = stringResource(R.string.history_month).trimStart('‹', ' '),
                onBack = back,
                backDescription = stringResource(R.string.common_back_nav),
                trailing = if (history) ({
                    DaynuPill(
                        text = if (correction) stringResource(R.string.history_end_correction) else stringResource(R.string.history_correct),
                        containerColor = if (correction) GoldSoft else SurfaceHigh,
                        contentColor = if (correction) Gold else Muted,
                        onClick = { correction = !correction }
                    )
                }) else null
            )
            Spacer(Modifier.height(4.dp))
            Text(
                localizedDate(context, LocalDate.parse(selected)),
                style = MaterialTheme.typography.displaySmall,
                color = Paper
            )
            FlowRow(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (selected in model.streakDays) {
                    DaynuPill(
                        text = stringResource(R.string.history_documented),
                        containerColor = GoldSoft,
                        contentColor = Gold,
                        leading = { SparkIcon(tint = Gold, size = 13.dp) }
                    )
                }
                if (day?.edited == true) {
                    DaynuPill(text = stringResource(R.string.history_edited), containerColor = SurfaceHigh, contentColor = Muted)
                }
            }
            if (!day?.note.isNullOrBlank()) {
                Text(
                    day!!.note,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Paper,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
            if (goals.isEmpty() && selected !in model.documentedDays) {
                Text(
                    stringResource(R.string.history_empty),
                    color = Muted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        }

        if (model.photosOn(selected).isNotEmpty()) item {
            DaynuSectionLabel(stringResource(R.string.history_memories), color = Lavender)
            Spacer(Modifier.height(8.dp))
            Gallery(model.photosOn(selected), !model.locked, removePhoto, large = true)
        }

        items(model.story.periodPhotosOn(selected).size, key = { model.story.periodPhotosOn(selected)[it].photo.id }) { index ->
            val item = model.story.periodPhotosOn(selected)[index]
            val period = requireNotNull(item.period)
            var viewing by rememberSaveable { mutableStateOf(false) }
            DaynuCard {
                DaynuSectionLabel(
                    if (period.kind == "Semana") stringResource(R.string.period_weekly) else stringResource(R.string.period_monthly),
                    color = Lavender
                )
                Text(period.title, style = MaterialTheme.typography.titleMedium)
                StoryImage(item.photo, Modifier.fillMaxWidth().aspectRatio(1.55f), stringResource(R.string.memory_open)) { viewing = true }
                if (item.photo.note.isNotBlank()) Text(item.photo.note, style = MaterialTheme.typography.bodyMedium)
                DaynuPill(
                    text = stringResource(R.string.story_open_goal),
                    containerColor = SurfaceHigh,
                    contentColor = Lavender,
                    onClick = { openPeriod(period) }
                )
            }
            if (viewing) PhotoViewer(item.photo, period.title, { viewing = false }, stringResource(R.string.story_open_goal)) {
                viewing = false; openPeriod(period)
            }
        }

        if (goals.isNotEmpty()) item { DaynuSectionLabel(stringResource(R.string.history_goals), color = Lavender) }
        val ordered = goals.sortedBy { it.status != DONE }
        items(ordered.size, key = { ordered[it].id }) { index ->
            val goal = ordered[index]
            DaynuCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(goal.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(
                        when (goal.status) {
                            DONE -> stringResource(R.string.goal_completed)
                            CANCELLED -> stringResource(R.string.goal_cancelled)
                            NOT_DONE -> stringResource(R.string.goal_not_done)
                            else -> if (history) stringResource(R.string.goal_not_done) else stringResource(R.string.goal_pending)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (goal.status == DONE) Gold else Muted
                    )
                }
                Gallery(model.goalPhotos(goal.id), !model.locked, removePhoto, large = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (goal.status == DONE && publish != null) {
                        val postId = publishedPosts[app.daynu.social.PublishedAchievementsStore.dailyKey(goal.id)]
                        if (postId != null && openPublishedPost != null) {
                            DaynuPill(
                                text = stringResource(R.string.today_published_short),
                                containerColor = GoldSoft,
                                contentColor = Gold,
                                onClick = { openPublishedPost(postId) },
                                leading = { CheckIcon(tint = Gold, size = 12.dp) }
                            )
                        } else {
                            DaynuPill(
                                text = stringResource(R.string.today_share_short),
                                containerColor = SurfaceHigh,
                                contentColor = Lavender,
                                onClick = { publish(goal) },
                                leading = { SparkIcon(tint = Lavender, size = 12.dp) }
                            )
                        }
                    }
                    if (!model.locked && (goal.status == DONE || !history || correction)) {
                        DaynuPill(
                            text = stringResource(R.string.memory_save),
                            containerColor = SurfaceHigh,
                            contentColor = Gold,
                            onClick = { document(selected, goal.id) }
                        )
                    }
                    if (correction) {
                        DaynuPill(
                            text = stringResource(R.string.common_edit_goal),
                            containerColor = SurfaceHigh,
                            contentColor = Paper,
                            onClick = { edit(GoalForm(selected, goal, true)) }
                        )
                    }
                }
            }
        }

        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (history && correction) {
                    DaynuPill(
                        text = stringResource(R.string.history_add_missing),
                        containerColor = GoldSoft,
                        contentColor = Gold,
                        onClick = { edit(GoalForm(selected, history = true)) }
                    )
                }
                if (!model.locked) {
                    DaynuPill(
                        text = if (day?.note.isNullOrBlank()) stringResource(R.string.history_save_phrase) else stringResource(R.string.history_edit_phrase),
                        containerColor = SurfaceHigh,
                        contentColor = Paper,
                        onClick = { commenting = true }
                    )
                    DaynuPill(
                        text = stringResource(R.string.history_add_photo),
                        containerColor = LavenderSoft,
                        contentColor = Lavender,
                        onClick = { document(selected, null) }
                    )
                }
            }
        }
    }

    if (commenting) {
        var note by rememberSaveable { mutableStateOf(day?.note.orEmpty()) }
        AlertDialog(
            onDismissRequest = { commenting = false },
            containerColor = Panel,
            title = { Text(stringResource(R.string.history_day_note)) },
            text = { OutlinedTextField(note, { note = it.take(2000) }, shape = DaynuRowShape) },
            confirmButton = {
                TextButton(onClick = { run { repo.note(selected, note, history); commenting = false } }) {
                    Text(stringResource(R.string.common_save), color = Gold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { commenting = false }) { Text(stringResource(R.string.common_back)) } }
        )
    }
}

@Composable
private fun Gallery(photos: List<Photo>, editable: Boolean, remove: (Photo) -> Unit, large: Boolean = false) {
    if (photos.isEmpty()) return
    if (large) BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cardWidth = if (photos.size == 1) maxWidth else minOf(maxWidth - 16.dp, 286.dp)
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(photos.size, key = { photos[it].id }) { i ->
                val photo = photos[i]
                Column(Modifier.width(cardWidth)) { PhotoMemory(photo, editable, true) { remove(photo) } }
            }
        }
    } else photos.forEach { photo ->
        key(photo.id) { PhotoMemory(photo, editable, false) { remove(photo) } }
    }
}

@Composable
private fun PhotoMemory(photo: Photo, editable: Boolean, large: Boolean, remove: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        containerColor = Panel,
        title = { Text(stringResource(R.string.memory_confirm_delete)) },
        confirmButton = { TextButton(onClick = { confirm = false; remove() }) { Text(stringResource(R.string.common_delete), color = DangerTint) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_back)) } }
    )
    if (large) {
        Box(Modifier.fillMaxWidth()) {
            StoryImage(photo, Modifier.fillMaxWidth().aspectRatio(1.55f), stringResource(R.string.memory_open_photo)) { expanded = true }
            if (editable) {
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(Night.copy(alpha = 0.68f))
                            .clickable(role = Role.Button) { menuOpen = true },
                        contentAlignment = Alignment.Center
                    ) {
                        MoreVertIcon(tint = Paper, size = 18.dp, contentDescription = stringResource(R.string.common_more_options))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.memory_remove), color = DangerTint) },
                            onClick = { menuOpen = false; confirm = true }
                        )
                    }
                }
            }
        }
        if (photo.note.isNotBlank()) {
            Text(photo.note, style = MaterialTheme.typography.bodyMedium, color = Paper, modifier = Modifier.padding(top = 8.dp))
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StoryImage(photo, Modifier.size(72.dp), stringResource(R.string.memory_open_photo)) { expanded = true }
            Column(Modifier.weight(1f)) {
                if (photo.note.isNotBlank()) Text(photo.note, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.memory_view)) }
            }
            if (editable) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        MoreVertIcon(tint = Muted, contentDescription = stringResource(R.string.common_more_options))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.memory_remove), color = DangerTint) },
                            onClick = { menuOpen = false; confirm = true }
                        )
                    }
                }
            }
        }
    }
    if (expanded) PhotoViewer(photo, stringResource(R.string.memory_title), { expanded = false })
}
