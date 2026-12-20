package app.daynu

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.data.*
import app.daynu.social.HorizonBanner
import app.daynu.social.MySocialPostsSection
import app.daynu.social.SegmentedSwitch
import app.daynu.social.SocialClient
import app.daynu.social.SocialSummary
import app.daynu.social.StatTile
import app.daynu.social.optNullableString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
private fun YearMonth.label() = format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(AppLanguage.effective(LocalContext.current), "yMMMM"), AppLanguage.effective(LocalContext.current)))


@Composable
internal fun StoryScreen(
    model: Model,
    repo: Repository,
    run: RunAction,
    edit: (GoalForm) -> Unit,
    document: (String, String?) -> Unit,
    publish: ((Goal) -> Unit)? = null,
    publishedPosts: Map<String, String> = emptyMap(),
    openPublishedPost: ((String) -> Unit)? = null,
    onPostWithdrawn: (String) -> Unit = {},
    socialClient: SocialClient? = null,
    socialSummary: SocialSummary = SocialSummary(),
    socialOwner: String? = null,
    openSocialTab: (() -> Unit)? = null,
    openSocialFriends: (() -> Unit)? = null,
    openSocialSettings: (() -> Unit)? = null,
    resetSeq: Int = 0,
    openPeriod: (PeriodGoal) -> Unit
) {
    val current = model.span!!.date
    val thisMonth = YearMonth.from(current)
    var jumpToCalendar by rememberSaveable { mutableStateOf(false) }
    var route by rememberSaveable { mutableStateOf("profile") }
    var monthKey by rememberSaveable { mutableStateOf(thisMonth.toString()) }
    var date by rememberSaveable { mutableStateOf(current.toString()) }
    var monthParent by rememberSaveable { mutableStateOf("profile") }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var handledReset by rememberSaveable { mutableIntStateOf(resetSeq) }
    LaunchedEffect(resetSeq) {
        if (resetSeq != handledReset) {
            handledReset = resetSeq
            route = "profile"
            viewing = null
            jumpToCalendar = false
        }
    }
    val month = YearMonth.parse(monthKey)
    val monthScroll = rememberSaveable(monthKey, saver = LazyListState.Saver) { LazyListState() }
    val summary = remember(model, month) { model.story.month(month) }
    val displayedMemory = summary.photos.find { it.photo.id == viewing }

    fun back() {
        route = when (route) {
            "month" -> monthParent
            "day", "select" -> "month"
            else -> "profile"
        }
    }
    fun showMonth(target: YearMonth, parent: String) {
        monthKey = target.toString()
        monthParent = parent
        route = "month"
    }

    BackHandler(enabled = route != "profile" && displayedMemory == null, onBack = ::back)
    when (route) {
        "edit" -> ProfileEditor(model.profile, ::back) { name,bio,avatar ->
            run { repo.saveProfile(name,bio,avatar); route = "profile" }
        }
        "index" -> Chapters(model, thisMonth, ::back) { showMonth(it,"index") }
        "month" -> key(month) {
            LaunchedEffect(jumpToCalendar) {
                if (jumpToCalendar) { monthScroll.scrollToItem(2); jumpToCalendar = false }
            }
            MonthScreen(summary, model, current, monthScroll, ::back,
                { monthKey = it.toString() },
                { date = it.toString(); route = "day" },
                { viewing = it.photo.id },
                { route = "select" }, openPeriod)
        }
        "day" -> key(date) { DayJournal(model, repo, run, date, ::back, edit, document, openPeriod, publish, publishedPosts, openPublishedPost) }
        "select" -> HighlightEditor(summary, ::back) { ids ->
            run { repo.saveHighlights(month, ids); route = "month" }
        }
        else -> ProfileHome(
            model = model,
            summary = remember(model, thisMonth) { model.story.month(thisMonth) },
            edit = { route = "edit" },
            history = { route = "index" },
            openMonth = { showMonth(thisMonth, "profile") },
            openCalendar = { jumpToCalendar = true; showMonth(thisMonth, "profile") },
            show = { item -> showMonth(thisMonth, "profile"); viewing = item.photo.id },
            socialClient = socialClient,
            socialSummary = socialSummary,
            socialOwner = socialOwner,
            openSocialTab = openSocialTab,
            openSocialFriends = openSocialFriends,
            openSocialSettings = openSocialSettings,
            onPostWithdrawn = onPostWithdrawn
        )
    }
    displayedMemory?.let { item ->
        PhotoViewer(item.photo, item.title, { viewing = null },
            if (item.period == null) stringResource(R.string.history_open_day) else stringResource(R.string.story_open_goal)) {
            viewing = null
            val target = item.period
            if (target != null) openPeriod(target)
            else { date = item.date; route = "day" }
        }
    }
}

@Composable
private fun ProfileHome(
    model: Model,
    summary: MonthStory,
    edit: () -> Unit,
    history: () -> Unit,
    openMonth: () -> Unit,
    openCalendar: () -> Unit,
    show: (StoryPhoto) -> Unit,
    socialClient: SocialClient?,
    socialSummary: SocialSummary,
    socialOwner: String?,
    openSocialTab: (() -> Unit)?,
    openSocialFriends: (() -> Unit)?,
    openSocialSettings: (() -> Unit)?,
    onPostWithdrawn: (String) -> Unit = {}
) {
    val avatar = remember(model.profile.avatar) { AvatarStyle.decode(model.profile.avatar) }
    val socialConnected = socialClient != null && socialSummary.hasProfile && socialOwner != null
    val socialAlias = socialSummary.profile?.optNullableString("alias")
    val socialVisibility = socialSummary.profile?.optString("visibility")
    var section by rememberSaveable(socialConnected) { mutableStateOf("history") }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Expressive header in Daynu's visual language
        item(key = "profile-hero") {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Brand()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DaynuPill(
                        text = stringResource(R.string.profile_edit),
                        containerColor = SurfaceHigh,
                        contentColor = Paper,
                        onClick = edit
                    )
                    if (socialClient != null && openSocialSettings != null) {
                        DaynuPill(
                            text = "Social",
                            containerColor = LavenderSoft,
                            contentColor = Lavender,
                            onClick = if (socialConnected) openSocialSettings else (openSocialTab ?: openSocialSettings)
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth()) {
                HorizonBanner(height = 74.dp, accent = if (socialConnected) Gold else Lavender)
                NuAvatar(
                    avatar,
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 14.dp)
                        .offset(y = 30.dp)
                        .size(84.dp)
                        .clip(CircleShape)
                        .border(3.dp, Night, CircleShape)
                        .clickable(onClickLabel = stringResource(R.string.profile_edit_avatar), onClick = edit)
                )
            }
            Spacer(Modifier.height(34.dp))
            Text(
                model.profile.name.ifBlank { stringResource(R.string.profile_default_name) },
                style = MaterialTheme.typography.headlineLarge,
                color = Paper
            )
            if (socialConnected && socialAlias != null) {
                Row(
                    Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("@$socialAlias", color = Lavender, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Panel)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text(
                            if (socialVisibility == "public") stringResource(R.string.profile_public) else stringResource(R.string.social_friends_only),
                            color = Muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            if (model.profile.bio.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(model.profile.bio, color = Muted, fontSize = 14.sp)
            }
        }

        // Compact stats strip (read-only streak & active days) + compact action chips (memories & friends)
        item(key = "overview-grid") {
            val streakLabel = if (model.streak.days > 0 && !model.streak.todayDocumented) {
                stringResource(R.string.streak_yesterday)
            } else {
                stringResource(R.string.profile_streak)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Panel)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    val stacked = LocalDensity.current.fontScale >= 1.35f || maxWidth < 300.dp
                    if (stacked) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("✦ ${model.streak.days}", color = Gold, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                Text(streakLabel, color = Muted, fontSize = 13.sp)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("☀ ${model.activeDays}", color = Gold, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                Text(stringResource(R.string.profile_active_days), color = Muted, fontSize = 13.sp)
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("✦ ${model.streak.days}", color = Gold, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                Text(streakLabel, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("☀ ${model.activeDays}", color = Gold, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                Text(stringResource(R.string.profile_active_days), color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Panel)
                            .clickable(role = Role.Button, onClick = openMonth)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("◈ ${model.photos.size}", color = Lavender, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(stringResource(R.string.profile_memory_count), color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("›", color = Lavender, fontSize = 18.sp)
                    }
                    if (socialConnected && openSocialFriends != null) {
                        val accent = if (socialSummary.pendingIncoming > 0) Gold else Lavender
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Panel)
                                .clickable(role = Role.Button, onClick = openSocialFriends)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("◎ ${socialSummary.acceptedFriends}", color = accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text(
                                    if (socialSummary.pendingIncoming > 0) stringResource(R.string.profile_friend_requests, socialSummary.pendingIncoming)
                                    else stringResource(R.string.social_friends),
                                    color = Muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text("›", color = accent, fontSize = 18.sp)
                        }
                    } else {
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Panel)
                                .clickable(role = Role.Button, onClick = openMonth)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("◎ ${summary.completed}", color = Lavender, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text(stringResource(R.string.profile_month_achievements), color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("›", color = Lavender, fontSize = 18.sp)
                        }
                    }
                }
            }
        }

        // Optional subtle CTA if Social is enabled in build but not yet connected
        if (socialClient != null && !socialConnected && openSocialTab != null) {
            item(key = "social-connect-banner") {
                SheetCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Daynu Social", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Gold)
                            Text(stringResource(R.string.profile_social_intro), color = Muted, fontSize = 13.sp)
                        }
                        OutlinedButton(onClick = openSocialTab) { Text(stringResource(R.string.common_open)) }
                    }
                }
            }
        }

        // Segmented switch between local private history and shared social posts
        if (socialConnected) {
            item(key = "profile-switch") {
                SegmentedSwitch(
                    options = listOf("history" to stringResource(R.string.profile_history_tab), "posts" to stringResource(R.string.profile_posts_tab)),
                    selected = section,
                    onSelect = { section = it }
                )
            }
        }

        if (socialConnected && section == "posts") {
            item(key = "my-social-posts") {
                MySocialPostsSection(
                    client = socialClient,
                    owner = socialOwner,
                    onOpenSettings = openSocialSettings ?: {},
                    onPostWithdrawn = onPostWithdrawn
                )
            }
        } else {
            if (summary.highlights.isNotEmpty()) item(key = "highlights") {
                Text(if (summary.manual) stringResource(R.string.story_highlights) else stringResource(R.string.story_suggested), fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Spacer(Modifier.height(8.dp))
                CoverImages(summary.highlights, show)
            }
            item(key = "current-month") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        stringResource(R.string.story_your_month, summary.month.label()),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Paper
                    )
                    DaynuPill(
                        text = stringResource(R.string.story_open_month),
                        containerColor = SurfaceHigh,
                        contentColor = Lavender,
                        onClick = openMonth
                    )
                }
                MonthStats(summary, Modifier.padding(top = 8.dp))
            }
            item(key = "your-story") {
                SectionTitle(stringResource(R.string.story_history))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = history, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.story_explore)) }
                    TextButton(onClick = openCalendar) { Text(stringResource(R.string.story_calendar)) }
                }
            }
        }
    }
}

@Composable
private fun Stat(value: Int, label: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal=3.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Text(value.toString(),fontSize=23.sp,color=Gold,fontWeight=FontWeight.ExtraBold)
        Text(label,color=Muted,fontSize=12.sp,lineHeight=15.sp,textAlign=TextAlign.Center)
    }
}

@Composable
private fun MonthStats(summary: MonthStory, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = LocalDensity.current.fontScale >= 1.25f || maxWidth < 325.dp
        if (narrow) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Stat(summary.activeDays,stringResource(R.string.profile_active_days),Modifier.weight(1f))
                Stat(summary.completed,stringResource(R.string.profile_done_goals),Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth()) {
                Stat(summary.documented,stringResource(R.string.profile_documented_days),Modifier.weight(1f))
                Stat(summary.photos.size,stringResource(R.string.month_stat_photos),Modifier.weight(1f))
            }
        } else Row(Modifier.fillMaxWidth()) {
            Stat(summary.activeDays,stringResource(R.string.month_stat_active),Modifier.weight(1f))
            Stat(summary.completed,stringResource(R.string.month_stat_goals),Modifier.weight(1f))
            Stat(summary.documented,stringResource(R.string.month_stat_documented),Modifier.weight(1.25f))
            Stat(summary.photos.size,stringResource(R.string.month_stat_photos),Modifier.weight(1f))
        }
    }
}

@Composable
private fun Chapters(model: Model, current: YearMonth, back: () -> Unit, show: (YearMonth) -> Unit) {
    val months = remember(model,current) { (listOf(current)+model.story.months).distinct().sortedDescending() }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick=back) { Text(stringResource(R.string.profile_back)) }
            SectionTitle(stringResource(R.string.story_history))
        }
        items(months,key={it.toString()}) { month ->
            val chapter = remember(model,month) { model.story.month(month) }
            val cover = chapter.highlights.firstOrNull()?.photo
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel)
                .clickable(role=Role.Button) { show(month) }.padding(12.dp), verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                if (cover != null) StoryImage(cover, Modifier.size(76.dp), stringResource(R.string.story_month_cover))
                else Image(androidx.compose.ui.res.painterResource(R.drawable.sun_high),null,Modifier.size(76.dp))
                Column(Modifier.weight(1f)) {
                    Text(month.label(),fontSize=20.sp,fontWeight=FontWeight.Bold)
                    Text(when {
                        chapter.activeDays > 0 -> stringResource(R.string.story_chapter_active_documented, chapter.activeDays, chapter.documented)
                        chapter.periods.isNotEmpty() -> pluralStringResource(R.plurals.story_period_count, chapter.periods.size, chapter.periods.size)
                        chapter.photos.isNotEmpty() -> pluralStringResource(R.plurals.memory_count, chapter.photos.size, chapter.photos.size)
                        chapter.hasEntries -> stringResource(R.string.story_recorded_days)
                        else -> stringResource(R.string.story_empty_days)
                    }, color=Muted,fontSize=13.sp)
                }
                Text("›",color=Lavender,fontSize=24.sp)
            }
        }
    }
}

@Composable
private fun MonthScreen(summary: MonthStory, model: Model, today: LocalDate, scroll: LazyListState, back: () -> Unit, change: (YearMonth) -> Unit,
    openDay: (LocalDate) -> Unit, show: (StoryPhoto) -> Unit, curate: () -> Unit, openPeriod: (PeriodGoal) -> Unit) {
    val month = summary.month
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(),state=scroll,contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
        item {
            TextButton(onClick=back) { Text(stringResource(R.string.story_back)) }
            Text(stringResource(R.string.story_your_month, month.label()),fontWeight=FontWeight.ExtraBold,fontSize=29.sp,lineHeight=34.sp)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                TextButton(onClick={change(month.minusMonths(1))}) { Text(stringResource(R.string.story_previous)) }
                TextButton(enabled=month<YearMonth.from(today),onClick={change(month.plusMonths(1))}) { Text(stringResource(R.string.story_next)) }
            }
            MonthStats(summary)
            TextButton(onClick={ scope.launch { scroll.animateScrollToItem(2) } }) { Text(stringResource(R.string.story_go_calendar)) }
        }
        item {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(stringResource(R.string.story_highlights),Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.Bold)
                    if (summary.photos.isNotEmpty()) TextButton(onClick=curate) { Text(stringResource(R.string.common_choose)) }
                }
                if (summary.highlights.isNotEmpty()) {
                    if (!summary.manual) Text(stringResource(R.string.story_suggestions),color=Muted,fontSize=13.sp)
                    CoverImages(summary.highlights,show)
                } else Text(if (summary.photos.isEmpty()) stringResource(R.string.story_no_month_photos)
                    else stringResource(R.string.story_cover_no_highlights),color=Muted)
            }
        }
        item {
            CalendarMonth(month,model,today,openDay)
        }
        if (summary.periods.isNotEmpty()) {
            item { Text(stringResource(R.string.story_period_goals), fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            items(summary.periods, key = { "period-${it.id}" }) { period ->
                SheetCard {
                    Text(period.title, fontWeight = FontWeight.SemiBold)
                    Text("${periodName(period.kind)} · ${stringResource(R.string.period_progress, period.value, period.target, period.unit)}", color = Muted)
                    TextButton(onClick = { openPeriod(period) }) { Text(stringResource(R.string.story_open_goal)) }
                }
            }
        }
        if (summary.photos.isNotEmpty()) item { Text(stringResource(R.string.story_month_photos),fontSize=20.sp,fontWeight=FontWeight.Bold) }
        items(summary.photos,key={it.photo.id}) { item ->
            Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel=stringResource(R.string.story_open_memory)) { show(item) }
                .padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                StoryImage(item.photo,Modifier.size(69.dp),null)
                Column(Modifier.weight(1f)) {
                    Text(item.title,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(if (item.period != null && item.photo.memoryDay == null) stringResource(R.string.memory_unrecorded_date)
                    else localizedDate(LocalContext.current, LocalDate.parse(item.date)),color=Muted,fontSize=13.sp)
                    if (item.photo.note.isNotBlank()) Text(item.photo.note,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Text("›",color=Lavender)
            }
        }
    }
}

@Composable
private fun CalendarMonth(month: YearMonth, model: Model, today: LocalDate, open: (LocalDate) -> Unit) {
    SheetCard {
        Text(stringResource(R.string.story_calendar),fontWeight=FontWeight.Bold,fontSize=18.sp)
        Row {
            val locale = AppLanguage.effective(LocalContext.current)
            java.time.DayOfWeek.entries.forEach { day ->
                val full = day.getDisplayName(java.time.format.TextStyle.FULL, locale)
                Text(day.getDisplayName(java.time.format.TextStyle.NARROW_STANDALONE, locale),
                    Modifier.weight(1f).semantics { contentDescription = full }, color = Muted, textAlign = TextAlign.Center)
            }
        }
        val offset = month.atDay(1).dayOfWeek.value-1
        repeat((offset+month.lengthOfMonth()+6)/7) { week ->
            Row {
                repeat(7) { weekday ->
                    val n = 1+week*7+weekday-offset
                    if (n !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f))
                    else {
                        val date = month.atDay(n)
                        val key = date.toString()
                        val active = model.score(key).done>0
                        val memory = key in model.documentedDays
                        val documented = key in model.streakDays
                        val label = buildString {
                            append(localizedDate(LocalContext.current, date))
                            if(active) append(stringResource(R.string.a11y_day_goals))
                            if(memory) append(stringResource(R.string.a11y_day_memories))
                            if(documented) append(stringResource(R.string.a11y_day_streak))
                        }
                        Column(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (date == today) Lavender.copy(alpha=.17f) else Panel)
                            .clickable(enabled=date<=today,role=Role.Button) { open(date) }
                            .semantics { contentDescription=label }.padding(vertical=4.dp),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                            Text(n.toString(),color=if(date>today) Muted.copy(alpha=.45f) else Paper,fontSize=13.sp)
                            if (active || memory) Row(horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                                if(memory) Text("✦",color=Gold,fontSize=11.sp)
                                if(active) Text("•",color=Lavender,fontSize=11.sp)
                            }
                        }
                    }
                }
            }
        }
        Text(stringResource(R.string.story_legend),color=Muted,fontSize=12.sp)
    }
}

@Composable
private fun CoverImages(items: List<StoryPhoto>, show: (StoryPhoto) -> Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            StoryImage(item.photo,Modifier.weight(1f).aspectRatio(if(items.size==1) 2f else 1f),item.title) { show(item) }
        }
    }
}

@Composable
private fun HighlightEditor(summary: MonthStory, back: () -> Unit, save: (List<String>) -> Unit) {
    var chosen by rememberSaveable(stateSaver = listSaver<List<String>, String>(
        save = { it }, restore = { it.toList() }
    )) { mutableStateOf(summary.highlights.map { it.photo.id }) }
    val byId = remember(summary.photos) { summary.photos.associateBy { it.photo.id } }
    val valid = chosen.filter { it in byId }
    fun reorder(index: Int, target: Int) {
        chosen = valid.toMutableList().apply { add(target, removeAt(index)) }.toList()
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick=back) { Text(stringResource(R.string.common_cancel)) }
                DaynuPrimaryButton(onClick={save(valid)}) { Text(stringResource(R.string.story_save_cover), fontWeight = FontWeight.Bold) }
            }
            SectionTitle(stringResource(R.string.story_edit_highlights))
            Text(stringResource(R.string.story_selected_count, valid.size),color=Muted)
        }
        items(valid.size) { index ->
            val item = byId.getValue(valid[index])
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StoryImage(item.photo, Modifier.size(68.dp), null)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.story_cover_position, index + 1), color = Lavender, fontSize = 12.sp)
                        Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ReorderButton("↑", stringResource(R.string.story_cover_up, item.title), index > 0) { reorder(index, index - 1) }
                    ReorderButton("↓", stringResource(R.string.story_cover_down, item.title), index < valid.lastIndex) { reorder(index, index + 1) }
                    ReorderButton("×", stringResource(R.string.story_cover_remove, item.title), true) { chosen = valid - item.photo.id }
                }
            }
        }
        item { Text(stringResource(R.string.story_month_memories), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
        items(summary.photos,key={it.photo.id}) { item ->
            val id=item.photo.id
            val selected=id in valid
            Row(Modifier.fillMaxWidth().clickable(enabled=selected || valid.size<3,role=Role.Checkbox) {
                chosen = if (selected) valid - id else valid + id
            }.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                StoryImage(item.photo,Modifier.size(60.dp),null)
                Column(Modifier.weight(1f)) {
                    Text(item.title,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(if (item.period != null && item.photo.memoryDay == null) stringResource(R.string.memory_unrecorded_date) else localizedDate(LocalContext.current, LocalDate.parse(item.date)),
                        color=Muted,fontSize=12.sp)
                }
                Checkbox(checked=selected,onCheckedChange=null,enabled=selected || valid.size<3)
            }
        }
    }
}

@Composable
private fun ReorderButton(symbol: String, label: String, enabled: Boolean, action: () -> Unit) {
    IconButton(onClick=action, enabled=enabled, modifier=Modifier.semantics { contentDescription=label }) {
        Text(symbol, fontSize=20.sp)
    }
}

@Composable
fun StoryImage(photo: Photo, modifier: Modifier, label: String?, open: (() -> Unit)? = null) {
    val image = rememberPhoto(photo,4)
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Panel)
        .then(if(open!=null) Modifier.clickable(role=Role.Button,onClickLabel=stringResource(R.string.memory_open_photo),onClick=open) else Modifier),
        contentAlignment=Alignment.Center) {
        image?.let { Image(it,label,Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
            ?: Image(androidx.compose.ui.res.painterResource(R.drawable.sun_start), label, Modifier.size(42.dp))
    }
}

@Composable
fun PhotoViewer(photo: Photo, title: String, close: () -> Unit, link: String? = null, go: (() -> Unit)? = null) {
    val image = rememberPhoto(photo,2)
    AlertDialog(onDismissRequest=close,title={Text(title,maxLines=3,overflow=TextOverflow.Ellipsis)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            image?.let { Image(it,stringResource(R.string.story_photo_memory),Modifier.fillMaxWidth().heightIn(max=420.dp),contentScale=ContentScale.Fit) }
                ?: Text(stringResource(R.string.story_no_photo),color=Muted)
            if(photo.note.isNotBlank()) Text(photo.note)
        }
    },confirmButton={
        if(link!=null && go!=null) TextButton(onClick=go) { Text(link) }
        else TextButton(onClick=close) { Text(stringResource(R.string.common_close)) }
    },dismissButton={ if(link!=null && go!=null) TextButton(onClick=close) { Text(stringResource(R.string.common_close)) } })
}

@Composable
private fun rememberPhoto(photo: Photo, sample: Int): ImageBitmap? {
    val context = LocalContext.current
    val spaceKey = context.activePersonalSpace.key
    val image by produceState<ImageBitmap?>(null, photo.id, sample, spaceKey) {
        value=withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(photoFile(context,photo.id).path,
                BitmapFactory.Options().apply { inSampleSize=sample })?.asImageBitmap()
        }
    }
    return image
}
