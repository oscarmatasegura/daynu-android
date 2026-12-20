package app.daynu.widget

import android.appwidget.AppWidgetManager
import android.content.*
import android.widget.RemoteViews
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.*
import androidx.glance.*
import androidx.glance.action.*
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.*
import androidx.glance.layout.*
import androidx.glance.text.*
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.unit.ColorProvider
import androidx.work.*
import app.daynu.*
import app.daynu.R
import app.daynu.data.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

private val dayKey = ActionParameters.Key<String>("day")
private val goalKey = ActionParameters.Key<String>("goal")
private val revisionKey = ActionParameters.Key<Long>("revision")
private val gold = ColorProvider(Color(0xFFFFD447))
private val light = ColorProvider(Color(0xFFF4F1F9))
private val muted = ColorProvider(Color(0xFFC5C0CE))
private val lavender = ColorProvider(Color(0xFFB4A0FF))

fun sunResource(progress: Progress) = when {
    progress.complete -> R.drawable.sun_full
    progress.fraction >= 0.5f -> R.drawable.sun_high
    progress.done > 0 -> R.drawable.sun_rising
    progress.total > 0 -> R.drawable.sun_start
    else -> R.drawable.sun_empty
}

private const val carouselLimit = 32
private val clockChanges = MutableStateFlow(0L)

internal fun Model.widgetRefreshData(): WidgetData {
    val span = span ?: return WidgetData()
    val pending = if (locked) emptyList() else goals(span.key).asSequence()
        .filter { it.status == PENDING }.take(carouselLimit).toList()
    return WidgetData(span, score(span.key), streak, pending, !locked)
}

class DaynuWidget : GlanceAppWidget(errorUiLayout = R.layout.widget_loading) {
    override val sizeMode = SizeMode.Responsive(setOf(DpSize(100.dp, 100.dp), DpSize(100.dp, 168.dp), DpSize(190.dp, 100.dp), DpSize(260.dp, 100.dp), DpSize(260.dp, 162.dp)))
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as DaynuApp
        val fontScale = app.widgetFontScale
        val instance = GlanceAppWidgetManager(context).getAppWidgetId(id)
        suspend fun snapshot(repo: Repository) = repo.widgetData(instance).let { it.copy(pending = it.pending.take(carouselLimit)) }
        val initial = snapshot(app.spaceManager.activeRepository())
        provideContent {
            val updates = remember(instance) {
                app.spaceManager.activeSpace.flatMapLatest { space ->
                    val repo = app.spaceManager.repositoryFor(space)
                    merge(
                        repo.db.invalidationTracker.createFlow("Preferences", "CutRule", "Day", "Goal", "Photo", "WidgetOption").map { Unit },
                        clockChanges.drop(1).map { Unit }
                    ).onStart { emit(Unit) }.flatMapLatest {
                        flow {
                            while (true) {
                                val current = snapshot(repo)
                                emit(current)
                                val end = current.span?.end ?: break
                                delay((end - System.currentTimeMillis()).coerceAtLeast(1))
                            }
                        }
                    }
                }.distinctUntilChanged()
            }
            val latest by updates.collectAsState(initial)
            val scale by fontScale.collectAsState()
            Face(latest, instance, scale)
        }
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        context.repository.dao.deleteWidget(GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
    }

    @Composable
    private fun Face(snapshot: WidgetData, instance: Int, fontScale: Float) {
        val size = LocalSize.current
        val layout = widgetLayout(size.width.value, size.height.value)
        val context = AppLanguage.context(LocalContext.current)
        val typography = WidgetTypography(layout == WidgetLayout.Roomy, fontScale)
        val open = actionStartActivity(Intent(context, MainActivity::class.java).setAction(MainActivity.TODAY))
        val add = actionStartActivity(Intent(context, MainActivity::class.java).setAction(MainActivity.ADD))
        val date = snapshot.span?.date?.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .withLocale(AppLanguage.effective(context)))
        val horizontal = layout == WidgetLayout.Wide || layout == WidgetLayout.Roomy
        val widgetSurface = if (snapshot.progress.complete) Color(0xFF1F1D2B) else Color(0xFF171720)
        Column(
            GlanceModifier.fillMaxSize().background(widgetSurface).cornerRadius(22.dp)
                .padding(horizontal = if (layout == WidgetLayout.Roomy) 18.dp else 12.dp, vertical = 10.dp),
            horizontalAlignment = if (horizontal) Alignment.Start else Alignment.CenterHorizontally
        ) {
            if (horizontal) {
                Row(GlanceModifier.fillMaxWidth().clickable(open), verticalAlignment = Alignment.CenterVertically) {
                    Text(date ?: "Daynu", GlanceModifier.defaultWeight(),
                        style = TextStyle(color = muted, fontSize = 11.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                    if (snapshot.streak.days > 0) StreakBadge(snapshot.streak, short = true)
                }
                Box(GlanceModifier.defaultWeight().fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(GlanceModifier.defaultWeight(), contentAlignment = Alignment.CenterStart) {
                            GoalPanel(snapshot, instance, typography, open, add)
                        }
                        Spacer(GlanceModifier.width(if (typography.roomy) 10.dp else 7.dp))
                        Column(GlanceModifier.width(if (typography.roomy) 120.dp else 78.dp).clickable(open),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            ProgressFace(snapshot, (size.height.value * if (typography.largeText) .40f else .53f).coerceIn(30f, if (typography.roomy) 105f else 68f).dp, typography.largeText)
                        }
                    }
                }
            } else {
                Text(date ?: "Daynu", GlanceModifier.clickable(open), style = TextStyle(color = muted, fontSize = 11.sp), maxLines = 1)
                Column(GlanceModifier.fillMaxWidth().defaultWeight().clickable(open),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalAlignment = Alignment.CenterVertically) {
                    ProgressFace(snapshot, largeText = typography.largeText)
                }
                if (snapshot.streak.days > 0) StreakBadge(snapshot.streak, short = true)
                if (layout == WidgetLayout.Tall) {
                    Spacer(GlanceModifier.height(5.dp))
                    GoalPanel(snapshot, instance, typography, open, add)
                }
            }
        }
    }

    @Composable
    private fun ColumnScope.ProgressFace(snapshot: WidgetData, sunHeight: Dp? = null, largeText: Boolean = false) {
        val context = AppLanguage.context(LocalContext.current)
        val sun = if (sunHeight != null) GlanceModifier.height(sunHeight) else GlanceModifier.defaultWeight()
        Image(ImageProvider(sunResource(snapshot.progress)), null, sun.fillMaxWidth())
        val score = snapshot.progress
        val label = when {
            score.total == 0 -> if (largeText) "0 / 0" else context.getString(R.string.widget_no_goals)
            largeText || score.total >= 100 -> "${score.done}/${score.total}"
            else -> context.getString(R.string.today_progress, score.done, score.total)
        }
        Text(label, GlanceModifier.semantics { contentDescription = context.getString(R.string.widget_progress_accessibility, score.done, score.total) },
            style = TextStyle(color = gold, fontSize = if (largeText) 16.sp else 18.sp, fontWeight = FontWeight.Bold), maxLines = 1)
    }

    @Composable
    private fun StreakBadge(streak: Streak, short: Boolean = false) {
        val context = AppLanguage.context(LocalContext.current)
        Column(horizontalAlignment = Alignment.End) {
            val label = context.resources.getQuantityString(R.plurals.streak_days, streak.days, streak.days)
            val count = when {
                short && streak.todayDocumented -> "✦ " + context.getString(R.string.widget_streak_short, streak.days)
                short -> context.getString(R.string.widget_streak_yesterday, streak.days)
                else -> label
            }
            Text(count, GlanceModifier.semantics {
                contentDescription = when {
                    streak.todayDocumented -> context.getString(R.string.widget_streak_accessibility, label, context.getString(R.string.today_documented))
                    streak.days > 0 -> context.getString(R.string.widget_streak_accessibility, label, context.getString(R.string.widget_until_yesterday))
                    else -> context.getString(R.string.widget_streak_empty)
                }
            }, style = TextStyle(color = if (streak.todayDocumented) gold else lavender, fontWeight = FontWeight.Bold, fontSize = 11.sp), maxLines = 1)
            if (!short && streak.days > 0) Text(context.getString(if (streak.todayDocumented) R.string.today_documented else R.string.widget_until_yesterday),
                style = TextStyle(color = muted, fontSize = 10.sp), maxLines = 1)
        }
    }

    @Composable
    private fun GoalPanel(snapshot: WidgetData, instance: Int, typography: WidgetTypography, open: Action, add: Action) {
        val context = AppLanguage.context(LocalContext.current)
        val items = snapshot.pending
        if (items.isNotEmpty()) {
            val rotate = items.size >= 2 && android.animation.ValueAnimator.areAnimatorsEnabled()
            val row = if (rotate) carousel(context, instance, items, typography)
                else goalRow(context, instance, items.first(), typography)
            AndroidRemoteViews(row, GlanceModifier.fillMaxWidth().height(typography.rowHeight.dp))
        } else {
            val score = snapshot.progress
            val label = when {
                snapshot.span == null -> context.getString(R.string.widget_open)
                score.complete -> context.getString(if (typography.largeText) R.string.widget_all_done else R.string.widget_day_done)
                score.total == 0 -> context.getString(R.string.widget_add_goal)
                score.pending > 0 -> context.resources.getQuantityString(R.plurals.widget_pending, score.pending, score.pending)
                else -> context.getString(R.string.widget_view_goals)
            }
            val canAdd = snapshot.open && score.pending == 0
            Column(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, GlanceModifier.fillMaxWidth()
                    .clickable(if (canAdd && score.total == 0) add else open).padding(vertical = 4.dp),
                    style = TextStyle(color = light, fontSize = if (typography.roomy && !typography.largeText) 23.sp else 15.sp,
                        fontWeight = FontWeight.Bold), maxLines = 2)
                if (score.pending > 0 && !typography.largeText && typography.roomy) {
                    Text(context.getString(R.string.widget_view_goals), GlanceModifier.clickable(open).padding(top = 3.dp),
                        style = TextStyle(color = lavender, fontSize = 12.sp), maxLines = 1)
                } else if (canAdd && score.total > 0) {
                    Text(context.getString(R.string.today_add), GlanceModifier.clickable(add).padding(top = 3.dp),
                        style = TextStyle(color = lavender, fontSize = 12.sp), maxLines = 1)
                }
            }
        }
    }

}

internal enum class WidgetLayout { Compact, Tall, Wide, Roomy }

internal fun widgetLayout(width: Float, height: Float): WidgetLayout = when {
    width >= 260 && height >= 162 -> WidgetLayout.Roomy
    width >= 190 -> WidgetLayout.Wide
    height >= 168 -> WidgetLayout.Tall
    else -> WidgetLayout.Compact
}

internal data class WidgetTypography(val roomy: Boolean, val fontScale: Float = 1f) {
    val largeText get() = fontScale >= 1.25f
    val rowHeight get() = if (roomy) 84 else 56
    val titleSp get() = if (roomy && !largeText) 21f else 17f
    val titleLines get() = if (largeText) 1 else if (roomy) 3 else 2
}

internal fun carousel(context: Context, instance: Int, goals: List<Goal>,
    typography: WidgetTypography = WidgetTypography(false)): android.widget.RemoteViews {
    val layout = if (typography.roomy) R.layout.carousel_roomy else R.layout.carousel
    val views = android.widget.RemoteViews(context.packageName, layout)
    views.removeAllViews(R.id.flip)
    for (goal in goals) views.addView(R.id.flip, goalRow(context, instance, goal, typography))
    return views
}

private fun goalRow(context: Context, instance: Int, goal: Goal, typography: WidgetTypography): android.widget.RemoteViews {
    val row = android.widget.RemoteViews(context.packageName, R.layout.carousel_item)
    row.setTextViewText(R.id.goal_title, goal.title)
    row.setInt(R.id.goal_title, "setMaxLines", typography.titleLines)
    row.setTextViewTextSize(R.id.goal_title, android.util.TypedValue.COMPLEX_UNIT_SP, typography.titleSp)
    val localized = AppLanguage.context(context)
    row.setTextViewText(R.id.goal_action, localized.getString(if (typography.largeText) R.string.widget_mark_short else R.string.widget_mark))
    row.setContentDescription(R.id.goal_card, localized.getString(R.string.widget_mark_goal, goal.title))
    val identity = android.net.Uri.Builder().scheme("daynu").authority("mark")
        .appendPath(instance.toString()).appendPath(goal.day).appendPath(goal.id)
        .appendPath(goal.revision.toString()).appendPath(context.activePersonalSpace.key).build()
    val intent = Intent(context, CarouselReceiver::class.java).setData(identity)
    val click = android.app.PendingIntent.getBroadcast(context, 0, intent, android.app.PendingIntent.FLAG_IMMUTABLE)
    row.setOnClickPendingIntent(R.id.goal_card, click)
    return row
}

class CarouselReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val parts = intent.data?.pathSegments ?: return
        if (parts.size !in 4..5) return
        val instance = parts[0].toIntOrNull() ?: return
        val revision = parts[3].toLongOrNull() ?: return
        val expectedSpace = parts.getOrNull(4)
        val result = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                if (AppWidgetManager.getInstance(context).getAppWidgetInfo(instance)?.provider ==
                    ComponentName(context, DaynuReceiver::class.java)) {
                    if (expectedSpace != null && expectedSpace != context.activePersonalSpace.key) {
                        refreshWidget(context, instance, clearTitles = true)
                    } else if (context.repository.markFromWidget(parts[1], parts[2], revision, instance)) {
                        app.daynu.reminders.requestReminderCheck(context)
                        requestRefresh(context)
                    } else {
                        refreshWidget(context, instance)
                    }
                }
            } finally { result.finish() }
        }
    }
}

class MarkAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val day = parameters[dayKey]
        val id = parameters[goalKey]
        val rev = parameters[revisionKey]
        if (day != null && id != null && rev != null) context.repository.markFromWidget(day, id, rev, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
        app.daynu.reminders.requestReminderCheck(context)
        refreshWidgets(context)
    }
}
class DaynuReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = DaynuWidget()
    override fun onEnabled(context: Context) { super.onEnabled(context); requestRefresh(context) }
    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WorkManager.getInstance(context).cancelAllWorkByTag("daynu-boundary")
    }
}
class ClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_BOOT_COMPLETED)) {
            clockChanges.update { it + 1 }
            requestRefresh(context, clockChanged = true)
            app.daynu.reminders.requestReminderCheck(context)
        }
    }
}
private fun installed(context: Context) = AppWidgetManager.getInstance(context)
    .getAppWidgetIds(ComponentName(context, DaynuReceiver::class.java)).isNotEmpty()

internal fun clearWidgetsForAccountSwitch(context: Context) {
    val host = AppWidgetManager.getInstance(context)
    val ids = host.getAppWidgetIds(ComponentName(context, DaynuReceiver::class.java))
    if (ids.isEmpty()) return
    val loading = RemoteViews(context.packageName, R.layout.widget_loading)
    ids.forEach { host.updateAppWidget(it, loading) }
}

fun requestRefresh(context: Context, clockChanged: Boolean = false) {
    if (installed(context)) WorkManager.getInstance(context).enqueueUniqueWork(
        if (clockChanged) "daynu-clock-refresh" else "daynu-refresh",
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(workDataOf("clockChanged" to clockChanged)).build()
    )
}

private val refreshLock = Mutex()

internal suspend fun refreshWidget(context: Context, instance: Int, clearTitles: Boolean = false) = refreshLock.withLock {
    val host = AppWidgetManager.getInstance(context)
    if (host.getAppWidgetInfo(instance)?.provider != ComponentName(context, DaynuReceiver::class.java)) return@withLock
    if (clearTitles && context.repository.widgetData(instance).pending.isEmpty()) {
        host.updateAppWidget(instance, RemoteViews(context.packageName, R.layout.widget_loading))
    }
    DaynuWidget().update(context, GlanceAppWidgetManager(context).getGlanceIdBy(instance))
}

internal suspend fun refreshInheritedWidgets(context: Context, clearTitles: Boolean) {
    AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, DaynuReceiver::class.java))
        .filter { context.repository.dao.widgetTitles(it) == null }
        .forEach { refreshWidget(context, it, clearTitles) }
}

suspend fun refreshWidgets(context: Context, clockChanged: Boolean = false) = refreshLock.withLock {
    if (!installed(context)) return@withLock
    val end = context.repository.widgetData().span?.end
    if (end != null) {
        val manager = WorkManager.getInstance(context)
        val name = "daynu-boundary-$end"
        val queued = manager.getWorkInfosByTagFlow("daynu-boundary").first()
        queued.filter { it.state == WorkInfo.State.ENQUEUED && name !in it.tags }.forEach { manager.cancelWorkById(it.id) }
        val work = OneTimeWorkRequestBuilder<RefreshWorker>().addTag("daynu-boundary").addTag(name)
            .setInitialDelay((end - System.currentTimeMillis()).coerceAtLeast(1), TimeUnit.MILLISECONDS).build()
        manager.enqueueUniqueWork(name, if (clockChanged) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, work)
    }
    DaynuWidget().updateAll(context)
}
class RefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try { refreshWidgets(applicationContext, clockChanged = inputData.getBoolean("clockChanged", false)); Result.success() }
        catch (e: java.io.IOException) { Result.retry() }
}

