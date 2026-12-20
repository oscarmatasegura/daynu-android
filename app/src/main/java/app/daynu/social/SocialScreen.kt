package app.daynu.social

import androidx.compose.ui.res.pluralStringResource
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.daynu.*
import app.daynu.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

internal typealias SocialAction = (suspend () -> Unit) -> Unit

internal fun outcome(context: android.content.Context, value: Any?) = when (value) {
    "rate_limited" -> context.getString(R.string.outcome_limit)
    "pending" -> context.getString(R.string.outcome_pending)
    "accepted" -> context.getString(R.string.outcome_friends)
    "cheered" -> context.getString(R.string.outcome_cheered)
    "uncheered" -> context.getString(R.string.outcome_uncheered)
    "audience_changed" -> context.getString(R.string.outcome_audience)
    "expired" -> context.getString(R.string.outcome_expired)
    "photo_pending" -> context.getString(R.string.outcome_photo)
    true -> context.getString(R.string.outcome_saved)
    else -> context.getString(R.string.outcome_gone)
}

private data class SocialFeedState(
    val status: JSONObject,
    val selfProfile: JSONObject?,
    val targetProfile: JSONObject?,
    val posts: List<JSONObject>,
    val friends: List<JSONObject>,
    val blocks: List<JSONObject>,
    val activity: ActivityPage?,
    val activityError: Boolean,
    val activityPost: JSONObject?
)

internal data class LocalProfileStats(
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val activeDays: Int = 0,
    val completedGoals: Int = 0
)

private fun JSONObject.optNullableInt(key: String): Int? =
    if (has(key) && !isNull(key)) optInt(key) else null

@Composable
internal fun SocialHub(
    client: SocialClient,
    invite: String?,
    localAvatar: String?,
    localBio: String = "",
    localStats: LocalProfileStats = LocalProfileStats(),
    sharedGoals: List<SharedGoalItem> = emptyList(),
    routeRequest: Pair<String, Long>,
    clearInvite: () -> Unit,
    onSummary: (SocialSummary) -> Unit,
    unread: SocialUnread?,
    onInboxChanged: () -> Unit,
    onContinueOffline: () -> Unit,
    onBackFromRoot: (() -> Unit)? = null,
    onPostWithdrawn: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by client.session.collectAsState()
    val account = session
    val owner = account?.id

    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var subRoute by rememberSaveable(owner) { mutableStateOf(if (invite != null) "friends" else "feed") }
    var activityEvent by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var targetUser by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var commentsPost by remember(owner) { mutableStateOf<JSONObject?>(null) }
    var commentsBackRoute by remember(owner) { mutableStateOf("feed") }
    var commentsBackProfile by remember(owner) { mutableStateOf<String?>(null) }
    val openPost: (JSONObject) -> Unit = { post ->
        if (subRoute != "comments") commentsBackRoute = subRoute
        commentsBackProfile = targetUser
        commentsPost = post
        targetUser = null
        subRoute = "comments"
        notice = null
    }
    val closePost: () -> Unit = {
        commentsPost = null
        targetUser = commentsBackProfile
        subRoute = commentsBackRoute
        commentsBackProfile = null
        notice = null
    }
    var chatPeerJson by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    val chatPeer = remember(chatPeerJson) { chatPeerJson?.let { JSONObject(it) } }
    var chatProfileRoute by rememberSaveable(owner) { mutableStateOf<String?>(null) }

    val openChat: (JSONObject, String?) -> Unit = { peer, profileRoute ->
        chatPeerJson = peer.toString()
        chatProfileRoute = profileRoute
        targetUser = null
        subRoute = "chat_thread"
        notice = null
    }
    val closeChat: () -> Unit = {
        targetUser = chatProfileRoute?.let { chatPeer?.optNullableString("user_id") }
        subRoute = chatProfileRoute ?: "chats"
        chatPeerJson = null
        chatProfileRoute = null
        notice = null
    }
    var sharingPostId by remember(owner) { mutableStateOf<String?>(null) }
    var reportCommentId by remember(owner) { mutableStateOf<String?>(null) }
    var reportMessageId by remember(owner) { mutableStateOf<String?>(null) }
    var changingPassword by rememberSaveable(owner) { mutableStateOf(false) }
    var deleting by rememberSaveable(owner) { mutableStateOf(false) }
    var handledRoute by rememberSaveable { mutableLongStateOf(-1L) }

    LaunchedEffect(routeRequest, owner) {
        if (routeRequest.second != handledRoute && routeRequest.first.isNotBlank()) {
            handledRoute = routeRequest.second
            targetUser = null
            chatPeerJson = null
            chatProfileRoute = null
            commentsPost = null
            commentsBackProfile = null
            deleting = false
            changingPassword = false
            notice = null
            if (routeRequest.first.startsWith("post:")) {
                val targetPostId = routeRequest.first.removePrefix("post:")
                subRoute = "feed"
                val accountId = owner
                if (accountId != null && targetPostId.isNotBlank()) {
                    try {
                        val mine = client.rpc(accountId, "list_posts", json("p_author" to accountId)).objects()
                        val match = mine.firstOrNull { it.optString("id") == targetPostId }
                        if (match != null) {
                            commentsBackRoute = "feed"
                            commentsBackProfile = null
                            commentsPost = match
                            subRoute = "comments"
                        } else {
                            PublishedAchievementsStore(context).removeByPostId(accountId, targetPostId)
                            onPostWithdrawn(targetPostId)
                            notice = context.getString(R.string.social_published_post_gone)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        notice = context.getString(R.string.social_open_error)
                    }
                }
            } else {
                subRoute = routeRequest.first
                refresh++
            }
        }
    }
    LaunchedEffect(invite) {
        if (invite != null) {
            targetUser = null
            deleting = false
            changingPassword = false
            subRoute = "friends"
        }
    }

    var state by remember(owner, subRoute, targetUser) {
        mutableStateOf(
            if (owner != null && subRoute == "feed" && targetUser == null) {
                client.memoryCache.get(owner)?.let { cached ->
                    SocialFeedState(
                        status = cached.status,
                        selfProfile = cached.selfProfile,
                        targetProfile = null,
                        posts = cached.posts,
                        friends = cached.friends,
                        blocks = emptyList(),
                        activity = cached.activity,
                        activityError = cached.activityError,
                        activityPost = null
                    )
                }
            } else null
        )
    }
    var more by remember(owner, subRoute, targetUser, refresh) { mutableStateOf(state?.posts?.size == 20) }
    var confirm by remember(owner) { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    var report by remember(owner) { mutableStateOf<Pair<String, String?>?>(null) }

    val canGoBack = busy || deleting || changingPassword || targetUser != null || subRoute != "feed" || onBackFromRoot != null
    BackHandler(enabled = canGoBack) {
        if (busy) return@BackHandler
        when {
            deleting -> deleting = false
            changingPassword -> changingPassword = false
            targetUser != null -> targetUser = null
            subRoute == "chat_thread" -> closeChat()
            subRoute == "comments" -> closePost()
            subRoute == "activity_post" -> subRoute = "activity"
            subRoute != "feed" -> subRoute = "feed"
            onBackFromRoot != null -> onBackFromRoot()
        }
    }

    val run: SocialAction = { operation ->
        if (!busy) {
            busy = true
            scope.launch {
                notice = null
                try {
                    operation()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: SocialError) {
                    notice = error.message
                } catch (_: Exception) {
                    notice = context.getString(R.string.social_action_error)
                } finally {
                    busy = false
                }
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (owner == null || state == null) state = null
        refresh++
    }

    LaunchedEffect(owner, subRoute, targetUser, activityEvent, refresh) {
        val isRootFeed = owner != null && subRoute == "feed" && targetUser == null
        val cached = if (isRootFeed) client.memoryCache.get(owner) else null
        if (cached != null && state == null) {
            state = SocialFeedState(
                status = cached.status,
                selfProfile = cached.selfProfile,
                targetProfile = null,
                posts = cached.posts,
                friends = cached.friends,
                blocks = emptyList(),
                activity = cached.activity,
                activityError = cached.activityError,
                activityPost = null
            )
            more = cached.posts.size == 20
            onSummary(cached.summary())
        } else if (!isRootFeed) {
            state = null
        }
        try {
            val loaded = if (isRootFeed) {
                val snapshot = client.preloadFeed(requireNotNull(owner), force = refresh > 0 || cached == null)
                    ?: return@LaunchedEffect
                onSummary(snapshot.summary())
                more = snapshot.posts.size == 20
                SocialFeedState(
                    status = snapshot.status,
                    selfProfile = snapshot.selfProfile,
                    targetProfile = null,
                    posts = snapshot.posts,
                    friends = snapshot.friends,
                    blocks = emptyList(),
                    activity = snapshot.activity,
                    activityError = snapshot.activityError,
                    activityPost = null
                )
            } else {
                coroutineScope {
                    val status = client.rpc(owner, "social_status") as JSONObject
                    val enabled = status.optBoolean("enabled")
                    val invitedOnly = status.optBoolean("invited_only", true)
                    val eligible = owner != null && enabled && status.optBoolean("eligible")
                    val hasProfile = eligible && status.optBoolean("has_profile")

                    val selfProfileDef = if (hasProfile) async {
                        client.rpc(owner, "get_profile", json("p_user" to owner)) as? JSONObject
                    } else null
                    val friendsDef = if (hasProfile) async {
                        client.rpc(owner, "list_friends").objects()
                    } else null
                    val blocksDef = if (hasProfile && subRoute == "friends") async {
                        client.rpc(owner, "list_blocks").objects()
                    } else null
                    val targetProfileDef = if (hasProfile && targetUser != null) async {
                        client.rpc(owner, "get_profile", json("p_user" to targetUser)) as? JSONObject
                    } else null
                    val postsDef = when {
                        !hasProfile -> null
                        targetUser != null -> async { client.rpc(owner, "list_posts", json("p_author" to targetUser)).objects() }
                        subRoute == "feed" -> async { client.rpc(owner, "list_posts", json("p_author" to null)).objects() }
                        else -> null
                    }
                    val activityDef = if (hasProfile && targetUser == null && subRoute in setOf("feed", "activity")) async {
                        try {
                            client.activity(requireNotNull(owner), summary = subRoute == "feed") to false
                        } catch (error: SocialError) {
                            null to (error.status != 404)
                        }
                    } else null
                    val activityPostDef = if (hasProfile && subRoute == "activity_post") async {
                        client.rpc(owner, "activity_post", json("p_event" to activityEvent)) as? JSONObject
                    } else null

                    val selfProfile = selfProfileDef?.await()
                    val friends = friendsDef?.await().orEmpty()
                    val blocks = blocksDef?.await().orEmpty()
                    val targetProfile = targetProfileDef?.await()
                    val posts = postsDef?.await().orEmpty()
                    val (activity, activityError) = activityDef?.await() ?: (null to false)
                    val activityPost = activityPostDef?.await()

                    more = posts.size == 20
                    val acceptedCount = friends.count { it.optString("status") == "accepted" }
                    val incomingCount = friends.count { it.optString("status") == "pending" && it.optBoolean("incoming") }
                    onSummary(
                        SocialSummary(
                            enabled = enabled,
                            invitedOnly = invitedOnly,
                            eligible = eligible,
                            hasProfile = hasProfile,
                            profile = selfProfile,
                            acceptedFriends = acceptedCount,
                            pendingIncoming = incomingCount,
                            loaded = true
                        )
                    )
                    SocialFeedState(status, selfProfile, targetProfile, posts, friends, blocks, activity, activityError, activityPost)
                }
            }
            state = loaded
        } catch (error: CancellationException) {
            throw error
        } catch (error: SocialError) {
            notice = error.message
        } catch (_: Exception) {
            notice = context.getString(R.string.social_open_error)
        }
    }

    fun change(message: Any?) {
        notice = outcome(context, message)
        refresh++
    }

    val current = state

    // Quietly keep shared aggregate stats up to date whenever the user opted in to share at least one stat.
    LaunchedEffect(owner, current?.selfProfile?.toString(), localStats) {
        val self = current?.selfProfile ?: return@LaunchedEffect
        val accountId = owner ?: return@LaunchedEffect
        val shareStreak = self.optBoolean("share_streak")
        val shareActive = self.optBoolean("share_active_days")
        val shareCompleted = self.optBoolean("share_completed_goals")
        SocialProfileSync.recordSharingFlags(context, accountId, shareStreak, shareActive, shareCompleted)
        if (!shareStreak && !shareActive && !shareCompleted) return@LaunchedEffect
        val needsSync =
            (shareStreak && (self.optNullableInt("current_streak") != localStats.currentStreak || self.optNullableInt("best_streak") != localStats.bestStreak)) ||
            (shareActive && self.optNullableInt("active_days") != localStats.activeDays) ||
            (shareCompleted && self.optNullableInt("completed_goals") != localStats.completedGoals)
        if (!needsSync) {
            SocialProfileSync.recordSyncedStats(context, accountId, localStats)
            return@LaunchedEffect
        }
        try {
            client.rpc(
                accountId,
                "sync_profile_stats",
                json(
                    "p_current_streak" to localStats.currentStreak,
                    "p_best_streak" to localStats.bestStreak,
                    "p_active_days" to localStats.activeDays,
                    "p_completed_goals" to localStats.completedGoals
                )
            )
            SocialProfileSync.recordSyncedStats(context, accountId, localStats)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Best-effort background sync; never interrupts the user.
        }
    }
    val shareInvite: (String) -> Unit = { code ->
        val invitation = SocialConfig.inviteLink(code)?.let { "$it\nCódigo: $code" } ?: context.getString(R.string.social_share_code, code)
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, context.getString(R.string.social_share_body, invitation))
                },
                context.getString(R.string.social_share_title)
            )
        )
    }

    val showAuth = account == null && current?.status?.optBoolean("enabled") != false
    val feedScroll = key(owner) { rememberLazyListState() }
    val sectionScroll = key(owner, subRoute, targetUser, activityEvent) { rememberLazyListState() }
    if (subRoute == "chat_thread" && account != null && chatPeer != null) {
        Column(
            modifier = Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(onClick = closeChat, enabled = !busy) {
                Text(stringResource(R.string.social_back))
            }
            notice?.let { message ->
                Text(message, color = Lavender, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            SocialChatThreadPanel(
                client = client,
                owner = account.id,
                peer = chatPeer,
                busy = busy,
                run = run,
                onNotice = { notice = it },
                onReportMessage = { reportMessageId = it },
                onInboxChanged = onInboxChanged,
                onOpenSharedPost = { messageId ->
                    run {
                        val shared = client.rpc(account.id, "chat_post", json("p_message" to messageId)) as? JSONObject
                        if (shared != null) openPost(shared)
                        else notice = context.getString(R.string.social_chats_shared_unavailable)
                    }
                }
            )
        }
    } else LazyColumn(
        Modifier
            .fillMaxSize()
            .imePadding(),
        state = if (subRoute == "feed" && targetUser == null) feedScroll else sectionScroll,
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top header adapts cleanly to sub-route
        if (!showAuth || busy || notice != null) item(key = "header") {
            when {
                showAuth -> Unit
                account != null && changingPassword -> SectionTitle(stringResource(R.string.social_change_password))
                account != null && deleting -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { deleting = false }, enabled = !busy) { Text(stringResource(R.string.social_settings_back)) }
                        Brand()
                    }
                    SectionTitle(stringResource(R.string.social_delete_account))
                }
                targetUser != null -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { targetUser = null }, enabled = !busy) {
                            Text(if (subRoute == "friends") stringResource(R.string.social_friends_back) else "‹  Social")
                        }
                        TextButton(onClick = { notice = null; state = null; refresh++ }, enabled = !busy) { Text(stringResource(R.string.common_refresh), color = Muted) }
                    }
                }
                subRoute == "comments" -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = closePost, enabled = !busy) {
                            Text(stringResource(R.string.social_back))
                        }
                        Brand()
                    }
                    SectionTitle(stringResource(R.string.social_activity_post))
                }
                subRoute == "chats" -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { subRoute = "feed"; notice = null }, enabled = !busy) {
                            Text(stringResource(R.string.social_back))
                        }
                        TextButton(onClick = { notice = null; refresh++ }, enabled = !busy) {
                            Text(stringResource(R.string.common_refresh), color = Muted)
                        }
                    }
                    SectionTitle(stringResource(R.string.social_chats_title))
                }
                subRoute == "activity" || subRoute == "activity_post" -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = {
                            subRoute = if (subRoute == "activity_post") "activity" else "feed"
                            notice = null
                        }, enabled = !busy) {
                            Text(stringResource(if (subRoute == "activity_post") R.string.social_activity_back else R.string.social_activity_back_to_social))
                        }
                        TextButton(onClick = { notice = null; refresh++ }, enabled = !busy) {
                            Text(stringResource(R.string.social_activity_refresh))
                        }
                    }
                    SectionTitle(stringResource(if (subRoute == "activity_post") R.string.social_activity_post else R.string.social_activity))
                }
                subRoute == "friends" -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { subRoute = "feed" }, enabled = !busy) { Text(stringResource(R.string.social_back)) }
                        TextButton(onClick = { notice = null; state = null; refresh++ }, enabled = !busy) { Text(stringResource(R.string.common_refresh), color = Muted) }
                    }
                    SectionTitle(stringResource(R.string.social_friends))
                }
                subRoute == "settings" -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            if (onBackFromRoot != null) onBackFromRoot() else subRoute = "feed"
                        }, enabled = !busy) { Text(stringResource(R.string.story_back)) }
                        Brand()
                    }
                    SectionTitle(stringResource(R.string.social_settings))
                }
                else -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Brand()
                        TextButton(onClick = { notice = null; state = null; refresh++ }, enabled = !busy) { Text(stringResource(R.string.common_refresh), color = Muted) }
                    }
                    if (current?.status?.optBoolean("has_profile") == true && account != null) {
                        val incoming = current.friends.count { it.optString("status") == "pending" && it.optBoolean("incoming") }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = { subRoute = "chats"; notice = null },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                SocialInboxLabel(R.string.social_chats, unread?.messages ?: 0)
                            }
                            if (current.activity != null || current.activityError || unread != null) {
                                OutlinedButton(
                                    onClick = { subRoute = "activity"; notice = null },
                                    enabled = !busy,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    SocialInboxLabel(R.string.social_activity, unread?.activity ?: current.activity?.unread ?: 0)
                                }
                            }
                            OutlinedButton(
                                onClick = { subRoute = "friends"; notice = null },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                SocialInboxLabel(R.string.social_friends_nav, incoming)
                            }
                        }
                    } else {
                        SectionTitle("Social")
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            notice?.let {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .clip(RoundedCornerShape(14.dp))
                        .background(Lavender.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(it, color = Lavender, fontSize = 14.sp)
                }
            }
        }

        when {
            account != null && deleting -> item(key = "delete-${account.id}") {
                SheetCard {
                    Text(
                        stringResource(R.string.social_delete_warning),
                        color = Muted
                    )
                    EmailCode(
                        fixedEmail = account.email,
                        busy = busy,
                        send = { client.sendCode(it, false) },
                        verify = { email, code ->
                            client.deleteAccount(account.id, email, code)
                            deleting = false
                            subRoute = "feed"
                            onSummary(SocialSummary(loaded = false))
                            notice = context.getString(R.string.social_delete_received)
                        },
                        run = run,
                        verifyLabel = stringResource(R.string.social_delete_confirm)
                    )
                    TextButton(onClick = { deleting = false }, enabled = !busy) { Text(stringResource(R.string.common_cancel), color = Muted) }
                }
            }

            account != null && changingPassword -> item(key = "password-${account.id}") {
                SheetCard {
                    RecoveryForm(client, account, busy, run) {
                        changingPassword = false
                        notice = context.getString(R.string.auth_password_saved)
                    }
                    TextButton(onClick = { changingPassword = false }, enabled = !busy) { Text(stringResource(R.string.common_back)) }
                }
            }

            showAuth -> item(key = "login") {
                SocialAuthScreen(client, busy, run, onContinueOffline)
            }

            current == null -> item(key = "loading") {
                SheetCard {
                    Text(
                        if (notice == null && subRoute.startsWith("activity")) stringResource(R.string.social_activity_loading)
                        else if (notice == null) stringResource(R.string.social_loading_circle) else stringResource(R.string.social_local_available),
                        color = Muted
                    )
                    if (notice != null && account != null) {
                        AccountActions(busy, run, { client.logout(account.id); clearInvite(); onSummary(SocialSummary()) }, { deleting = true })
                    }
                }
            }

            !current.status.optBoolean("enabled") -> item(key = "disabled") {
                SheetCard {
                    HorizonBanner(height = 72.dp, accent = Muted)
                    Text(stringResource(R.string.social_disabled), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(stringResource(R.string.social_disabled_local), color = Muted)
                    if (account != null) {
                        AccountActions(busy, run, { client.logout(account.id); clearInvite(); onSummary(SocialSummary()) }, { deleting = true })
                    }
                }
            }

            account == null -> Unit

            !current.status.optBoolean("eligible") -> item(key = "not-eligible") {
                SheetCard {
                    HorizonBanner(height = 72.dp, accent = Gold)
                    Text(stringResource(R.string.social_pilot), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(stringResource(R.string.social_pilot_no_access), color = Muted)
                    TextButton(onClick = { changingPassword = true }, enabled = !busy) { Text(stringResource(R.string.social_change_password)) }
                    AccountActions(busy, run, { client.logout(account.id); clearInvite(); onSummary(SocialSummary()) }, { deleting = true })
                }
            }

            !current.status.optBoolean("has_profile") -> item(key = "create-profile-${account.id}") {
                SheetCard {
                    HorizonBanner(height = 76.dp, accent = Lavender)
                    Text(stringResource(R.string.social_create_profile), fontWeight = FontWeight.ExtraBold, fontSize = 21.sp)
                    Text(stringResource(R.string.social_private_default), color = Muted, fontSize = 14.sp)
                    ProfileForm(account.id, null, localAvatar, localBio, busy, run) { alias, name, bio, avatar, privacy, discoverable ->
                        client.rpc(account.id, "save_profile", profileArgs(alias, name, avatar, privacy, discoverable))
                        SocialProfileSync.recordSyncedAvatar(context, account.id, avatar)
                        runCatching {
                            client.rpc(
                                account.id,
                                "update_profile_sharing",
                                json(
                                    "p_bio" to bio.takeIf { it.isNotBlank() },
                                    "p_share_streak" to true,
                                    "p_share_active_days" to true,
                                    "p_share_completed_goals" to true
                                )
                            )
                            SocialProfileSync.recordSharingFlags(context, account.id, true, true, true)
                            client.rpc(
                                account.id,
                                "sync_profile_stats",
                                json(
                                    "p_current_streak" to localStats.currentStreak,
                                    "p_best_streak" to localStats.bestStreak,
                                    "p_active_days" to localStats.activeDays,
                                    "p_completed_goals" to localStats.completedGoals
                                )
                            )
                            SocialProfileSync.recordSyncedStats(context, account.id, localStats)
                        }
                        refresh++
                    }
                    AccountActions(busy, run, { client.logout(account.id); clearInvite(); onSummary(SocialSummary()) }, { deleting = true })
                }
            }

            targetUser != null -> {
                val personId = requireNotNull(targetUser)
                val peerSharedGoals = sharedGoals.filter { it.peerId == personId }
                item(key = "friend-profile-$personId") {
                    FriendProfileHeader(
                        profile = current.targetProfile,
                        personId = personId,
                        selfId = account.id,
                        friends = current.friends,
                        busy = busy,
                        onFriendAction = { action ->
                            run { change(client.rpc(account.id, "change_friend", json("p_user" to personId, "p_action" to action))) }
                        },
                        onRequestFriend = {
                            run { change(client.rpc(account.id, "request_friend", json("p_user" to personId))) }
                        },
                        onBlock = {
                            confirm = context.getString(R.string.social_confirm_block) to {
                                change(client.rpc(account.id, "set_block", json("p_user" to personId, "p_blocked" to true)))
                                targetUser = null
                            }
                        },
                        onReport = { report = personId to null },
                        onOpenChat = { peer -> openChat(peer, subRoute) }
                    )
                }
                if (personId != account.id && peerSharedGoals.isNotEmpty()) {
                    item(key = "friend-shared-goals-$personId") {
                        val friendRow = current.friends.find { it.optString("user_id") == personId }
                        val peerObj = json(
                            "user_id" to personId,
                            "display_name" to (current.targetProfile?.optString("display_name") ?: friendRow?.optString("display_name") ?: ""),
                            "alias" to (current.targetProfile?.optNullableString("alias") ?: friendRow?.optNullableString("alias")),
                            "avatar" to (current.targetProfile?.optNullableString("avatar") ?: friendRow?.optNullableString("avatar"))
                        )
                        FriendSharedGoalsCard(
                            goals = peerSharedGoals,
                            onOpenChat = { openChat(peerObj, subRoute) }
                        )
                    }
                }
                if (current.posts.isEmpty()) {
                    item(key = "friend-empty") {
                        SheetCard {
                            Text(
                                if (current.targetProfile == null) stringResource(R.string.social_wait_friend)
                                else stringResource(R.string.social_no_visible_posts),
                                color = Muted
                            )
                        }
                    }
                } else {
                    items(current.posts, key = { it.getString("id") }) { post ->
                        val postId = post.getString("id")
                        SocialPostCard(
                            post = post,
                            client = client,
                            owner = account.id,
                            refresh = refresh,
                            busy = busy,
                            onOpenProfile = {},
                            onSetCheer = if (personId != account.id) ({ enabled ->
                                setPostCheer(client, account.id, postId, enabled, context) { notice = it }
                            }) else null,
                            onWithdraw = if (personId == account.id) ({
                                confirm = context.getString(R.string.social_confirm_withdraw) to {
                                    val res = client.rpc(account.id, "withdraw_post", json("p_id" to postId))
                                    PublishedAchievementsStore(context).removeByPostId(account.id, postId)
                                    onPostWithdrawn(postId)
                                    change(res)
                                }
                            }) else null,
                            onReport = if (personId != account.id) ({ report = personId to postId }) else null,
                            onOpenComments = { openPost(post) },
                            onOpenPost = { openPost(post) },
                            onShareInChat = { sharingPostId = postId }
                        )
                    }
                }
            }

            subRoute == "comments" && commentsPost != null -> {
                val post = requireNotNull(commentsPost)
                item(key = "post-detail-${post.getString("id")}") {
                    PostDetails(
                        client = client,
                        owner = account.id,
                        post = post,
                        refresh = refresh,
                        busy = busy,
                        run = run,
                        onNotice = { notice = it },
                        onOpenProfile = { targetUser = post.getString("author_id") },
                        onShare = { sharingPostId = post.getString("id") },
                        onReportComment = { reportCommentId = it }
                    )
                }
            }

            subRoute == "chats" -> item(key = "chats-${account.id}-$refresh") {
                val acceptedFriends = current.friends.filter { it.optString("status") == "accepted" }
                SocialChatsInboxPanel(
                    client = client,
                    owner = account.id,
                    acceptedFriends = acceptedFriends,
                    busy = busy,
                    onNotice = { notice = it },
                    onOpenThread = { peer -> openChat(peer, null) }
                )
            }

            subRoute == "settings" -> item(key = "settings-${account.id}") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val self = current.selfProfile
                    if (self != null) {
                        SheetCard {
                            ProfileForm(account.id, self, localAvatar, localBio, busy, run) { alias, name, bio, avatar, privacy, discoverable ->
                                client.rpc(account.id, "save_profile", profileArgs(alias, name, avatar, privacy, discoverable))
                                SocialProfileSync.recordSyncedAvatar(context, account.id, avatar)
                                runCatching { client.rpc(account.id, "update_profile_sharing", json("p_bio" to bio)) }
                                client.memoryCache.clear()
                                refresh++
                                notice = context.getString(R.string.social_profile_saved)
                            }
                        }
                        ProfileStatsSharingCard(
                            profile = self,
                            busy = busy,
                            onToggle = { shareStreak, shareActive, shareCompleted ->
                                run {
                                    client.rpc(
                                        account.id,
                                        "update_profile_sharing",
                                        json(
                                            "p_share_streak" to shareStreak,
                                            "p_share_active_days" to shareActive,
                                            "p_share_completed_goals" to shareCompleted
                                        )
                                    )
                                    SocialProfileSync.recordSharingFlags(context, account.id, shareStreak, shareActive, shareCompleted)
                                    if (shareStreak || shareActive || shareCompleted) {
                                        client.rpc(
                                            account.id,
                                            "sync_profile_stats",
                                            json(
                                                "p_current_streak" to localStats.currentStreak,
                                                "p_best_streak" to localStats.bestStreak,
                                                "p_active_days" to localStats.activeDays,
                                                "p_completed_goals" to localStats.completedGoals
                                            )
                                        )
                                        SocialProfileSync.recordSyncedStats(context, account.id, localStats)
                                    }
                                    refresh++
                                    notice = context.getString(R.string.social_profile_saved)
                                }
                            }
                        )
                    }
                    SocialPushSettings(account.id)
                    SheetCard {
                        Text(stringResource(R.string.social_account), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(stringResource(R.string.social_local_history), color = Muted, fontSize = 13.sp)
                        TextButton(onClick = { changingPassword = true }, enabled = !busy) {
                            Text(stringResource(R.string.social_change_password))
                        }
                        AccountActions(busy, run, {
                            client.logout(account.id)
                            clearInvite()
                            onSummary(SocialSummary())
                        }, { deleting = true })
                    }
                }
            }

            subRoute == "activity" -> {
                val page = current.activity
                if (page == null || page.entries.isEmpty()) item(key = "activity-empty") {
                    SheetCard {
                        Text(stringResource(when {
                            current.activityError -> R.string.social_activity_error
                            page == null -> R.string.social_activity_unavailable
                            else -> R.string.social_activity_empty
                        }), color = Muted)
                        if (current.activityError) {
                            OutlinedButton(onClick = { refresh++ }, enabled = !busy) {
                                Text(stringResource(R.string.common_retry))
                            }
                        }
                    }
                }
                if (page != null && page.unread > 0) item(key = "activity-mark-all") {
                    TextButton(onClick = {
                        run {
                            client.rpc(account.id, "mark_activity")
                            onInboxChanged()
                            refresh++
                        }
                    }, enabled = !busy) { Text(stringResource(R.string.social_activity_mark_all)) }
                }
                items(page?.entries.orEmpty(), key = { it.getString("id") }) { entry ->
                    val id = entry.getString("id")
                    ActivityRow(entry, busy, open = {
                        run {
                            if (entry.getBoolean("unread")) {
                                client.rpc(account.id, "mark_activity", json("p_event" to id))
                                onInboxChanged()
                            }
                            when (entry.getString("kind")) {
                                "friend_request" -> subRoute = "friends"
                                "friend_accepted" -> targetUser = entry.getString("actor_id")
                                "cheer", "comment", "comment_reply" -> {
                                    activityEvent = id
                                    subRoute = "activity_post"
                                }
                                "shared_goal_update", "shared_goal_completed" -> {
                                    openChat(
                                        json(
                                            "user_id" to entry.getString("actor_id"),
                                            "display_name" to entry.getString("display_name"),
                                            "alias" to entry.optNullableString("actor_alias"),
                                            "avatar" to entry.optNullableString("avatar")
                                        ),
                                        "activity"
                                    )
                                }
                            }
                        }
                    }, mark = {
                        run {
                            client.rpc(account.id, "mark_activity", json("p_event" to id))
                            onInboxChanged()
                            refresh++
                        }
                    })
                }
                if (page?.more == true) item(key = "activity-more") {
                    TextButton(onClick = {
                        run {
                            val next = client.activity(account.id, before = page.entries.last())
                            if (state === current) {
                                state = current.copy(activity = next.copy(entries =
                                    (page.entries + next.entries).distinctBy { it.getString("id") }
                                ))
                            }
                        }
                    }, enabled = !busy) { Text(stringResource(R.string.social_activity_more)) }
                }
            }

            subRoute == "activity_post" -> item(key = "activity-post") {
                val post = current.activityPost
                if (post == null) SheetCard { Text(stringResource(R.string.social_activity_source_unavailable), color = Muted) }
                else key(activityEvent) {
                    PostDetails(
                        client = client,
                        owner = account.id,
                        post = post,
                        refresh = refresh,
                        busy = busy,
                        run = run,
                        onNotice = { notice = it },
                        onOpenProfile = { targetUser = post.getString("author_id") },
                        onShare = { sharingPostId = post.getString("id") },
                        onReportComment = { reportCommentId = it },
                        focusRootId = post.optNullableString("comment_root_id"),
                        focusCommentId = post.optNullableString("comment_id")
                    )
                }
            }

            subRoute == "friends" -> item(key = "friends-${account.id}") {
                FriendsPanel(
                    client = client,
                    owner = account.id,
                    friends = current.friends,
                    blocks = current.blocks,
                    linkedCode = invite,
                    busy = busy,
                    run = run,
                    clearInvite = clearInvite,
                    onOpenProfile = { targetUser = it },
                    changed = ::change,
                    share = shareInvite
                )
            }

            else -> {
                val acceptedFriends = current.friends.filter { it.optString("status") == "accepted" }
                val pendingIncoming = current.friends.count { it.optString("status") == "pending" && it.optBoolean("incoming") }

                item(key = "circle-strip") {
                    Text(stringResource(R.string.social_circle), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Spacer(Modifier.height(6.dp))
                    CircleStrip(
                        friends = acceptedFriends,
                        pendingIncoming = pendingIncoming,
                        onOpenFriend = { targetUser = it },
                        onOpenFriends = { subRoute = "friends"; notice = null }
                    )
                }

                if (acceptedFriends.isEmpty()) {
                    item(key = "invite-cta") {
                        SheetCard {
                            HorizonBanner(height = 70.dp, accent = Gold)
                            Text(stringResource(R.string.social_start_circle), fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                            Text(
                                stringResource(R.string.social_invite_intro),
                                color = Muted,
                                fontSize = 14.sp
                            )
                            Button(
                                onClick = { subRoute = "friends"; notice = null },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(stringResource(R.string.social_first_friends)) }
                        }
                    }
                } else {
                    item(key = "feed-heading") {
                        Text(stringResource(R.string.social_recent_activity), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    }
                    if (current.posts.isEmpty()) {
                        item(key = "feed-empty") {
                            SheetCard {
                                Text(stringResource(R.string.social_no_posts), fontWeight = FontWeight.SemiBold)
                                Text(
                                    stringResource(R.string.social_feed_intro),
                                    color = Muted,
                                    fontSize = 14.sp
                                )
                            }
                        }
                    } else {
                        items(current.posts, key = { it.getString("id") }) { post ->
                            val postId = post.getString("id")
                            val personId = post.getString("author_id")
                            SocialPostCard(
                                post = post,
                                client = client,
                                owner = account.id,
                                refresh = refresh,
                                busy = busy,
                                onOpenProfile = { targetUser = personId },
                                onSetCheer = if (personId != account.id) ({ enabled ->
                                    setPostCheer(client, account.id, postId, enabled, context) { notice = it }
                                }) else null,
                                onWithdraw = if (personId == account.id) ({
                                    confirm = context.getString(R.string.social_confirm_withdraw) to {
                                        change(client.rpc(account.id, "withdraw_post", json("p_id" to postId)))
                                    }
                                }) else null,
                                onReport = if (personId != account.id) ({ report = personId to postId }) else null,
                                onOpenComments = { openPost(post) },
                                onOpenPost = { openPost(post) },
                                onShareInChat = { sharingPostId = postId }
                            )
                        }
                    }
                }

                if (more && current.posts.isNotEmpty()) {
                    item(key = "load-more") {
                        OutlinedButton(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                run {
                                    val last = current.posts.last()
                                    val next = client.rpc(
                                        account.id,
                                        "list_posts",
                                        json(
                                            "p_author" to targetUser,
                                            "p_before_at" to last.getString("published_at"),
                                            "p_before_id" to last.getString("id")
                                        )
                                    ).objects()
                                    if (state === current) {
                                        state = current.copy(posts = (current.posts + next).distinctBy { it.getString("id") })
                                        more = next.size == 20
                                    }
                                }
                            }
                        ) { Text(stringResource(R.string.social_load_more)) }
                    }
                }
            }
        }
    }

    confirm?.let { (message, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.common_confirm)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { confirm = null; run(action) }) { Text(stringResource(R.string.common_confirm)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
    report?.let { (person, post) ->
        if (owner != null) {
            ReportDialog({ report = null }) { reason ->
                report = null
                run {
                    notice = if (client.rpc(owner, "report", json("p_user" to person, "p_post" to post, "p_reason" to reason)) == true)
                        context.getString(R.string.social_report_received) else context.getString(R.string.social_report_retry)
                }
            }
        }
    }
    reportCommentId?.let { commentId ->
        if (owner != null) {
            ReportDialog({ reportCommentId = null }) { reason ->
                reportCommentId = null
                run {
                    notice = if (client.reportComment(owner, commentId, reason))
                        context.getString(R.string.social_report_received) else context.getString(R.string.social_report_retry)
                }
            }
        }
    }
    reportMessageId?.let { messageId ->
        if (owner != null) {
            ReportDialog({ reportMessageId = null }) { reason ->
                reportMessageId = null
                run {
                    notice = if (client.reportMessage(owner, messageId, reason))
                        context.getString(R.string.social_report_received) else context.getString(R.string.social_report_retry)
                }
            }
        }
    }
    sharingPostId?.let { sharedPostId ->
        if (owner != null) {
            val accepted = current?.friends.orEmpty().filter { it.optString("status") == "accepted" }
            SharePostToChatDialog(
                friends = accepted,
                busy = busy,
                onDismiss = { sharingPostId = null },
                onSelectFriend = { peerId ->
                    sharingPostId = null
                    run {
                        val res = client.sendMessage(owner, java.util.UUID.randomUUID().toString(), peerId, "", refPostId = sharedPostId)
                        notice = if (res.optString("status") == "sent") context.getString(R.string.social_chats_sent_to_chat)
                        else outcome(context, res.optString("status"))
                    }
                }
            )
        }
    }
}

private suspend fun setPostCheer(
    client: SocialClient,
    owner: String,
    postId: String,
    enabled: Boolean,
    context: android.content.Context,
    onNotice: (String?) -> Unit
): Boolean = try {
    val result = client.rpc(owner, "set_cheer", json("p_post" to postId, "p_enabled" to enabled))
    val success = result == if (enabled) "cheered" else "uncheered"
    if (!success) onNotice(outcome(context, result))
    success
} catch (error: CancellationException) {
    throw error
} catch (error: SocialError) {
    onNotice(error.message)
    false
} catch (_: Exception) {
    onNotice(context.getString(R.string.social_action_error))
    false
}

@Composable
private fun PostDetails(
    client: SocialClient,
    owner: String,
    post: JSONObject,
    refresh: Int,
    busy: Boolean,
    run: SocialAction,
    onNotice: (String?) -> Unit,
    onOpenProfile: () -> Unit,
    onShare: () -> Unit,
    onReportComment: (String) -> Unit,
    focusRootId: String? = null,
    focusCommentId: String? = null
) {
    val context = LocalContext.current
    val postId = post.getString("id")
    val authorId = post.getString("author_id")
    SocialCommentsPanel(
        client = client,
        owner = owner,
        post = post,
        busy = busy,
        run = run,
        onNotice = onNotice,
        onReportComment = onReportComment,
        focusRootId = focusRootId,
        focusCommentId = focusCommentId
    ) { openComposer ->
        SocialPostCard(
            post = post,
            client = client,
            owner = owner,
            refresh = refresh,
            busy = busy,
            onOpenProfile = onOpenProfile,
            onSetCheer = if (authorId != owner) ({ enabled ->
                setPostCheer(client, owner, postId, enabled, context, onNotice)
            }) else null,
            onWithdraw = null,
            onReport = null,
            onOpenComments = openComposer,
            onShareInChat = onShare.takeUnless { post.optString("audience") == "direct" },
            expanded = true
        )
    }
}

@Composable
internal fun MySocialPostsSection(
    client: SocialClient,
    owner: String,
    onOpenSettings: () -> Unit,
    onPostWithdrawn: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var posts by remember(owner) { mutableStateOf<List<JSONObject>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmWithdraw by remember(owner) { mutableStateOf<String?>(null) }

    var commentsPost by remember(owner) { mutableStateOf<JSONObject?>(null) }
    var reportCommentId by remember(owner) { mutableStateOf<String?>(null) }

    var shareRecipients by remember(owner) { mutableStateOf<List<JSONObject>?>(null) }

    val run: SocialAction = { action ->
        if (!busy) {
            busy = true
            notice = null
            scope.launch {
                try {
                    action()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: SocialError) {
                    notice = error.message
                } catch (_: Exception) {
                    notice = context.getString(R.string.social_action_error)
                } finally {
                    busy = false
                }
            }
        }
    }

    val closeComments: () -> Unit = {
        commentsPost = null
        notice = null
        refresh++
    }
    BackHandler(enabled = commentsPost != null) {
        if (!busy) closeComments()
    }

    LaunchedEffect(owner, refresh) {
        try {
            posts = client.rpc(owner, "list_posts", json("p_author" to owner)).objects()
        } catch (error: CancellationException) {
            throw error
        } catch (error: SocialError) {
            notice = error.message
            posts = emptyList()
        } catch (_: Exception) {
            notice = context.getString(R.string.social_posts_failed)
            posts = emptyList()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        notice?.let { Text(it, color = Lavender, fontSize = 13.sp) }
        val loaded = posts
        val selected = commentsPost
        when {
            selected != null -> {
                val top = remember { BringIntoViewRequester() }
                LaunchedEffect(selected) {
                    withFrameNanos { }
                    top.bringIntoView()
                }
                TextButton(onClick = closeComments, enabled = !busy, modifier = Modifier.bringIntoViewRequester(top)) {
                    Text(stringResource(R.string.social_back))
                }
                key(selected.getString("id")) {
                    PostDetails(
                        client = client,
                        owner = owner,
                        post = selected,
                        refresh = refresh,
                        busy = busy,
                        run = run,
                        onNotice = { notice = it },
                        onOpenProfile = closeComments,
                        onShare = {
                            run {
                                shareRecipients = client.rpc(owner, "list_friends").objects()
                                    .filter { it.optString("status") == "accepted" }
                            }
                        },
                        onReportComment = { reportCommentId = it }
                    )
                }
            }
            loaded == null -> SheetCard { Text(stringResource(R.string.social_loading_posts), color = Muted) }
            loaded.isEmpty() -> SheetCard {
                Text(stringResource(R.string.social_no_own_posts), fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.social_own_posts_intro),
                    color = Muted,
                    fontSize = 14.sp
                )
                TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.social_setup_profile)) }
            }
            else -> loaded.forEach { post ->
                val postId = post.getString("id")
                key(postId, refresh) {
                    SocialPostCard(
                        post = post,
                        client = client,
                        owner = owner,
                        refresh = refresh,
                        busy = busy,
                        onOpenProfile = null,
                        onSetCheer = null,
                        onWithdraw = { confirmWithdraw = postId },
                        onReport = null,
                        onOpenComments = { commentsPost = post; notice = null },
                        onOpenPost = { commentsPost = post; notice = null }
                    )
                }
            }
        }
    }

    val selectedPost = commentsPost
    val recipients = shareRecipients
    if (selectedPost != null && recipients != null) {
        SharePostToChatDialog(
            friends = recipients,
            busy = busy,
            onDismiss = { shareRecipients = null },
            onSelectFriend = { peerId ->
                shareRecipients = null
                run {
                    val sent = client.sendMessage(
                        owner, java.util.UUID.randomUUID().toString(), peerId, "",
                        refPostId = selectedPost.getString("id")
                    )
                    notice = if (sent.optString("status") == "sent") context.getString(R.string.social_chats_sent_to_chat)
                    else outcome(context, sent.optString("status"))
                }
            }
        )
    }

    reportCommentId?.let { commentId ->
        ReportDialog({ reportCommentId = null }) { reason ->
            reportCommentId = null
            run {
                notice = context.getString(
                    if (client.reportComment(owner, commentId, reason)) R.string.social_report_received
                    else R.string.social_report_retry
                )
            }
        }
    }

    confirmWithdraw?.let { postId ->
        AlertDialog(
            onDismissRequest = { confirmWithdraw = null },
            title = { Text(stringResource(R.string.social_post_withdraw)) },
            text = { Text(stringResource(R.string.social_withdraw_keeps_data)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmWithdraw = null
                    busy = true
                    scope.launch {
                        try {
                            client.rpc(owner, "withdraw_post", json("p_id" to postId))
                            PublishedAchievementsStore(context).removeByPostId(owner, postId)
                            onPostWithdrawn(postId)
                            notice = context.getString(R.string.social_post_withdrawn)
                            refresh++
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: SocialError) {
                            notice = error.message
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.social_withdraw)) }
            },
            dismissButton = { TextButton(onClick = { confirmWithdraw = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
}

@Composable
private fun SocialInboxLabel(label: Int, count: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label))
        if (count > 0) {
            val unreadLabel = stringResource(R.string.social_inbox_unread, count)
            Badge(
                modifier = Modifier.semantics { contentDescription = unreadLabel },
                containerColor = Gold,
                contentColor = Night
            ) { Text(if (count > 99) "99+" else count.toString(), fontWeight = FontWeight.ExtraBold) }
        }
    }
}

@Composable
private fun FriendProfileHeader(
    profile: JSONObject?,
    personId: String,
    selfId: String,
    friends: List<JSONObject>,
    busy: Boolean,
    onFriendAction: (String) -> Unit,
    onRequestFriend: () -> Unit,
    onBlock: () -> Unit,
    onReport: () -> Unit,
    onOpenChat: (JSONObject) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val friendRow = friends.find { it.optString("user_id") == personId }
    val relation = profile?.optNullableString("relation") ?: when {
        personId == selfId -> "self"
        friendRow?.optString("status") == "accepted" -> "friends"
        friendRow?.optString("status") == "pending" && friendRow.optBoolean("incoming") -> "pending_in"
        friendRow?.optString("status") == "pending" -> "pending_out"
        else -> "none"
    }
    val displayName = profile?.optString("display_name")
        ?: friendRow?.optString("display_name")
        ?: stringResource(R.string.social_daynu_profile)
    val alias = profile?.optNullableString("alias") ?: friendRow?.optNullableString("alias")
    val bio = profile?.optNullableString("bio")
    val avatar = profile?.optNullableString("avatar") ?: friendRow?.optNullableString("avatar")
    val postsCount = profile?.optInt("posts_count", -1) ?: -1
    val memoriesCount = profile?.optInt("memories_count", -1) ?: -1
    val currentStreak = profile?.optNullableInt("current_streak")
    val bestStreak = profile?.optNullableInt("best_streak")
    val activeDays = profile?.optNullableInt("active_days")
    val completedGoals = profile?.optNullableInt("completed_goals")

    SheetCard {
        Box(Modifier.fillMaxWidth()) {
            HorizonBanner(height = 84.dp, accent = if (relation == "friends") Gold else Lavender)
            if (personId != selfId) {
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                        Text("⋯", color = Paper, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (relation == "friends") {
                            DropdownMenuItem(text = { Text(stringResource(R.string.social_unfriend)) }, onClick = { menuOpen = false; onFriendAction("remove") })
                        }
                        if (profile != null || friendRow != null) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.social_report_profile)) }, onClick = { menuOpen = false; onReport() })
                        }
                        DropdownMenuItem(text = { Text(stringResource(R.string.social_block_account)) }, onClick = { menuOpen = false; onBlock() })
                    }
                }
            }
            SocialAvatar(
                avatar = avatar,
                displayName = displayName,
                size = 86.dp,
                ringColor = Night,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp)
                    .offset(y = 28.dp)
            )
        }
        Spacer(Modifier.height(26.dp))
        Text(displayName, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
        if (alias != null) Text("@$alias", color = Lavender, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        if (!bio.isNullOrBlank()) {
            Text(bio, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp))
        }
        if (profile == null) {
            Text(stringResource(R.string.social_profile_unavailable), color = Muted, fontSize = 13.sp)
        } else {
            val sharedStatItems = buildList {
                if (currentStreak != null) {
                    add(Triple("✦ $currentStreak", stringResource(R.string.profile_streak), Gold))
                }
                if (bestStreak != null) {
                    add(Triple("★ $bestStreak", stringResource(R.string.social_friend_best_streak), Gold))
                }
                if (activeDays != null) {
                    add(Triple("☀ $activeDays", stringResource(R.string.profile_active_days), Gold))
                }
                if (completedGoals != null) {
                    add(Triple("✓ $completedGoals", stringResource(R.string.social_friend_completed_goals), Lavender))
                }
                if (memoriesCount > 0) {
                    add(Triple("◈ $memoriesCount", stringResource(R.string.social_friend_published_memories), Lavender))
                }
                if (postsCount >= 0) {
                    add(Triple("✦ $postsCount", stringResource(R.string.social_friend_published_posts), Lavender))
                }
            }
            if (sharedStatItems.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    sharedStatItems.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { (value, label, accent) ->
                                Column(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Night.copy(alpha = 0.55f))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(value, color = accent, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                    Text(label, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (personId != selfId) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (relation) {
                    "friends" -> {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Gold.copy(alpha = 0.16f))
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(stringResource(R.string.social_friends_confirmed), color = Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Button(
                            onClick = {
                                onOpenChat(json(
                                    "user_id" to personId,
                                    "display_name" to displayName,
                                    "alias" to alias,
                                    "avatar" to avatar
                                ))
                            },
                            enabled = !busy
                        ) {
                            Text(stringResource(R.string.social_chats_send_message))
                        }
                    }
                    "pending_in" -> {
                        Button(onClick = { onFriendAction("accept") }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.social_accept_request)) }
                        OutlinedButton(onClick = { onFriendAction("reject") }, enabled = !busy) { Text(stringResource(R.string.common_reject)) }
                    }
                    "pending_out" -> {
                        OutlinedButton(onClick = { onFriendAction("cancel") }, enabled = !busy) { Text(stringResource(R.string.social_cancel_request)) }
                    }
                    else -> {
                        Button(onClick = onRequestFriend, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.social_add_friend)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FriendsPanel(
    client: SocialClient,
    owner: String,
    friends: List<JSONObject>,
    blocks: List<JSONObject>,
    linkedCode: String?,
    busy: Boolean,
    run: SocialAction,
    clearInvite: () -> Unit,
    onOpenProfile: (String) -> Unit,
    changed: (Any?) -> Unit,
    share: (String) -> Unit
) {
    var alias by rememberSaveable { mutableStateOf("") }
    var searchNote by rememberSaveable { mutableStateOf<Int?>(null) }
    var found by remember { mutableStateOf<JSONObject?>(null) }
    var invitation by rememberSaveable { mutableStateOf<String?>(null) }
    var showCodeField by rememberSaveable(linkedCode) { mutableStateOf(!linkedCode.isNullOrBlank()) }
    var code by rememberSaveable(linkedCode) { mutableStateOf(linkedCode.orEmpty()) }
    var showBlocks by rememberSaveable { mutableStateOf(false) }

    val incoming = friends.filter { it.optString("status") == "pending" && it.optBoolean("incoming") }
    val outgoing = friends.filter { it.optString("status") == "pending" && !it.optBoolean("incoming") }
    val accepted = friends.filter { it.optString("status") == "accepted" }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Incoming requests first when present
        if (incoming.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Panel)
                    .border(1.dp, Gold.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(stringResource(R.string.social_requests_incoming_count, incoming.size), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Gold)
                incoming.forEach { person ->
                    val id = person.getString("user_id")
                    val name = person.optString("display_name").ifBlank { person.optString("alias") }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !busy) { onOpenProfile(id) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SocialAvatar(person.optNullableString("avatar"), name, 44.dp)
                            Column(Modifier.weight(1f)) {
                                Text(name, fontWeight = FontWeight.Bold)
                                Text("@${person.optString("alias")}", color = Lavender, fontSize = 13.sp)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                                onClick = { run { changed(client.rpc(owner, "change_friend", json("p_user" to id, "p_action" to "accept"))) } }
                            ) { Text(stringResource(R.string.common_accept)) }
                            OutlinedButton(
                                enabled = !busy,
                                onClick = { run { changed(client.rpc(owner, "change_friend", json("p_user" to id, "p_action" to "reject"))) } }
                            ) { Text(stringResource(R.string.common_reject)) }
                        }
                    }
                }
            }
        }

        // 2. Search by exact alias (explicit format, example without @, generic not-found)
        SheetCard {
            Text(stringResource(R.string.social_find_alias), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            val normalizedAlias = alias.trim().lowercase()
            val aliasValid = Regex("[a-z0-9_]{3,24}").matches(normalizedAlias)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it.take(24); found = null; searchNote = null },
                    label = { Text(stringResource(R.string.social_alias)) },
                    placeholder = { Text("cuenta1", color = Muted) },
                    prefix = { Text("@", color = Lavender) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    enabled = !busy && alias.isNotBlank(),
                    onClick = {
                        if (!aliasValid) {
                            found = null
                            searchNote = R.string.social_alias_invalid_format
                        } else {
                            searchNote = null
                            run {
                                val result = client.rpc(owner, "find_alias", json("p_alias" to normalizedAlias)) as JSONObject
                                found = result.takeIf { it.optString("status") == "found" }
                                if (found == null) searchNote = R.string.social_alias_not_found_generic
                            }
                        }
                    }
                ) { Text(stringResource(R.string.common_search)) }
            }
            Text(stringResource(R.string.social_alias_format_hint), color = Muted, fontSize = 12.sp)
            searchNote?.let { noteRes ->
                Text(stringResource(noteRes), color = Lavender, fontSize = 13.sp)
            }
            found?.let { match ->
                val personId = match.getString("user_id")
                val matchName = match.optString("display_name").ifBlank { match.optString("alias") }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF1D1D29))
                        .clickable(enabled = !busy) { onOpenProfile(personId) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SocialAvatar(match.optNullableString("avatar"), matchName, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text(matchName, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("@${match.optString("alias")}", color = Lavender, fontSize = 13.sp)
                    }
                    Button(
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        onClick = { run { changed(client.rpc(owner, "request_friend", json("p_user" to personId))) } }
                    ) { Text(stringResource(R.string.common_add), fontSize = 13.sp) }
                }
            }
        }

        // 3. Outgoing requests
        if (outgoing.isNotEmpty()) {
            SheetCard {
                Text(stringResource(R.string.social_requests_outgoing_count, outgoing.size), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                outgoing.forEach { person ->
                    val id = person.getString("user_id")
                    val name = person.optString("display_name").ifBlank { person.optString("alias") }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SocialAvatar(person.optNullableString("avatar"), name, 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("@${person.optString("alias")}", color = Muted, fontSize = 12.sp)
                        }
                        TextButton(enabled = !busy, onClick = {
                            run { changed(client.rpc(owner, "change_friend", json("p_user" to id, "p_action" to "cancel"))) }
                        }) { Text(stringResource(R.string.common_cancel), color = Muted) }
                    }
                }
            }
        }

        // 4. Accepted friends list
        SheetCard {
            Text(stringResource(R.string.social_friends_count, accepted.size), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (accepted.isEmpty()) {
                Text(stringResource(R.string.social_no_friends), color = Muted, fontSize = 14.sp)
            } else {
                accepted.forEach { person ->
                    val id = person.getString("user_id")
                    val name = person.optString("display_name").ifBlank { person.optString("alias") }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !busy, role = Role.Button) { onOpenProfile(id) }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SocialAvatar(person.optNullableString("avatar"), name, 44.dp, ringColor = Lavender.copy(alpha = 0.5f))
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("@${person.optString("alias")}", color = Lavender, fontSize = 13.sp)
                        }
                        Text("›", color = Muted, fontSize = 22.sp)
                    }
                }
            }
        }

        // 5. Compact invitation card (Create, Have a code, Revoke)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Panel)
                .border(1.dp, Gold.copy(alpha = 0.30f), RoundedCornerShape(20.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(stringResource(R.string.social_invite_friend), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Gold)
            Text(stringResource(R.string.social_invite_expires), color = Muted, fontSize = 12.sp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    onClick = {
                        run {
                            val generated = client.rpc(owner, "create_invitation") as? String
                            if (generated == null) changed("rate_limited") else {
                                invitation = generated
                                share(generated)
                            }
                        }
                    }
                ) { Text(stringResource(R.string.social_invite_create)) }
                OutlinedButton(
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    onClick = { showCodeField = !showCodeField }
                ) { Text(if (showCodeField) stringResource(R.string.social_hide_code) else stringResource(R.string.social_have_code)) }
                TextButton(
                    enabled = !busy,
                    onClick = { run { client.rpc(owner, "revoke_invitations"); invitation = null; changed(true) } }
                ) { Text(stringResource(R.string.social_revoke_invites), color = Muted) }
            }
            invitation?.let { generated ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1C1B27))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(generated, fontSize = 12.sp, color = Lavender, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(enabled = !busy, onClick = { share(generated) }) { Text(stringResource(R.string.common_share)) }
                }
            }
            if (showCodeField) {
                OutlinedTextField(
                    code,
                    { code = it.take(32) },
                    label = { Text(stringResource(R.string.social_invite_code)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    enabled = !busy && invitationCode.matches(code.trim()),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        run {
                            val result = client.rpc(owner, "redeem_invitation", json("p_code" to code.trim()))
                            if (result == "pending" || result == "accepted") {
                                code = ""
                                showCodeField = false
                                clearInvite()
                            }
                            changed(result)
                        }
                    }
                ) { Text(stringResource(R.string.social_use_invite)) }
            }
        }

        // 6. Blocked accounts (collapsible)
        if (blocks.isNotEmpty()) {
            SheetCard {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { showBlocks = !showBlocks },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.social_blocks_count, blocks.size), fontWeight = FontWeight.SemiBold, color = Muted)
                    Text(if (showBlocks) "▴" else "▾", color = Muted)
                }
                if (showBlocks) {
                    blocks.forEach { person ->
                        val aliasText = person.optString("alias")
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("@$aliasText", color = Paper)
                            TextButton(enabled = !busy, onClick = {
                                run { changed(client.rpc(owner, "set_block", json("p_user" to person.getString("user_id"), "p_blocked" to false))) }
                            }) { Text(stringResource(R.string.social_unblock)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountActions(busy: Boolean, run: SocialAction, logout: suspend () -> Unit, delete: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy, onClick = { run(logout) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.social_logout)) }
        TextButton(enabled = !busy, onClick = delete) { Text(stringResource(R.string.social_delete_account), color = Muted) }
    }
}

@Composable
private fun EmailCode(
    fixedEmail: String?,
    busy: Boolean,
    send: suspend (String) -> Unit,
    verify: suspend (String, String) -> Unit,
    run: SocialAction,
    verifyLabel: String
) {
    var email by rememberSaveable { mutableStateOf(fixedEmail.orEmpty()) }
    var sentTo by rememberSaveable { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    val address = email.trim()
    if (fixedEmail == null) {
        OutlinedTextField(
            value = email,
            onValueChange = { email = it.take(254); code = "" },
            label = { Text(stringResource(R.string.auth_email)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
    } else {
        Text(stringResource(R.string.social_confirm_email_code, fixedEmail), color = Muted, fontSize = 14.sp)
    }
    OutlinedButton(
        enabled = !busy && android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches(),
        modifier = Modifier.fillMaxWidth(),
        onClick = { run { send(address); sentTo = address; code = "" } }
    ) { Text(if (sentTo == address) stringResource(R.string.auth_resend) else stringResource(R.string.auth_send)) }
    if (sentTo == address) {
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
            label = { Text(stringResource(R.string.auth_code)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            enabled = !busy && code.length == 6,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            onClick = { run { verify(address, code) } }
        ) { Text(verifyLabel, fontWeight = FontWeight.Bold) }
    }
}

private fun profileArgs(alias: String, name: String, avatar: String?, privacy: String, discoverable: Boolean) =
    json(
        "p_alias" to alias,
        "p_display_name" to name,
        "p_avatar" to avatar,
        "p_visibility" to privacy,
        "p_discoverable" to discoverable
    )

@Composable
private fun FriendSharedGoalsCard(
    goals: List<SharedGoalItem>,
    onOpenChat: () -> Unit
) {
    SheetCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.social_friend_shared_goals),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = Gold
            )
            TextButton(onClick = onOpenChat) {
                Text(stringResource(R.string.social_friend_shared_goals_open), color = Lavender, fontSize = 13.sp)
            }
        }
        goals.take(5).forEach { item ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Night.copy(alpha = 0.5f))
                    .border(
                        1.dp,
                        if (item.isCompleted) Gold.copy(alpha = 0.4f) else Lavender.copy(alpha = 0.25f),
                        RoundedCornerShape(14.dp)
                    )
                    .clickable(role = Role.Button, onClick = onOpenChat)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = item.targetDate?.toString() ?: when {
                        item.isCompleted -> stringResource(R.string.shared_goal_completed)
                        item.isScheduled -> stringResource(R.string.shared_goal_scheduled)
                        else -> stringResource(R.string.shared_goal_active)
                    }
                    Text(meta, color = Muted, fontSize = 12.sp)
                }
                Text(
                    if (item.isCompleted) "✓" else "›",
                    color = if (item.isCompleted) Gold else Lavender,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        }
    }
}

@Composable
private fun ProfileStatsSharingCard(
    profile: JSONObject,
    busy: Boolean,
    onToggle: (Boolean, Boolean, Boolean) -> Unit
) {
    val shareStreak = profile.optBoolean("share_streak")
    val shareActive = profile.optBoolean("share_active_days")
    val shareCompleted = profile.optBoolean("share_completed_goals")
    SheetCard {
        Text(stringResource(R.string.social_profile_stats_title), fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(stringResource(R.string.social_profile_stats_hint), color = Muted, fontSize = 12.sp)
        SocialToggle(stringResource(R.string.social_share_streak), shareStreak, !busy) {
            onToggle(it, shareActive, shareCompleted)
        }
        SocialToggle(stringResource(R.string.social_share_active_days), shareActive, !busy) {
            onToggle(shareStreak, it, shareCompleted)
        }
        SocialToggle(stringResource(R.string.social_share_completed_goals), shareCompleted, !busy) {
            onToggle(shareStreak, shareActive, it)
        }
    }
}

@Composable
private fun ProfileForm(
    owner: String,
    profile: JSONObject?,
    localAvatar: String?,
    localBio: String = "",
    busy: Boolean,
    run: SocialAction,
    save: suspend (String, String, String, String?, String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val old = profile?.toString()
    var alias by rememberSaveable(old) { mutableStateOf(profile?.optString("alias").orEmpty()) }
    var name by rememberSaveable(old) { mutableStateOf(profile?.optString("display_name").orEmpty()) }
    var bio by rememberSaveable(old, localBio) { mutableStateOf(profile?.optNullableString("bio") ?: localBio.take(160)) }
    var public by rememberSaveable(old) { mutableStateOf(profile?.optString("visibility") == "public") }
    var discoverable by rememberSaveable(old) { mutableStateOf(profile?.optBoolean("discoverable") ?: false) }
    val savedAvatar = profile?.optNullableString("avatar")
    val hasLocalAvatar = !localAvatar.isNullOrBlank()
    val linked = SocialProfileSync.isAvatarLinked(context, owner)
    var copyAvatar by rememberSaveable(owner, old, hasLocalAvatar, linked) {
        mutableStateOf(hasLocalAvatar && linked)
    }
    var removeAvatar by rememberSaveable(old) { mutableStateOf(false) }
    var confirmPrivate by remember { mutableStateOf(false) }
    val previewAvatar = if (copyAvatar) localAvatar else savedAvatar.takeUnless { removeAvatar }

    fun commit() = run {
        save(
            alias.trim().lowercase(),
            name.trim(),
            bio.trim(),
            previewAvatar,
            if (public) "public" else "private",
            discoverable
        )
        SocialProfileSync.setAvatarLinked(context, owner, copyAvatar && previewAvatar != null)
        SocialProfileSync.recordSyncedAvatar(context, owner, previewAvatar)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SocialAvatar(previewAvatar, name.ifBlank { alias.ifBlank { "D" } }, 56.dp, ringColor = Gold.copy(alpha = 0.7f))
            Column {
                Text(name.ifBlank { stringResource(R.string.social_your_name) }, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                if (alias.isNotBlank()) Text("@$alias", color = Lavender, fontSize = 14.sp)
            }
        }
        if (hasLocalAvatar) {
            SocialToggle(stringResource(R.string.social_copy_avatar), copyAvatar, !busy) { copyAvatar = it }
        }
        if (savedAvatar != null && !copyAvatar) {
            OutlinedButton(onClick = { removeAvatar = !removeAvatar }, enabled = !busy) {
                Text(stringResource(if (removeAvatar) R.string.common_undo else R.string.social_remove_avatar))
            }
        }
        OutlinedTextField(
            value = alias,
            onValueChange = { alias = it.take(24) },
            label = { Text(stringResource(R.string.social_exact_alias)) },
            prefix = { Text("@", color = Lavender) },
            supportingText = { Text(stringResource(R.string.social_alias_hint)) },
            enabled = !busy,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(60) },
            label = { Text(stringResource(R.string.social_profile_name)) },
            enabled = !busy,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = bio,
            onValueChange = { bio = it.take(160) },
            label = { Text(stringResource(R.string.social_profile_bio)) },
            enabled = !busy,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        SocialToggle(stringResource(R.string.social_public_toggle), public, !busy) { public = it }
        Text(
            if (public) stringResource(R.string.social_public_hint)
            else stringResource(R.string.social_private_hint),
            color = Muted,
            fontSize = 12.sp
        )
        SocialToggle(stringResource(R.string.social_discoverable), discoverable, !busy) { discoverable = it }
        Button(
            enabled = !busy && Regex("[a-z0-9_]{3,24}").matches(alias.trim().lowercase()) && name.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            onClick = {
                if (!public && profile?.optString("visibility") == "public") confirmPrivate = true else commit()
            }
        ) { Text(stringResource(R.string.social_save_profile), fontWeight = FontWeight.Bold) }
    }

    if (confirmPrivate) {
        AlertDialog(
            onDismissRequest = { confirmPrivate = false },
            title = { Text(stringResource(R.string.social_make_private)) },
            text = { Text(stringResource(R.string.social_make_private_confirm)) },
            confirmButton = { TextButton(onClick = { confirmPrivate = false; commit() }) { Text(stringResource(R.string.social_save_private)) } },
            dismissButton = { TextButton(onClick = { confirmPrivate = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
}

@Composable
internal fun SocialToggle(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Switch) { change(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = change, enabled = enabled)
    }
}

@Composable
private fun ReportDialog(close: () -> Unit, send: (String) -> Unit) {
    var reason by remember { mutableStateOf("privacy") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.social_report_reason)) },
        text = {
            Column {
                listOf(
                    "privacy" to stringResource(R.string.report_privacy),
                    "harassment" to stringResource(R.string.report_harassment),
                    "unsafe" to stringResource(R.string.report_unsafe),
                    "spam" to "Spam",
                    "other" to stringResource(R.string.report_other)
                ).forEach { (id, name) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.RadioButton) { reason = id },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(reason == id, { reason = id })
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { send(reason) }) { Text(stringResource(R.string.social_report_send)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.common_cancel)) } }
    )
}
