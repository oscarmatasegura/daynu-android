package app.daynu

import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun SunArt(fraction: Float, complete: Boolean, celebration: Int, modifier: Modifier) {
    val rise by animateFloatAsState(fraction, daynuSpring(), label = "Altura del sol")
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(celebration) {
        if (celebration > 0) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(520))
        }
    }
    Canvas(modifier.clearAndSetSemantics {}) {
        val w = size.width
        val h = size.height
        val radius = min(w * .17f, h * .25f)
        val horizon = h * .78f
        val x = w * .54f
        val y = horizon + radius * (.58f - rise * 1.72f)
        val curve = Path().apply {
            moveTo(0f, horizon + h * .04f)
            cubicTo(w * .34f, horizon - h * .14f, w * .63f, horizon + h * .12f, w, horizon - h * .03f)
        }
        val sky = Path().apply { addPath(curve); lineTo(w, 0f); lineTo(0f, 0f); close() }
        clipPath(sky) {
            drawCircle(Gold.copy(alpha = if (complete) .12f else .065f), radius * (1.85f + pulse.value * .25f), Offset(x, y))
            drawCircle(Gold.copy(alpha = if (complete) .18f else .11f), radius * 1.32f, Offset(x, y))
            drawCircle(Gold, radius, Offset(x, y))
            if (complete) for (i in 0..8) {
                val angle = Math.PI + Math.PI * i / 8
                fun point(r: Float) = Offset(x + cos(angle).toFloat() * r, y + sin(angle).toFloat() * r)
                drawLine(Lavender, point(radius * 1.20f), point(radius * (1.38f + pulse.value * .20f)), 2.2.dp.toPx(), StrokeCap.Round)
            }
        }
        drawPath(curve, Lavender, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Today(
    model: Model,
    celebration: Int,
    settings: () -> Unit,
    edit: (GoalForm) -> Unit,
    quickAdd: (String) -> Unit,
    toggle: (Goal) -> Unit,
    dismissTip: () -> Unit,
    document: (Goal) -> Unit,
    dismissMemory: () -> Unit,
    showPhotos: (Goal) -> Unit,
    showReminderIntro: Boolean,
    configureReminders: () -> Unit,
    dismissReminderIntro: () -> Unit,
    acceptRoutine: (Routine, Boolean) -> Unit,
    skipRoutine: (Routine) -> Unit,
    manageRoutines: () -> Unit,
    publish: ((Goal) -> Unit)? = null,
    publishedPosts: Map<String, String> = emptyMap(),
    openPublishedPost: ((String) -> Unit)? = null,
    sharedGoals: List<app.daynu.social.SharedGoalItem> = emptyList(),
    onOpenSharedGoal: (app.daynu.social.SharedGoalItem) -> Unit = {}
) {
    val span = requireNotNull(model.span)
    val items = model.goals(span.key)
    val dueRoutines = remember(model, span.key) { model.dueRoutines(span.key) }
    val progress = model.score(span.key)
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val streak = model.streak
    val latestDone = items.filter { it.status == DONE }.maxByOrNull { it.finished ?: it.created }
    val dismissed = model.prefs?.memoryPromptDismissedDay == span.key
    var quickTitle by rememberSaveable(span.key) { mutableStateOf("") }
    var showStreakInfo by rememberSaveable { mutableStateOf(false) }

    val atmosphereAlpha by animateFloatAsState(
        targetValue = if (progress.complete) 0.16f else 0.05f + 0.09f * progress.fraction,
        animationSpec = daynuSpring(),
        label = "Atmósfera solar"
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Gold.copy(alpha = atmosphereAlpha),
                        Lavender.copy(alpha = 0.06f),
                        Color.Transparent
                    ),
                    center = Offset(780f, 180f),
                    radius = 900f
                )
            )
    ) {
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp)
        ) {
            // 1. Clean top bar + editorial Fraunces date/title
            item(key = "today-top") {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Brand()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(onClick = manageRoutines, modifier = Modifier.size(44.dp)) {
                            RoutineIcon(
                                tint = if (model.routines.any { it.active }) Lavender else Muted,
                                size = 21.dp,
                                contentDescription = stringResource(R.string.routines_title)
                            )
                        }
                        IconButton(onClick = settings, modifier = Modifier.size(44.dp)) {
                            SettingsIcon(
                                tint = Muted,
                                size = 22.dp,
                                contentDescription = stringResource(R.string.settings)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.nav_today),
                    style = MaterialTheme.typography.displaySmall,
                    color = Paper
                )
                Text(
                    text = span.date.format(
                        java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)
                            .withLocale(AppLanguage.effective(context))
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    color = Muted,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            // 2. Immersive Solar Horizon Hero (open atmospheric card + crystal-clear streak contract)
            item(key = "today-solar-hero") {
                val calendar = requireNotNull(model.calendar)
                val zone = ZoneId.systemDefault()
                val home = Instant.ofEpochMilli(span.end).atZone(calendar.zone).toLocalTime()
                val local = if (zone.rules != calendar.zone.rules) {
                    stringResource(R.string.today_local_end, localizedTime(context, Instant.ofEpochMilli(span.end).atZone(zone).toLocalTime()))
                } else ""
                val rise = if (progress.total == 0) 0f else .10f + .90f * progress.fraction
                val largeText = LocalDensity.current.fontScale >= 1.3f

                DaynuCard(
                    color = SurfaceLow.copy(alpha = 0.86f),
                    border = BorderStroke(0.75.dp, if (progress.complete) Gold.copy(alpha = 0.30f) else Hairline),
                    padding = 16.dp,
                    spacing = 12.dp
                ) {
                    val summary: @Composable () -> Unit = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = if (progress.total == 0) stringResource(R.string.today_prompt) else progressLabel(context, progress),
                                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = TabularFeatures),
                                color = Paper
                            )
                            Text(
                                text = stringResource(R.string.today_until, localizedTime(context, home)) + local,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TabularFeatures),
                                color = Muted
                            )
                        }
                    }

                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (progress.total == 0 || maxWidth < 270.dp || largeText) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SunArt(rise, progress.complete, celebration, Modifier.fillMaxWidth().height(if (progress.total == 0) 74.dp else 52.dp))
                                summary()
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.weight(1f)) { summary() }
                                SunArt(rise, progress.complete, celebration, Modifier.width(104.dp).height(54.dp))
                            }
                        }
                    }

                    // Streak clarity strip — preserves exact photo-documented streak contract
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        when {
                            streak.todayDocumented -> {
                                DaynuPill(
                                    text = stringResource(R.string.streak_sealed_today, streak.days),
                                    containerColor = GoldSoft,
                                    contentColor = Gold,
                                    onClick = { showStreakInfo = true },
                                    leading = { SparkIcon(tint = Gold, size = 14.dp) }
                                )
                            }
                            !model.locked && latestDone != null && !dismissed -> {
                                val nextDay = streak.days + 1
                                DaynuPill(
                                    text = stringResource(R.string.streak_seal_cta, nextDay),
                                    containerColor = Gold,
                                    contentColor = Night,
                                    onClick = { document(latestDone) },
                                    leading = {
                                        Icon(
                                            painterResource(R.drawable.ic_camera),
                                            contentDescription = null,
                                            tint = Night,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                )
                            }
                            streak.days > 0 -> {
                                DaynuPill(
                                    text = "${pluralStringResource(R.plurals.streak_days, streak.days, streak.days)} · ${stringResource(R.string.streak_yesterday)}",
                                    containerColor = LavenderSoft,
                                    contentColor = Lavender,
                                    onClick = { showStreakInfo = true },
                                    leading = { SparkIcon(tint = Lavender, size = 13.dp) }
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = progress.complete, enter = fadeIn(), exit = fadeOut()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.today_day_complete_banner),
                                style = MaterialTheme.typography.labelLarge,
                                color = Gold
                            )
                            if (model.routines.any { it.active }) {
                                Text(
                                    text = stringResource(R.string.today_tomorrow_seed_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted
                                )
                            }
                        }
                    }
                }
            }

            // 3. Inline Quick-Add bar (1-tap capture without modal friction)
            item(key = "today-quick-add") {
                if (model.locked) {
                    DaynuCard(color = LavenderSoft, border = null, padding = 12.dp) {
                        Text(stringResource(R.string.today_locked), color = Lavender, style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    fun submitInline() {
                        val cleaned = quickTitle.trim()
                        if (cleaned.isNotEmpty()) {
                            if (model.prefs?.haptics == true) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            quickAdd(cleaned)
                            quickTitle = ""
                        }
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = Panel,
                        border = BorderStroke(0.75.dp, if (quickTitle.isNotBlank()) Gold.copy(alpha = 0.45f) else Hairline)
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                if (quickTitle.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.today_quick_add_placeholder),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = Muted.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = quickTitle,
                                    onValueChange = { quickTitle = it.take(200) },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = Paper,
                                        fontFamily = NunitoFont,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    cursorBrush = SolidColor(Gold),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { submitInline() }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (quickTitle.isNotBlank()) {
                                FilledIconButton(
                                    onClick = ::submitInline,
                                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Gold, contentColor = Night),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    PlusIcon(tint = Night, size = 18.dp, contentDescription = stringResource(R.string.today_quick_add_submit))
                                }
                            } else {
                                IconButton(
                                    onClick = { edit(GoalForm(span.key)) },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    PlusIcon(tint = Gold, size = 20.dp, contentDescription = stringResource(R.string.today_quick_add_options))
                                }
                            }
                        }
                    }
                }
            }

            // 4. Today's goal list (clean tonal rows, compact photo & social pills preserving published access)
            items(items, key = { it.id }) { goal ->
                val isDone = goal.status == DONE
                val isCancelled = goal.status == CANCELLED
                val cardColor by animateColorAsState(
                    targetValue = when {
                        isDone -> lerp(SurfaceLow, Gold, 0.06f)
                        isCancelled -> lerp(Night, SurfaceLow, 0.55f)
                        else -> SurfaceLow
                    },
                    label = "Goal surface"
                )
                val borderColor = when {
                    isDone -> Gold.copy(alpha = 0.22f)
                    isCancelled -> Hairline
                    else -> Hairline
                }
                val circleScale by animateFloatAsState(if (isDone) 1.04f else 1f, daynuSpring(), label = "Check scale")
                val photos = model.goalPhotos(goal.id)
                val publishedId = if (isDone && publish != null) {
                    publishedPosts[app.daynu.social.PublishedAchievementsStore.dailyKey(goal.id)]
                } else null

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = DaynuRowShape,
                    color = cardColor,
                    contentColor = Paper,
                    border = BorderStroke(0.75.dp, borderColor)
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Custom tactile circular check toggle
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .semantics { contentDescription = goal.title }
                                    .clickable(
                                        enabled = !model.locked && !isCancelled,
                                        role = Role.Checkbox
                                    ) {
                                        if (model.prefs?.haptics == true) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        toggle(goal)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .scale(circleScale)
                                        .clip(CircleShape)
                                        .background(if (isDone) Gold else Color.Transparent)
                                        .border(
                                            width = if (isDone) 0.dp else 1.8.dp,
                                            color = if (isCancelled) Muted.copy(alpha = 0.35f) else Lavender.copy(alpha = 0.72f),
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isDone) CheckIcon(tint = Night, size = 14.dp)
                                }
                            }

                            // Goal title (opens editor)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !model.locked) { edit(GoalForm(span.key, goal)) }
                                    .padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (isCancelled) stringResource(R.string.today_cancelled, goal.title) else goal.title,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        textDecoration = if (isCancelled) TextDecoration.LineThrough else TextDecoration.None
                                    ),
                                    color = when {
                                        isCancelled -> Muted
                                        isDone -> Paper.copy(alpha = 0.92f)
                                        else -> Paper
                                    }
                                )
                            }

                            // Photo count badge + camera button on completed goals
                            if (photos.isNotEmpty()) {
                                val memoriesLabel = pluralStringResource(R.plurals.goal_memories, photos.size, photos.size, goal.title)
                                DaynuPill(
                                    text = photos.size.toString(),
                                    containerColor = LavenderSoft,
                                    contentColor = Lavender,
                                    modifier = Modifier.semantics { contentDescription = memoriesLabel },
                                    onClick = { showPhotos(goal) }
                                )
                            }
                            if (isDone && !model.locked) {
                                IconButton(onClick = { document(goal) }, modifier = Modifier.size(40.dp)) {
                                    Icon(
                                        painterResource(R.drawable.ic_camera),
                                        contentDescription = stringResource(R.string.today_save_memory_goal, goal.title),
                                        tint = Gold,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        // Compact voluntary share / published pill (no 48dp bloat, preserves exact open & withdraw flows)
                        if (isDone && publish != null) {
                            Row(
                                Modifier.padding(start = 48.dp, top = 2.dp, bottom = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (publishedId != null && openPublishedPost != null) {
                                    DaynuPill(
                                        text = stringResource(R.string.today_published_short),
                                        containerColor = GoldSoft,
                                        contentColor = Gold,
                                        onClick = { openPublishedPost(publishedId) },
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
                        }
                    }
                }
            }

            // 5. Soft Routines for Today (D+1 anti-blank-screen motor; skippable without penalty)
            if (!model.locked && dueRoutines.isNotEmpty()) {
                item(key = "routines-header") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DaynuSectionLabel(stringResource(R.string.routines_today_section), color = Lavender)
                        Text(
                            text = stringResource(R.string.routines_manage),
                            style = MaterialTheme.typography.labelMedium,
                            color = Muted,
                            modifier = Modifier
                                .clip(DaynuPillShape)
                                .clickable(role = Role.Button, onClick = manageRoutines)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                items(dueRoutines, key = { "routine-${it.id}" }) { routine ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = DaynuRowShape,
                        color = SurfaceLow.copy(alpha = 0.72f),
                        border = BorderStroke(0.75.dp, Lavender.copy(alpha = 0.16f))
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // 1-tap complete directly
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(GoldSoft)
                                    .clickable(role = Role.Button) {
                                        if (model.prefs?.haptics == true) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        acceptRoutine(routine, true)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                CheckIcon(tint = Gold, size = 15.dp)
                            }
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clickable { acceptRoutine(routine, false) },
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = routine.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Paper,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = routineScheduleLabel(routine.daysMask),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted
                                )
                            }
                            IconButton(
                                onClick = { acceptRoutine(routine, false) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                PlusIcon(tint = Lavender, size = 17.dp, contentDescription = stringResource(R.string.routine_add_today))
                            }
                            IconButton(
                                onClick = { skipRoutine(routine) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                CloseIcon(tint = Muted, size = 15.dp, contentDescription = stringResource(R.string.routine_skip_today))
                            }
                        }
                    }
                }
            }

            // 6. Active shared goals for today
            if (sharedGoals.isNotEmpty()) {
                item(key = "shared-goals-header") {
                    DaynuSectionLabel(
                        stringResource(R.string.shared_goal_section_today),
                        color = Lavender,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                items(sharedGoals, key = { "shared-${it.id}" }) { shared ->
                    app.daynu.social.SharedGoalCard(shared) { onOpenSharedGoal(shared) }
                }
            }

            // 7. At most ONE subtle contextual helper card (never stack 3 banners)
            if (items.isNotEmpty() && model.prefs?.widgetTip == true) {
                item(key = "today-tip-widget") {
                    DaynuCard(color = Panel, padding = 14.dp, spacing = 8.dp) {
                        Text(stringResource(R.string.today_widget_intro), style = MaterialTheme.typography.titleSmall, color = Paper)
                        Text(stringResource(R.string.today_widget_help), style = MaterialTheme.typography.bodySmall, color = Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val manager = android.appwidget.AppWidgetManager.getInstance(context)
                            if (manager.isRequestPinAppWidgetSupported) {
                                DaynuPill(
                                    text = stringResource(R.string.today_widget_add),
                                    containerColor = Gold,
                                    contentColor = Night,
                                    onClick = {
                                        manager.requestPinAppWidget(
                                            android.content.ComponentName(context, app.daynu.widget.DaynuReceiver::class.java),
                                            null,
                                            null
                                        )
                                    }
                                )
                            }
                            DaynuPill(
                                text = stringResource(R.string.got_it),
                                containerColor = SurfaceHigh,
                                contentColor = Muted,
                                onClick = dismissTip
                            )
                        }
                    }
                }
            } else if (items.isNotEmpty() && showReminderIntro) {
                item(key = "today-tip-reminders") {
                    DaynuCard(color = Panel, padding = 14.dp, spacing = 8.dp) {
                        Text(stringResource(R.string.today_reminder_intro), style = MaterialTheme.typography.titleSmall, color = Paper)
                        Text(stringResource(R.string.today_reminder_tone), style = MaterialTheme.typography.bodySmall, color = Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DaynuPill(
                                text = stringResource(R.string.today_reminder_config),
                                containerColor = LavenderSoft,
                                contentColor = Lavender,
                                onClick = configureReminders
                            )
                            DaynuPill(
                                text = stringResource(R.string.not_now),
                                containerColor = SurfaceHigh,
                                contentColor = Muted,
                                onClick = dismissReminderIntro
                            )
                        }
                    }
                }
            }
        }
    }

    if (showStreakInfo) {
        AlertDialog(
            onDismissRequest = { showStreakInfo = false },
            containerColor = Panel,
            title = { Text(stringResource(R.string.streak_how_title), style = MaterialTheme.typography.headlineSmall) },
            text = { Text(stringResource(R.string.streak_how_body), style = MaterialTheme.typography.bodyMedium, color = Muted) },
            confirmButton = {
                TextButton(onClick = { showStreakInfo = false }) {
                    Text(stringResource(R.string.got_it), color = Gold, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

data class GoalForm(val date: String, val original: Goal? = null, val history: Boolean = false)

fun pickDate(context: Context, date: LocalDate, max: LocalDate, select: (LocalDate) -> Unit) {
    DatePickerDialog(
        context,
        { _, y, m, d -> select(LocalDate.of(y, m + 1, d)) },
        date.year,
        date.monthValue - 1,
        date.dayOfMonth
    ).apply {
        datePicker.maxDate = max.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1
    }.show()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GoalEditor(
    form: GoalForm,
    model: Model,
    repo: Repository,
    run: RunAction,
    close: () -> Unit,
    celebrate: () -> Unit,
    publishedPosts: Map<String, String> = emptyMap(),
    onBeforeInvalidatePublished: ((String, String, suspend () -> Unit) -> Unit)? = null,
    undo: suspend (Removal) -> Unit
) {
    val current = form.original
    val context = LocalContext.current
    var title by rememberSaveable { mutableStateOf(current?.title ?: "") }
    var status by rememberSaveable { mutableStateOf(current?.status ?: if (form.history) DONE else PENDING) }
    var date by rememberSaveable { mutableStateOf(form.date) }
    var alsoRoutine by rememberSaveable { mutableStateOf(false) }
    var routineMask by rememberSaveable { mutableIntStateOf(127) }
    var confirm by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }

    fun save() {
        if (saving) return
        val doSave: suspend () -> Unit = {
            saving = true
            try {
                val reward = if (current == null) {
                    val celebrated = repo.add(date, title, status == DONE, form.history)
                    if (!form.history && alsoRoutine) {
                        val normalized = title.trim().lowercase()
                        if (model.routines.none { it.title.trim().lowercase() == normalized }) {
                            repo.addRoutine(title, routineMask)
                        }
                    }
                    celebrated
                } else {
                    repo.edit(current, title, status, form.history, date)
                }
                if (reward) celebrate()
                close()
            } finally {
                saving = false
            }
        }
        val key = current?.let { app.daynu.social.PublishedAchievementsStore.dailyKey(it.id) }
        val postId = key?.let { publishedPosts[it] }
        if (current != null && current.status == DONE && status != DONE && key != null && postId != null && onBeforeInvalidatePublished != null) {
            close()
            onBeforeInvalidatePublished(key, postId, doSave)
        } else {
            run(doSave)
        }
    }

    ModalBottomSheet(
        onDismissRequest = close,
        containerColor = Panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (form.history) stringResource(R.string.history_correct)
                else if (current == null) stringResource(R.string.today_add_plain)
                else stringResource(R.string.common_edit_goal),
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
            if (current == null && !form.history) {
                val recent = model.goals.asReversed().map { it.title }.distinct().filter { it != title }.take(4)
                if (recent.isNotEmpty()) {
                    DaynuSectionLabel(stringResource(R.string.common_recent), color = Lavender)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        recent.forEach { SuggestionChip(onClick = { title = it }, label = { Text(it, maxLines = 1) }) }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val states = when {
                    form.history -> listOf(
                        DONE to stringResource(R.string.goal_did),
                        (if (current?.status == PENDING) PENDING else NOT_DONE) to stringResource(R.string.goal_did_not)
                    ) + if (current != null) listOf(CANCELLED to stringResource(R.string.goal_cancelled)) else emptyList()
                    current == null -> listOf(
                        PENDING to stringResource(R.string.goal_to_do),
                        DONE to stringResource(R.string.goal_done_already)
                    )
                    else -> listOf(
                        PENDING to stringResource(R.string.goal_pending),
                        DONE to stringResource(R.string.goal_done),
                        CANCELLED to stringResource(R.string.goal_cancelled)
                    )
                }
                states.forEach { (value, label) -> FilterChip(status == value, { status = value }, label = { Text(label) }) }
            }
            if (current == null && !form.history) {
                Toggle(stringResource(R.string.routine_save_as_routine), alsoRoutine) { alsoRoutine = it }
                if (alsoRoutine) {
                    DayOfWeekSelector(daysMask = routineMask, onChange = { routineMask = it })
                }
            }
            if (form.history) {
                TextButton(onClick = {
                    pickDate(
                        context,
                        LocalDate.parse(date),
                        LocalDate.parse(model.prefs!!.latestDay).let {
                            if (form.original == null || model.locked) it.minusDays(1) else it
                        }
                    ) { date = it.toString() }
                }) { Text(stringResource(R.string.today_goal_day, localizedDate(context, LocalDate.parse(date)))) }
            }
            DaynuPrimaryButton(
                onClick = { if (form.history) confirm = "save" else save() },
                enabled = title.isNotBlank() && !saving,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.common_save), fontWeight = FontWeight.Bold) }
            if (current != null) {
                TextButton(
                    onClick = { confirm = "delete" },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) { Text(stringResource(R.string.common_delete_goal), color = DangerTint) }
            }
        }
    }

    if (confirm.isNotEmpty()) {
        val delete = confirm == "delete"
        val dates = listOf(form.date, date).distinct()
        val preview = dates.joinToString("\n") { key ->
            val goals = model.goals(key).filter { it.id != current?.id }.toMutableList()
            if (!delete && key == date) goals += Goal(day = key, title = title, status = status, created = 0)
            val existing = model.day(key)
            val day = if (delete) existing?.copy(removed = existing.removed + 1) else existing
            val before = model.score(key)
            val after = progress(day, goals)
            val beforeLabel = progressLabel(context, before)
            val afterLabel = progressLabel(context, after)
            "${localizedDate(context, LocalDate.parse(key))} · $beforeLabel → $afterLabel"
        }
        AlertDialog(
            onDismissRequest = { confirm = "" },
            containerColor = Panel,
            title = { Text(if (delete) stringResource(R.string.goal_confirm_delete) else stringResource(R.string.goal_confirm_correction)) },
            text = {
                Text(
                    (if (delete) stringResource(R.string.goal_delete_warning) else "") +
                        preview +
                        if (!delete && date != form.date && current != null && model.goalPhotos(current.id).isNotEmpty()) {
                            stringResource(R.string.goal_move_photos)
                        } else ""
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = ""
                    if (delete && current != null) {
                        val doDelete: suspend () -> Unit = {
                            val removed = repo.remove(current, form.history)
                            close()
                            undo(removed)
                        }
                        val key = app.daynu.social.PublishedAchievementsStore.dailyKey(current.id)
                        val postId = publishedPosts[key]
                        if (postId != null && onBeforeInvalidatePublished != null) {
                            close()
                            onBeforeInvalidatePublished(key, postId, doDelete)
                        } else {
                            run(doDelete)
                        }
                    } else save()
                }) { Text(if (delete) stringResource(R.string.common_delete) else stringResource(R.string.common_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text(stringResource(R.string.common_back)) } }
        )
    }
}
