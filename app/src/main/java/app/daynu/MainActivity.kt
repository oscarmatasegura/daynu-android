package app.daynu

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.app.TimePickerDialog
import android.content.*
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import app.daynu.data.*
import app.daynu.social.PublishGoalScreen
import app.daynu.social.SocialConfig
import app.daynu.social.SocialGoal
import app.daynu.social.SocialHub
import app.daynu.social.SocialSummary
import app.daynu.social.SocialPush
import app.daynu.social.SocialTabIcon
import app.daynu.social.SocialUnread
import app.daynu.social.fetchSocialUnread
import app.daynu.social.listSharedGoals
import app.daynu.social.json
import app.daynu.social.objects
import app.daynu.widget.requestRefresh
import app.daynu.widget.widgetRefreshData
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

val Gold = Color(0xFFFFD447)
val Lavender = Color(0xFFB4A0FF)
val Night = Color(0xFF171720)
val Panel = Color(0xFF242431)
val Muted = Color(0xFFC5C0CE)
val Paper = Color(0xFFF6F3FA)
typealias RunAction = (suspend () -> Unit) -> Unit

private data class SpaceState(val space: PersonalSpace, val repo: Repository, val model: Model)

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.context(newBase))
    }

    companion object {
        const val ADD = "app.daynu.ADD"
        const val TODAY = "app.daynu.TODAY"
        const val MEMORY = "app.daynu.MEMORY"
        const val SOCIAL_MESSAGES = "app.daynu.SOCIAL_MESSAGES"
        const val SOCIAL_ACTIVITY = "app.daynu.SOCIAL_ACTIVITY"
        const val SHARED_GOAL = "app.daynu.SHARED_GOAL"
        const val EXTRA_SHARED_GOAL_ID = "shared_goal_id"
        const val EXTRA_SHARED_GOAL_PEER_ID = "shared_goal_peer_id"
    }
    private val pulse = MutableStateFlow(0)
    private var entry by mutableStateOf<Pair<String?, Long>>(null to 0L)
    private var sharedGoalTarget by mutableStateOf<Pair<String, String>?>(null)
    private var invite by mutableStateOf<String?>(null)
    private val clockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            pulse.value++
            app.daynu.reminders.requestReminderCheck(context)
        }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.rgb(23,23,32)))
        entry = intent.action to (savedInstanceState?.getLong("entrySequence") ?: SystemClock.elapsedRealtime())
        sharedGoalTarget = if (savedInstanceState == null) readSharedGoalTarget(intent) else {
            val savedId = savedInstanceState.getString("sharedGoalId")
            val savedPeer = savedInstanceState.getString("sharedGoalPeerId")
            if (!savedId.isNullOrBlank() && !savedPeer.isNullOrBlank()) savedId to savedPeer else null
        }
        invite = if (savedInstanceState == null) readInvitation(intent) else savedInstanceState.getString("socialInvite")
        val filter = IntentFilter().apply { addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED) }
        registerReceiver(clockReceiver, filter)
        val updates = spaceManager.activeSpace.flatMapLatest { space ->
            val activeRepo = spaceManager.repositoryFor(space)
            merge(
                activeRepo.db.invalidationTracker.createFlow("CutRule", "Preferences", "Day", "Goal", "PeriodGoal", "Photo",
                    "PersonalProfile", "MonthCover", "Highlight", "Routine", "RoutineSkip"),
                pulse.map { emptySet<String>() }
            ).runningFold(null as Model?) { previous, changed ->
                activeRepo.read(previous, changed).also { current ->
                    val mayAffectWidget = previous != null && (
                        previous.span != current.span || previous.locked != current.locked ||
                            previous.streakDays != current.streakDays || "Day" in changed || "Goal" in changed
                        )
                    if (previous != null && mayAffectWidget && previous.widgetRefreshData() != current.widgetRefreshData()) {
                        requestRefresh(this)
                    }
                    if (previous != null && changed.isNotEmpty() && space is PersonalSpace.Account) {
                        app.daynu.sync.CloudSyncScheduler.schedule(this, space.userId, immediate = false)
                    }
                }
            }.filterNotNull().map { Result.success(SpaceState(space, activeRepo, it)) }
        }
            .catch { error -> emit(Result.failure(error)) }
            .shareIn(lifecycleScope, SharingStarted.Eagerly, replay = 1)
        setContent {
            DaynuTheme {
                val load by updates.collectAsStateWithLifecycle(null)
                val state = load?.getOrNull()
                val model = state?.model
                LaunchedEffect(model?.span?.end, pulse.collectAsState().value) {
                    val end = model?.span?.end ?: return@LaunchedEffect
                    delay((end - System.currentTimeMillis()).coerceAtLeast(1))
                    pulse.value++
                }
                Surface(Modifier.fillMaxSize(), color = Night) {
                    if (load?.isFailure == true) {
                        Column(Modifier.systemBarsPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Brand()
                            SectionTitle(stringResource(R.string.history_error))
                            Text(stringResource(R.string.history_error_retry))
                            OutlinedButton(onClick = { recreate() }) { Text(stringResource(R.string.common_retry)) }
                        }
                    } else state?.let {
                        DaynuScreen(
                            it.model, it.repo, it.space, entry, invite,
                            sharedGoalIntentTarget = sharedGoalTarget,
                            clearSharedGoalIntentTarget = { sharedGoalTarget = null }
                        ) { invite = null }
                    }
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        pulse.value++
        app.daynu.reminders.requestReminderCheck(this)
        SocialPush.schedule(this)
        val active = spaceManager.currentSpace
        if (active is PersonalSpace.Account) {
            app.daynu.sync.CloudSyncScheduler.schedule(this, active.userId, immediate = false)
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        entry = intent.action to maxOf(SystemClock.elapsedRealtime(), entry.second + 1)
        readSharedGoalTarget(intent)?.let { sharedGoalTarget = it }
        readInvitation(intent)?.let { invite = it }
    }
    private fun readSharedGoalTarget(intent: Intent): Pair<String, String>? {
        if (intent.action != SHARED_GOAL) return null
        val goalId = intent.getStringExtra(EXTRA_SHARED_GOAL_ID)?.trim().orEmpty()
        val peerId = intent.getStringExtra(EXTRA_SHARED_GOAL_PEER_ID)?.trim().orEmpty()
        return if (goalId.isNotEmpty() && peerId.isNotEmpty()) goalId to peerId else null
    }
    private fun readInvitation(intent: Intent) = if (intent.action == Intent.ACTION_VIEW) SocialConfig.readInvite(intent.data) else null
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("entrySequence", entry.second)
        outState.putString("socialInvite", invite)
        outState.putString("sharedGoalId", sharedGoalTarget?.first)
        outState.putString("sharedGoalPeerId", sharedGoalTarget?.second)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() { unregisterReceiver(clockReceiver); super.onDestroy() }
}

@Composable
fun DaynuScreen(
    model: Model,
    repo: Repository,
    space: PersonalSpace,
    entry: Pair<String?, Long>,
    invite: String? = null,
    sharedGoalIntentTarget: Pair<String, String>? = null,
    clearSharedGoalIntentTarget: () -> Unit = {},
    clearInvite: () -> Unit = {}
) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }
    val social = (context.applicationContext as DaynuApp).socialClient
    var socialGoal by remember(space.key) { mutableStateOf<SocialGoal?>(null) }
    var socialSummary by remember { mutableStateOf(SocialSummary()) }
    var socialRouteRequest by remember { mutableStateOf("" to 0L) }
    var socialBackToProfile by rememberSaveable { mutableStateOf(false) }
    val socialSession by (social?.session?.collectAsState() ?: remember { mutableStateOf(null) })
    var sharedGoals by remember(socialSession?.id) { mutableStateOf<List<app.daynu.social.SharedGoalItem>>(emptyList()) }
    var sharedGoalsRefresh by remember(socialSession?.id) { mutableIntStateOf(0) }
    var sharedGoalsLoadedAt by remember(socialSession?.id) { mutableLongStateOf(0L) }
    var sharedGoalsLastRefresh by remember(socialSession?.id) { mutableIntStateOf(-1) }
    var activeSharedGoal by remember(socialSession?.id) { mutableStateOf<Pair<String, String>?>(null) }
    var proposingSharedGoalTitle by remember(socialSession?.id) { mutableStateOf<String?>(null) }
    var proposingSharedGoalPeer by remember(socialSession?.id) { mutableStateOf<Pair<String, String>?>(null) }
    var openSharedTabTrigger by rememberSaveable { mutableLongStateOf(0L) }
    var sharedGoalBusy by remember(socialSession?.id) { mutableStateOf(false) }
    var managingRoutines by rememberSaveable(space.key) { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf("Hoy") }
    LaunchedEffect(social, socialSession?.id, sharedGoalsRefresh, tab) {
        val owner = socialSession?.id
        if (social == null || owner == null) {
            sharedGoals = emptyList()
            sharedGoalsLoadedAt = 0L
            return@LaunchedEffect
        }
        val now = SystemClock.elapsedRealtime()
        val forced = sharedGoalsRefresh != sharedGoalsLastRefresh
        if (!forced && sharedGoalsLoadedAt > 0L && now - sharedGoalsLoadedAt < 60_000L) {
            return@LaunchedEffect
        }
        try {
            val loaded = social.listSharedGoals(owner)
            sharedGoals = loaded
            sharedGoalsLoadedAt = SystemClock.elapsedRealtime()
            sharedGoalsLastRefresh = sharedGoalsRefresh
            val accountSpace = PersonalSpace.fromUserId(owner)
            if (accountSpace is PersonalSpace.Account) {
                val changed = app.daynu.reminders.ReminderStore(context, accountSpace).syncSharedGoals(loaded)
                if (changed) app.daynu.reminders.requestReminderCheck(context)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Keep existing in-memory list for the same owner if network is momentarily unavailable.
        }
    }
    val socialOwner = socialSession?.id
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var socialUnread by remember(socialOwner) { mutableStateOf<SocialUnread?>(null) }
    var unreadRefresh by remember(socialOwner) { mutableIntStateOf(0) }
    var focusPeriodId by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    var profileReset by rememberSaveable { mutableIntStateOf(0) }
    val pageState = rememberSaveableStateHolder()
    var editing by remember(space.key) { mutableStateOf<GoalForm?>(null) }
    var settings by rememberSaveable(space.key) { mutableStateOf(false) }
    var pendingMigration by remember(space.key) { mutableStateOf<LocalMigrationSummary?>(null) }
    var migrating by remember(space.key) { mutableStateOf(false) }

    LaunchedEffect(social) { social?.restore() }
    LaunchedEffect(socialOwner) {
        if (socialOwner != null) {
            SocialPush.schedule(context)
            app.daynu.sync.CloudSyncScheduler.schedule(context, socialOwner, immediate = true)
        }
    }
    LaunchedEffect(social, socialSession?.id) {
        val owner = socialSession?.id ?: return@LaunchedEffect
        social?.monitorEmailLanguage(owner, AppLanguage.effective(context).language)
    }
    val localProfileStats = remember(model.streak.days, model.bestStreak, model.activeDays, model.completedGoals) {
        app.daynu.social.LocalProfileStats(
            currentStreak = model.streak.days,
            bestStreak = model.bestStreak,
            activeDays = model.activeDays,
            completedGoals = model.completedGoals
        )
    }
    LaunchedEffect(social, socialOwner, model.profile.avatar) {
        val owner = socialOwner ?: return@LaunchedEffect
        val client = social ?: return@LaunchedEffect
        app.daynu.social.SocialProfileSync.syncAvatarIfNeeded(context, client, owner, model.profile.avatar)
    }
    LaunchedEffect(social, socialOwner, localProfileStats) {
        val owner = socialOwner ?: return@LaunchedEffect
        val client = social ?: return@LaunchedEffect
        app.daynu.social.SocialProfileSync.syncStatsIfNeeded(context, client, owner, localProfileStats)
    }
    LaunchedEffect(space.key) {
        pendingMigration = if (space is PersonalSpace.Account) {
            try { context.spaceManager.shouldOfferLocalMigration(space) } catch (_: Exception) { null }
        } else null
    }
    LaunchedEffect(social, socialSession?.id) {
        if (social == null) return@LaunchedEffect
        val owner = socialSession?.id
        socialSummary = social.memoryCache.get(owner)?.summary() ?: SocialSummary()
        try {
            if (owner != null) {
                social.preloadFeed(owner)?.let { socialSummary = it.summary() }
            } else {
                val status = social.rpc(null, "social_status") as org.json.JSONObject
                socialSummary = SocialSummary(
                    enabled = status.optBoolean("enabled"),
                    invitedOnly = status.optBoolean("invited_only", true),
                    eligible = false,
                    hasProfile = false,
                    profile = null,
                    acceptedFriends = 0,
                    pendingIncoming = 0,
                    loaded = true
                )
            }
        } catch (_: Exception) {
            // Social status refreshes again when opening Social or resuming.
        }
    }
    fun openSocialRoute(route: String, returnToProfile: Boolean = false) {
        if (social == null) return
        socialGoal = null
        settings = false
        socialBackToProfile = returnToProfile
        socialRouteRequest = route to SystemClock.elapsedRealtime()
        tab = "Social"
    }
    LaunchedEffect(social, socialOwner, lifecycle, socialSummary.hasProfile, unreadRefresh) {
        if (social == null || socialOwner == null) return@LaunchedEffect
        if (!socialSummary.hasProfile) {
            socialUnread = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var alertJob: Job? = null
            try {
                while (true) {
                    try {
                        val latest = social.fetchSocialUnread(socialOwner)
                        val previous = socialUnread
                        socialUnread = latest
                        if (previous != null) {
                            val newMessages = latest.unmutedMessages > previous.unmutedMessages
                            val newActivity = latest.activity > previous.activity
                            if (newMessages || newActivity) {
                                val label = when {
                                    newMessages && newActivity -> R.string.social_alert_both
                                    newMessages -> R.string.social_alert_messages
                                    else -> R.string.social_alert_activity
                                }
                                val route = when {
                                    newMessages && newActivity -> "feed"
                                    newMessages -> "chats"
                                    else -> "activity"
                                }
                                alertJob?.cancel()
                                alertJob = launch {
                                    val result = notices.showSnackbar(
                                        message = context.getString(label),
                                        actionLabel = context.getString(R.string.social_alert_open),
                                        withDismissAction = true,
                                        duration = SnackbarDuration.Short
                                    )
                                    if (result == SnackbarResult.ActionPerformed) openSocialRoute(route)
                                }
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Keep the last counts during a temporary connection failure.
                    }
                    delay(120_000)
                }
            } finally {
                alertJob?.cancel()
            }
        }
    }
    LaunchedEffect(tab, settings, socialGoal, socialOwner) {
        notices.currentSnackbarData?.dismiss()
    }
    LaunchedEffect(invite, model.prefs) {
        if (invite != null && model.prefs != null && social != null) {
            openSocialRoute("friends", returnToProfile = false)
        }
    }
    val publishedStore = remember(context) { app.daynu.social.PublishedAchievementsStore(context) }
    var publishedVersion by remember(socialOwner) { mutableIntStateOf(0) }
    val publishedPosts = remember(socialOwner, publishedVersion) { publishedStore.all(socialOwner) }
    var pendingWithdraw by remember(socialOwner) { mutableStateOf<Triple<String, String, suspend () -> Unit>?>(null) }
    var withdrawingPublished by remember(socialOwner) { mutableStateOf(false) }
    val openPublishedPost: ((String) -> Unit)? = social?.let { { postId ->
        openSocialRoute("post:$postId")
    } }
    val requestWithdrawBeforeChange: ((String, String, suspend () -> Unit) -> Unit)? =
        if (social != null && socialOwner != null) ({ key, postId, localAction ->
            pendingWithdraw = Triple(key, postId, localAction)
        }) else null
    val shareDaily: ((Goal) -> Unit)? = social?.let { {
        val key = app.daynu.social.PublishedAchievementsStore.dailyKey(it.id)
        val existing = publishedPosts[key]
        if (existing != null) openSocialRoute("post:$existing")
        else socialGoal = SocialGoal(it.title, "daily", model.goalPhotos(it.id), localKey = key)
    } }
    val sharePeriod: ((PeriodGoal) -> Unit)? = social?.let { {
        val key = app.daynu.social.PublishedAchievementsStore.periodKey(it.id)
        val existing = publishedPosts[key]
        if (existing != null) openSocialRoute("post:$existing")
        else socialGoal = SocialGoal(it.title, if (it.kind == "Semana") "weekly" else "monthly", model.periodPhotos(it.id), localKey = key)
    } }
    var guidedReminders by rememberSaveable(space.key) { mutableStateOf(false) }
    val reminderStore = remember(context, space.key) { app.daynu.reminders.ReminderStore(context, space) }
    val onboardingNotificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        app.daynu.reminders.requestReminderCheck(context, force = true)
        SocialPush.schedule(context, force = true)
    }
    var reminderIntroDismissed by rememberSaveable(space.key) { mutableStateOf(false) }
    var celebration by remember(space.key) { mutableIntStateOf(0) }
    var memoryDay by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    var memoryGoal by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    var memoryPeriod by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    var periodCaptureDay by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    var periodCaptureAt by rememberSaveable(space.key) { mutableLongStateOf(0L) }
    var periodReplacement by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    var dailyGallery by rememberSaveable(space.key) { mutableStateOf<String?>(null) }
    val archive = remember(context, repo, space.key) { Archive(context, repo, space) }
    val memorySaved = { scope.launch { notices.showSnackbar(context.getString(R.string.memory_saved_snack)) }; Unit }
    fun document(date: String, goal: String?) {
        memoryGoal = goal
        memoryDay = date
    }
    val run: RunAction = { block -> scope.launch {
        try { block(); app.daynu.reminders.requestReminderCheck(context) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { notices.showSnackbar(e.displayMessage(context, R.string.change_save_failed)) }
    }; Unit }
    val memoryCandidate = model.span?.let { span ->
        model.goals(span.key).filter { it.status == DONE }.maxByOrNull { it.finished ?: it.created }
    }
    var handledMemory by rememberSaveable { mutableLongStateOf(-1L) }
    LaunchedEffect(entry, memoryCandidate?.id, model.locked) {
        if (entry.first == MainActivity.MEMORY && !model.locked && handledMemory != entry.second) {
            memoryCandidate?.let {
                handledMemory = entry.second
                if (memoryDay == null && memoryPeriod == null) document(it.day, it.id)
            }
        }
    }
    var handledNavigation by rememberSaveable { mutableLongStateOf(-1L) }
    LaunchedEffect(entry, socialOwner, sharedGoalIntentTarget) {
        if (socialOwner != null && entry.second != handledNavigation) {
            when (entry.first) {
                MainActivity.SOCIAL_MESSAGES -> {
                    handledNavigation = entry.second
                    openSocialRoute("chats")
                }
                MainActivity.SOCIAL_ACTIVITY -> {
                    handledNavigation = entry.second
                    openSocialRoute("activity")
                }
                MainActivity.SHARED_GOAL -> {
                    val target = sharedGoalIntentTarget ?: return@LaunchedEffect
                    handledNavigation = entry.second
                    clearSharedGoalIntentTarget()
                    socialGoal = null; socialBackToProfile = false; clearInvite()
                    settings = false
                    tab = "Metas"
                    openSharedTabTrigger = maxOf(SystemClock.elapsedRealtime(), openSharedTabTrigger + 1L)
                    activeSharedGoal = target
                    sharedGoalsRefresh++
                }
            }
        }
    }
    LaunchedEffect(entry) {
        if (entry.second != handledNavigation && entry.first in setOf(MainActivity.ADD, MainActivity.TODAY, MainActivity.MEMORY)) {
            handledNavigation = entry.second
            socialGoal = null; socialBackToProfile = false; clearInvite()
            tab = "Hoy"; settings = false
            editing = if (entry.first == MainActivity.ADD && model.span != null) GoalForm(model.span.key) else null
        }
    }
    BackHandler(enabled = socialGoal != null || settings || tab != "Hoy") {
        if (socialGoal != null) { socialGoal = null; return@BackHandler }
        settings = false
        tab = if (focusPeriodId != null && tab == "Metas") "Perfil" else "Hoy"
        focusPeriodId = null
        socialBackToProfile = false
    }
    val goalsIconRings = remember(model.periods, model.span?.date, sharedGoals) {
        val today = model.span?.date
        if (today != null) computeGoalsTabCounts(model.periods, today, sharedGoals).toIconRings()
        else GoalsIconRings(innerWeekly = false, middleMonthly = false, outerShared = false)
    }
    Scaffold(containerColor = Night, snackbarHost = { SnackbarHost(notices) }, bottomBar = {
        if (model.prefs != null && !settings && socialGoal == null) {
            Column {
                HorizontalDivider(thickness = 0.75.dp, color = Hairline)
                NavigationBar(containerColor = SurfaceLow, tonalElevation = 0.dp) {
                    val tabs = buildList {
                        add("Hoy")
                        add("Metas")
                        if (social != null) add("Social")
                        add("Perfil")
                    }
                    val navColors = NavigationBarItemDefaults.colors(
                        indicatorColor = SurfaceHigh,
                        selectedIconColor = Gold,
                        unselectedIconColor = Muted,
                        selectedTextColor = Paper,
                        unselectedTextColor = Muted
                    )
                    tabs.forEach { name ->
                        val isSelected = tab == name
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = {
                                tab = name
                                focusPeriodId = null
                                socialBackToProfile = false
                                when (name) {
                                    "Social" -> openSocialRoute("feed")
                                    "Perfil" -> profileReset++
                                }
                            },
                            colors = navColors,
                            icon = {
                                when (name) {
                                    "Hoy" -> TodayTabIcon(tint = if (isSelected) Gold else Muted, selected = isSelected)
                                    "Metas" -> GoalsTabIcon(rings = goalsIconRings, selected = isSelected)
                                    "Social" -> SocialTabIcon(
                                        tint = if (isSelected) Gold else Muted,
                                        hasBadge = socialSummary.pendingIncoming > 0 || socialUnread?.hasUnread == true
                                    )
                                    else -> ProfileTabIcon(if (isSelected) Gold else Muted)
                                }
                            },
                            label = {
                                Text(
                                    androidx.compose.ui.res.stringResource(when (name) {
                                        "Hoy" -> R.string.nav_today
                                        "Metas" -> R.string.nav_goals
                                        "Social" -> R.string.nav_social
                                        else -> R.string.nav_profile
                                    }),
                                    fontFamily = NunitoFont,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        )
                    }
                }
            }
        }
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                model.prefs == null -> Onboarding(
                    onRequestReminders = {
                        reminderStore.enableDefaultsForNewUser()
                        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                            androidx.core.content.ContextCompat.checkSelfPermission(
                                context,
                                android.Manifest.permission.POST_NOTIFICATIONS
                            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) {
                            onboardingNotificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onFinish = { minute, starterGoals, saveAsRoutines, remindersEnabled ->
                        run {
                            repo.setup(minute, ZoneId.systemDefault())
                            if (remindersEnabled) reminderStore.enableDefaultsForNewUser()
                            else reminderStore.dismissInvitation()
                            val startDay = repo.read().span?.key
                            if (startDay != null) {
                                starterGoals.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { title ->
                                    repo.add(startDay, title, done = false, history = false)
                                    if (saveAsRoutines) repo.addRoutine(title, 127)
                                }
                            }
                        }
                    }
                )
                socialGoal != null && social != null -> PublishGoalScreen(
                    goal = requireNotNull(socialGoal),
                    client = social,
                    localAvatar = model.profile.avatar,
                    close = { socialGoal = null },
                    published = { postId ->
                        val owner = socialSession?.id
                        val key = socialGoal?.localKey
                        if (owner != null && key != null && postId.isNotBlank()) {
                            publishedStore.record(owner, key, postId)
                            publishedVersion++
                        }
                        socialGoal = null
                        scope.launch { notices.showSnackbar(context.getString(R.string.social_published)) }
                    },
                    shared = {
                        openSocialRoute("chats")
                        scope.launch { notices.showSnackbar(context.getString(R.string.social_chats_sent_to_chat)) }
                    },
                    openSocial = { openSocialRoute("feed") }
                )
                settings -> Settings(
                    model = model,
                    repo = repo,
                    run = run,
                    close = { settings = false },
                    guidedReminders = guidedReminders,
                    space = space,
                    accountEmail = socialSession?.email,
                    openRoutines = { managingRoutines = true },
                    changeLanguage = { selection ->
                        socialSession?.id?.let { owner ->
                            social?.queueEmailLanguage(owner, AppLanguage.effective(context, selection).language)
                        }
                        AppLanguage.set(context, selection)
                        requestRefresh(context)
                        app.daynu.reminders.requestReminderCheck(context, force = true)
                        if (android.os.Build.VERSION.SDK_INT < 33) activity?.recreate()
                    }
                ) { msg -> scope.launch { notices.showSnackbar(msg) } }
                else -> Crossfade(targetState = tab, animationSpec = tween(180), label = "Tab transition") { currentTab ->
                    when (currentTab) {
                        "Hoy" -> Today(
                            model = model,
                            celebration = celebration,
                            settings = { guidedReminders = false; settings = true },
                            edit = { editing = it },
                            quickAdd = { title ->
                                val key = model.span?.key ?: return@Today
                                run { if (repo.add(key, title, done = false, history = false)) celebration++ }
                            },
                            toggle = { goal ->
                                val nextStatus = if (goal.status == DONE) PENDING else DONE
                                val key = app.daynu.social.PublishedAchievementsStore.dailyKey(goal.id)
                                val postId = publishedPosts[key]
                                if (goal.status == DONE && nextStatus != DONE && postId != null && requestWithdrawBeforeChange != null) {
                                    requestWithdrawBeforeChange(key, postId) {
                                        if (repo.edit(goal, goal.title, nextStatus)) celebration++
                                    }
                                } else {
                                    run { if (repo.edit(goal, goal.title, nextStatus)) celebration++ }
                                }
                            },
                            dismissTip = { run { repo.preferences { it.copy(widgetTip = false) } } },
                            document = { goal -> document(goal.day, goal.id) },
                            dismissMemory = { run { repo.preferences { it.copy(memoryPromptDismissedDay = model.span?.key) } } },
                            showPhotos = { dailyGallery = it.id },
                            showReminderIntro = !reminderIntroDismissed && reminderStore.showInvitation(),
                            configureReminders = { guidedReminders = true; settings = true },
                            dismissReminderIntro = { reminderStore.dismissInvitation(); reminderIntroDismissed = true },
                            acceptRoutine = { routine, doneNow ->
                                val key = model.span?.key ?: return@Today
                                run { if (repo.acceptRoutineForDay(routine, key, doneNow)) celebration++ }
                            },
                            skipRoutine = { routine ->
                                val key = model.span?.key ?: return@Today
                                run {
                                    repo.skipRoutineForDay(routine.id, key)
                                    notices.showSnackbar(context.getString(R.string.routine_skipped_snack))
                                }
                            },
                            manageRoutines = { managingRoutines = true },
                            publish = shareDaily,
                            publishedPosts = publishedPosts,
                            openPublishedPost = openPublishedPost,
                            sharedGoals = model.span?.let { span -> sharedGoals.filter { it.appliesToToday(span) } }.orEmpty(),
                            onOpenSharedGoal = { activeSharedGoal = it.id to it.peerId }
                        )
                        "Metas" -> Periods(
                            model = model,
                            repo = repo,
                            run = run,
                            focus = model.periods.find { it.id == focusPeriodId },
                            publish = sharePeriod,
                            publishedPosts = publishedPosts,
                            openPublishedPost = openPublishedPost,
                            onBeforeInvalidatePublished = requestWithdrawBeforeChange,
                            sharedGoals = sharedGoals,
                            openSharedTabTrigger = openSharedTabTrigger,
                            onOpenSharedGoal = { activeSharedGoal = it.id to it.peerId },
                            onRefreshSharedGoals = { sharedGoalsRefresh++ },
                            onProposeSharedGoal = if (social != null && socialOwner != null) ({ initialTitle ->
                                proposingSharedGoalTitle = initialTitle
                            }) else null,
                            socialSignedIn = social != null && socialOwner != null && socialSummary.hasProfile,
                            onOpenSocial = social?.let { { openSocialRoute("feed") } }
                        ) { period, replace ->
                            run {
                                val capture = repo.startPeriodCapture(period.id)
                                check(replace == null || replace.memoryDay == capture.day) { failWithMessage(R.string.error_day_changed) }
                                periodCaptureDay = capture.day
                                periodCaptureAt = capture.openedAt
                                periodReplacement = replace?.id
                                memoryPeriod = period.id
                            }
                        }
                        "Social" -> if (social != null) pageState.SaveableStateProvider("social") {
                            SocialHub(
                                client = social,
                                invite = invite,
                                localAvatar = model.profile.avatar,
                                localBio = model.profile.bio,
                                localStats = localProfileStats,
                                sharedGoals = sharedGoals,
                                routeRequest = socialRouteRequest,
                                clearInvite = clearInvite,
                                onSummary = { socialSummary = it },
                                unread = socialUnread,
                                onInboxChanged = { unreadRefresh++; sharedGoalsRefresh++ },
                                onContinueOffline = {
                                    socialBackToProfile = false
                                    tab = "Hoy"
                                },
                                onBackFromRoot = if (socialBackToProfile) ({
                                    socialBackToProfile = false
                                    tab = "Perfil"
                                }) else null,
                                onPostWithdrawn = { publishedVersion++ }
                            )
                        }
                        else -> pageState.SaveableStateProvider("profile:${space.key}") {
                            StoryScreen(
                                model = model,
                                repo = repo,
                                run = run,
                                edit = { editing = it },
                                document = ::document,
                                publish = shareDaily,
                                publishedPosts = publishedPosts,
                                openPublishedPost = openPublishedPost,
                                onPostWithdrawn = { publishedVersion++ },
                                socialClient = social,
                                socialSummary = socialSummary,
                                socialOwner = socialSession?.id,
                                openSocialTab = social?.let { { openSocialRoute("feed") } },
                                openSocialFriends = social?.let { { openSocialRoute("friends", returnToProfile = true) } },
                                openSocialSettings = social?.let { { openSocialRoute("settings", returnToProfile = true) } },
                                resetSeq = profileReset
                            ) {
                                focusPeriodId = it.id
                                tab = "Metas"
                            }
                        }
                    }
                }
            }
        }
    }
    if (managingRoutines && model.prefs != null) {
        RoutinesManagerSheet(model = model, repo = repo, run = run, onDismiss = { managingRoutines = false })
    }
    proposingSharedGoalTitle?.let { initialTitle ->
        val owner = socialSession?.id
        if (social != null && owner != null) {
            app.daynu.social.DirectSharedGoalFriendPicker(
                client = social,
                owner = owner,
                onSelectFriend = { peerId ->
                    proposingSharedGoalTitle = null
                    proposingSharedGoalPeer = peerId to initialTitle
                },
                onInviteFriends = { openSocialRoute("friends") },
                onDismiss = { proposingSharedGoalTitle = null }
            )
        }
    }
    proposingSharedGoalPeer?.let { (peerId, initialTitle) ->
        val owner = socialSession?.id
        if (social != null && owner != null) {
            app.daynu.social.SocialSharedGoalDialog(
                client = social,
                owner = owner,
                peer = peerId,
                id = null,
                stage = null,
                busy = sharedGoalBusy,
                run = { op ->
                    if (!sharedGoalBusy) {
                        sharedGoalBusy = true
                        scope.launch {
                            try { op() }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { notices.showSnackbar(e.localizedMessage ?: context.getString(R.string.social_action_error)) }
                            finally { sharedGoalBusy = false }
                        }
                    }
                },
                onDismiss = { proposingSharedGoalPeer = null },
                onSent = {
                    proposingSharedGoalPeer = null
                    sharedGoalsRefresh++
                    scope.launch { notices.showSnackbar(context.getString(R.string.social_chats_sent_to_chat)) }
                },
                initialTitle = initialTitle
            )
        }
    }
    pendingMigration?.let { summary ->
        val target = space as? PersonalSpace.Account
        if (target != null) {
            AlertDialog(
                onDismissRequest = { if (!migrating) { context.spaceManager.markMigrationPromptHandled(target.userId); pendingMigration = null } },
                title = { Text(stringResource(R.string.account_copy_title)) },
                text = {
                    val parts = buildList {
                        if (summary.days > 0) add(pluralStringResource(R.plurals.transfer_days, summary.days, summary.days))
                        if (summary.goals > 0) add(pluralStringResource(R.plurals.transfer_goals, summary.goals, summary.goals))
                        if (summary.periods > 0) add(pluralStringResource(R.plurals.transfer_goals, summary.periods, summary.periods))
                        if (summary.photos > 0) add(pluralStringResource(R.plurals.transfer_photos, summary.photos, summary.photos))
                    }.joinToString(", ")
                    val detail = if (parts.isNotEmpty()) " ($parts)" else ""
                    Text(stringResource(R.string.local_migrate_detail, detail))
                },
                confirmButton = {
                    TextButton(enabled = !migrating, onClick = {
                        migrating = true
                        scope.launch {
                            try {
                                context.spaceManager.copyLocalToAccount(target)
                                requestRefresh(context)
                                app.daynu.reminders.requestReminderCheck(context, force = true)
                                app.daynu.sync.CloudSyncScheduler.schedule(context, target.userId, immediate = true)
                                pendingMigration = null
                                notices.showSnackbar(context.getString(R.string.copy_local_success))
                            } catch (e: Exception) {
                                notices.showSnackbar(e.displayMessage(context, R.string.local_copy_failed))
                            } finally {
                                migrating = false
                            }
                        }
                    }) { Text(if (migrating) stringResource(R.string.local_copy_progress) else stringResource(R.string.local_copy_action)) }
                },
                dismissButton = {
                    TextButton(enabled = !migrating, onClick = {
                        context.spaceManager.markMigrationPromptHandled(target.userId)
                        pendingMigration = null
                    }) { Text(stringResource(R.string.account_start_empty)) }
                }
            )
        }
    }
    activeSharedGoal?.let { (goalId, peerId) ->
        val owner = socialSession?.id
        if (social != null && owner != null) {
            app.daynu.social.SocialSharedGoalDialog(
                client = social,
                owner = owner,
                peer = peerId,
                id = goalId,
                stage = null,
                busy = sharedGoalBusy,
                run = { op ->
                    if (!sharedGoalBusy) {
                        sharedGoalBusy = true
                        scope.launch {
                            try { op() }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { notices.showSnackbar(e.localizedMessage ?: context.getString(R.string.social_action_error)) }
                            finally { sharedGoalBusy = false }
                        }
                    }
                },
                onDismiss = { activeSharedGoal = null },
                onSent = { activeSharedGoal = null; sharedGoalsRefresh++ },
                onChanged = { sharedGoalsRefresh++ },
                onSavePersonalMemory = { goalTitle ->
                    val spanKey = model.span?.key ?: return@SocialSharedGoalDialog
                    if (!model.locked) {
                        run {
                            repo.add(spanKey, goalTitle, true)
                            notices.showSnackbar(context.getString(R.string.shared_goal_memory_saved))
                        }
                    }
                },
                onPublishExperience = { goalTitle ->
                    socialGoal = SocialGoal(goalTitle, "daily", emptyList())
                }
            )
        }
    }
    memoryDay?.let { date ->
        val targetId = memoryGoal
        key(date, targetId) {
            MemoryEditor(
                title = model.goals(date).find { it.id == targetId }?.title ?: stringResource(R.string.day_photo),
                detail = if (date < model.prefs!!.latestDay) stringResource(R.string.memory_from_date, localizedDate(context, LocalDate.parse(date)))
                    else null,
                savePhoto = { uri, note -> archive.attach(uri, date, targetId, note) },
                run = run,
                close = { memoryDay = null; memoryGoal = null },
                saved = memorySaved
            )
        }
    }
    val captureDay = periodCaptureDay
    if (captureDay != null) model.periods.find { it.id == memoryPeriod }?.let { period ->
        key(period.id, captureDay, periodReplacement) {
            val original = model.periodPhotos(period.id).find { it.id == periodReplacement }
            MemoryEditor(
                title = period.title, detail = localizedDate(context, LocalDate.parse(captureDay)),
                savePhoto = { uri, note ->
                    archive.attachPeriod(uri, period.id, note, PeriodCapture(captureDay, periodCaptureAt), periodReplacement)
                },
                run = run, close = { memoryPeriod = null; periodCaptureDay = null; periodReplacement = null },
                saved = memorySaved, initialNote = original?.note.orEmpty(), replacing = periodReplacement != null
            )
        }
    }
    if (memoryDay == null) model.goals.find { it.id == dailyGallery }?.let { goal ->
        MemoryCollection(goal.title, stringResource(R.string.goal_daily), model.goalPhotos(goal.id), { goal.day },
            close = { dailyGallery = null },
            add = if (model.locked || goal.status != DONE || goal.day != model.span?.key) null else { { document(goal.day, goal.id) } },
            remove = if (model.locked) null else { photo -> run {
                withContext(Dispatchers.IO) { archive.removePhoto(photo, goal.day, goal.day < model.prefs!!.latestDay) }
            } })
    }
    editing?.let { form ->
        GoalEditor(form, model, repo, run, { editing = null }, { celebration++ }, publishedPosts, requestWithdrawBeforeChange) { removed ->
            try {
                val result = notices.showSnackbar(context.getString(R.string.goal_removed), context.getString(R.string.common_undo), duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) repo.undoRemoval(removed)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    val referenced = repo.dao.photos().map { it.id }.toSet()
                    removed.photos.filterNot { it.id in referenced }.forEach { photoFile(context, it.id).delete() }
                }
            }
        }
    }
    pendingWithdraw?.let { (localKey, postId, localAction) ->
        AlertDialog(
            onDismissRequest = { if (!withdrawingPublished) pendingWithdraw = null },
            title = { Text(stringResource(R.string.social_unmark_published_title)) },
            text = { Text(stringResource(R.string.social_unmark_published_body)) },
            confirmButton = {
                DaynuPrimaryButton(
                    enabled = !withdrawingPublished,
                    onClick = {
                        val owner = socialOwner
                        if (social == null || owner == null) {
                            pendingWithdraw = null
                            return@DaynuPrimaryButton
                        }
                        withdrawingPublished = true
                        scope.launch {
                            try {
                                social.rpc(owner, "withdraw_post", app.daynu.social.json("p_id" to postId))
                                publishedStore.removeByKey(owner, localKey)
                                publishedStore.removeByPostId(owner, postId)
                                publishedVersion++
                                pendingWithdraw = null
                                localAction()
                                app.daynu.reminders.requestReminderCheck(context)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                // Remote withdrawal failed (e.g. offline): keep local state untouched to avoid inconsistency!
                                pendingWithdraw = null
                                notices.showSnackbar(context.getString(R.string.social_withdraw_network_error))
                            } finally {
                                withdrawingPublished = false
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.social_unmark_published_confirm), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(enabled = !withdrawingPublished, onClick = { pendingWithdraw = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("day", color = Gold, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1.4).sp)
        Text("nu", color = Lavender, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1.4).sp)
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineLarge, color = Paper)
}

@Composable
fun SheetCard(content: @Composable ColumnScope.() -> Unit) {
    DaynuCard(content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Onboarding(
    onRequestReminders: () -> Unit,
    onFinish: (minute: Int, starterGoals: List<String>, saveAsRoutines: Boolean, remindersEnabled: Boolean) -> Unit
) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    var minute by rememberSaveable { mutableIntStateOf(240) }
    var customGoal by rememberSaveable { mutableStateOf("") }
    var selectedSamples by rememberSaveable { mutableStateOf(listOf<String>()) }
    var saveAsRoutines by rememberSaveable { mutableStateOf(true) }
    var remindersEnabled by rememberSaveable { mutableStateOf(false) }

    val samples = listOf(
        stringResource(R.string.onboarding_sample_read),
        stringResource(R.string.onboarding_sample_walk),
        stringResource(R.string.onboarding_sample_study),
        stringResource(R.string.onboarding_sample_water),
        stringResource(R.string.onboarding_sample_stretch)
    )
    val starterGoals = remember(selectedSamples, customGoal) {
        buildList {
            addAll(selectedSamples)
            customGoal.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        }.distinct()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Brand()
            Text(
                stringResource(R.string.onboarding_step_of, step + 1, 3),
                style = MaterialTheme.typography.labelMedium,
                color = Muted
            )
        }

        // Subtle progress bar across the 3 steps
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(3) { idx ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .background(if (idx <= step) Gold else SurfaceHigh, DaynuPillShape)
                )
            }
        }

        when (step) {
            0 -> {
                val sunRise = (0.30f + (minute / 1440f) * 0.45f).coerceIn(0.25f, 0.85f)
                SunArt(sunRise, false, 0, Modifier.fillMaxWidth().height(150.dp))
                Text(stringResource(R.string.onboarding_day_title), style = MaterialTheme.typography.displaySmall, color = Paper)
                Text(stringResource(R.string.onboarding_day_description), style = MaterialTheme.typography.bodyLarge, color = Muted)

                val presets = listOf(0, 120, 240)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { preset ->
                        val active = minute == preset
                        DaynuPill(
                            text = localizedTime(context, LocalTime.ofSecondOfDay(preset * 60L)),
                            containerColor = if (active) Gold else SurfaceHigh,
                            contentColor = if (active) Night else Paper,
                            onClick = { minute = preset }
                        )
                    }
                    DaynuPill(
                        text = if (minute !in presets) localizedTime(context, LocalTime.ofSecondOfDay(minute * 60L)) else stringResource(R.string.onboarding_other_time),
                        containerColor = if (minute !in presets) Gold else SurfaceHigh,
                        contentColor = if (minute !in presets) Night else Lavender,
                        onClick = { pickTime(context, minute) { minute = it } }
                    )
                }

                val sample = (if (minute > 150) DayOfWeek.SATURDAY else DayOfWeek.SUNDAY)
                    .getDisplayName(java.time.format.TextStyle.FULL, AppLanguage.effective(context))
                DaynuCard(color = SurfaceLow, padding = 14.dp) {
                    Text(
                        stringResource(R.string.onboarding_example, localizedTime(context, LocalTime.of(2, 30)), sample),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Lavender
                    )
                }

                Spacer(Modifier.height(4.dp))
                DaynuPrimaryButton(onClick = { step = 1 }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.onboarding_next), fontWeight = FontWeight.Bold)
                }
            }

            1 -> {
                SunArt(if (starterGoals.isEmpty()) 0.35f else 0.65f, false, 0, Modifier.fillMaxWidth().height(110.dp))
                Text(stringResource(R.string.onboarding_goals_title), style = MaterialTheme.typography.displaySmall, color = Paper)
                Text(stringResource(R.string.onboarding_goals_desc), style = MaterialTheme.typography.bodyLarge, color = Muted)

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    samples.forEach { label ->
                        val chosen = label in selectedSamples
                        DaynuPill(
                            text = label,
                            containerColor = if (chosen) Gold else SurfaceHigh,
                            contentColor = if (chosen) Night else Paper,
                            onClick = {
                                selectedSamples = if (chosen) selectedSamples - label
                                else (selectedSamples + label).take(3)
                            }
                        )
                    }
                }

                OutlinedTextField(
                    value = customGoal,
                    onValueChange = { customGoal = it.take(120) },
                    label = { Text(stringResource(R.string.today_quick_add_placeholder)) },
                    singleLine = true,
                    shape = DaynuRowShape,
                    modifier = Modifier.fillMaxWidth()
                )

                DaynuCard(color = SurfaceLow, padding = 14.dp) {
                    Toggle(stringResource(R.string.onboarding_goals_repeat), saveAsRoutines) { saveAsRoutines = it }
                }

                DaynuPrimaryButton(onClick = { step = 2 }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.onboarding_next), fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = { step = 2 }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text(stringResource(R.string.onboarding_skip), color = Muted)
                }
            }

            else -> {
                SunArt(0.90f, true, 1, Modifier.fillMaxWidth().height(120.dp))
                Text(stringResource(R.string.onboarding_ready_title), style = MaterialTheme.typography.displaySmall, color = Paper)
                Text(stringResource(R.string.onboarding_ready_desc), style = MaterialTheme.typography.bodyLarge, color = Muted)

                DaynuCard(color = SurfaceLow, padding = 14.dp, spacing = 12.dp) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        BellIcon(tint = Gold)
                        Text(stringResource(R.string.today_reminder_tone), style = MaterialTheme.typography.bodyMedium, color = Paper, modifier = Modifier.weight(1f))
                    }
                    DaynuPill(
                        text = stringResource(if (remindersEnabled) R.string.onboarding_reminders_enabled else R.string.onboarding_enable_reminders),
                        containerColor = if (remindersEnabled) GoldSoft else SurfaceHigh,
                        contentColor = if (remindersEnabled) Gold else Paper,
                        onClick = {
                            if (!remindersEnabled) {
                                remindersEnabled = true
                                onRequestReminders()
                            }
                        },
                        leading = if (remindersEnabled) ({ CheckIcon(tint = Gold, size = 13.dp) }) else null
                    )
                }

                val manager = android.appwidget.AppWidgetManager.getInstance(context)
                if (manager.isRequestPinAppWidgetSupported) {
                    DaynuCard(color = SurfaceLow, padding = 14.dp, spacing = 10.dp) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            WidgetIcon(tint = Lavender)
                            Text(stringResource(R.string.today_widget_help), style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
                        }
                        DaynuPill(
                            text = stringResource(R.string.onboarding_pin_widget),
                            containerColor = LavenderSoft,
                            contentColor = Lavender,
                            onClick = {
                                manager.requestPinAppWidget(
                                    android.content.ComponentName(context, app.daynu.widget.DaynuReceiver::class.java),
                                    null,
                                    null
                                )
                            }
                        )
                    }
                }

                DaynuPrimaryButton(
                    onClick = { onFinish(minute, starterGoals, saveAsRoutines, remindersEnabled) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.onboarding_finish), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
fun pickTime(context: Context, minute: Int, update: (Int) -> Unit) {
    TimePickerDialog(context, { _, h, m -> update(h * 60 + m) }, minute / 60, minute % 60,
        android.text.format.DateFormat.is24HourFormat(context)).show()
}

