package app.daynu.social

import android.app.DatePickerDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.daynu.*
import app.daynu.R
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal suspend fun SocialClient.chatGoal(owner: String, peer: String, id: String? = null): JSONObject? =
    rpc(owner, "chat_goal", json("p_peer" to peer, "p_id" to id)) as? JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SharedGoalCard(
    item: SharedGoalItem,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val deviceZone = remember { ZoneId.systemDefault() }
    val statusRes = when (item.status) {
        "scheduled" -> R.string.shared_goal_scheduled
        "completed" -> R.string.shared_goal_completed
        else -> R.string.shared_goal_active
    }
    val accent = when {
        item.isCompleted -> Gold
        item.isScheduled -> Lavender
        else -> Gold.copy(alpha = 0.80f)
    }
    val peerShort = item.peerName.ifBlank { "@${item.peerAlias}" }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = DaynuRowShape,
        color = SurfaceLow,
        border = BorderStroke(0.75.dp, if (item.isCompleted) Gold.copy(alpha = 0.30f) else Hairline),
        onClick = onClick
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SocialAvatar(item.peerAvatar, item.peerName, 42.dp, ringColor = accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Paper,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val dateText = item.targetDate?.let { localizedDate(context, it) }
                val subtitle = buildList {
                    add(stringResource(R.string.shared_goal_with_friend, peerShort))
                    add(stringResource(statusRes))
                    if (dateText != null) add(dateText)
                }.joinToString(" · ")
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.isActive || item.isCompleted) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        DaynuPill(
                            text = stringResource(if (item.myDone) R.string.shared_goal_you_done else R.string.shared_goal_you_pending),
                            containerColor = if (item.myDone) GoldSoft else SurfaceHigh,
                            contentColor = if (item.myDone) Gold else Muted
                        )
                        DaynuPill(
                            text = stringResource(
                                if (item.peerDone) R.string.shared_goal_card_peer_done else R.string.shared_goal_peer_pending,
                                peerShort.take(14)
                            ),
                            containerColor = if (item.peerDone) LavenderSoft else SurfaceHigh,
                            contentColor = if (item.peerDone) Lavender else Muted
                        )
                    }
                }
                if (item.differsFromZone(deviceZone)) {
                    Text(stringResource(R.string.shared_goal_zone_note, item.targetZone.orEmpty()), color = Muted, fontSize = 11.sp)
                }
            }
            ChevronRightIcon(tint = Muted)
        }
    }
}

@Composable
internal fun SocialSharedGoalDialog(
    client: SocialClient,
    owner: String,
    peer: String,
    id: String?,
    stage: Int?,
    busy: Boolean,
    run: SocialAction,
    onDismiss: () -> Unit,
    onSent: () -> Unit,
    onChanged: (() -> Unit)? = null,
    onSavePersonalMemory: ((String) -> Unit)? = null,
    onPublishExperience: ((String) -> Unit)? = null,
    initialTitle: String = "",
) {
    val context = LocalContext.current
    val deviceZone = remember { ZoneId.systemDefault() }
    val proposalId = remember(owner, peer, id) { UUID.randomUUID().toString() }
    var result by remember(owner, peer, id) { mutableStateOf<JSONObject?>(null) }
    var loading by remember(owner, peer, id) { mutableStateOf(id != null) }
    var editing by remember(owner, peer, id) { mutableStateOf(id == null) }
    var editVersion by remember(owner, peer, id) { mutableIntStateOf(0) }
    var title by remember(owner, peer, id, initialTitle) { mutableStateOf(if (id == null) initialTitle.take(120) else "") }
    var description by remember(owner, peer, id) { mutableStateOf("") }
    var targetDate by remember(owner, peer, id) { mutableStateOf<LocalDate?>(null) }
    var notice by remember(owner, peer, id) { mutableStateOf<Int?>(null) }
    var refresh by remember(owner, peer, id) { mutableIntStateOf(0) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()

    LaunchedEffect(owner, peer, id, refresh, lifecycleState) {
        if (id != null) {
            loading = true
            result = null
            if (!lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            try {
                result = client.chatGoal(owner, peer, id)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notice = R.string.social_open_error
            } finally {
                loading = false
            }
        }
    }

    fun pickDate() {
        val today = LocalDate.now(deviceZone)
        val initial = targetDate?.coerceAtLeast(today) ?: today
        DatePickerDialog(
            context,
            { _, year, month, dayOfMonth ->
                targetDate = LocalDate.of(year, month + 1, dayOfMonth)
                if (notice == R.string.shared_goal_past_date) notice = null
            },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth
        ).apply {
            datePicker.minDate = today.atStartOfDay(deviceZone).toInstant().toEpochMilli()
            show()
        }
    }

    fun change(action: String, expectedVersion: Int? = null) {
        val goal = result ?: return
        val goalId = id ?: return
        run {
            try {
                val args = json(
                    "p_peer" to peer,
                    "p_id" to goalId,
                    "p_version" to (expectedVersion ?: goal.getInt("version")),
                    "p_action" to action,
                    "p_title" to title,
                    "p_description" to description,
                    "p_target_date" to targetDate?.toString(),
                    "p_target_zone" to targetDate?.let { deviceZone.id }
                )
                val status = client.rpc(owner, "change_chat_goal", args)
                if (status == "past_date") {
                    notice = R.string.shared_goal_past_date
                    return@run
                }
                notice = when (status) {
                    "updated" -> null
                    "stale" -> R.string.shared_goal_stale
                    "rate_limited" -> R.string.shared_goal_rate_limited
                    else -> R.string.shared_goal_unavailable
                }
                editing = false
                refresh++
                if (status == "updated") onChanged?.invoke()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // Reload before retrying: the server may have committed the transition.
                editing = false
                refresh++
                throw error
            }
        }
    }

    val goal = result.takeIf { lifecycleState.isAtLeast(Lifecycle.State.RESUMED) }
    val status = goal?.optString("status")
    val statusLabel = when (status) {
        "pending" -> R.string.shared_goal_pending
        "scheduled" -> R.string.shared_goal_scheduled
        "active" -> R.string.shared_goal_active
        "completed" -> R.string.shared_goal_completed
        "rejected" -> R.string.shared_goal_rejected
        "cancelled" -> R.string.shared_goal_cancelled
        "abandoned" -> R.string.shared_goal_abandoned
        "expired" -> R.string.shared_goal_expired
        else -> R.string.shared_goal_unavailable
    }
    AlertDialog(
        onDismissRequest = {
            if (!busy) {
                if (id != null && editing) editing = false else onDismiss()
            }
        },
        title = { Text(stringResource(if (id == null) R.string.shared_goal_propose else R.string.shared_goal_label)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                notice?.let { Text(stringResource(it)) }
                when {
                    loading -> LinearProgressIndicator()
                    editing -> {
                        Text(stringResource(R.string.shared_goal_visible_to_pair))
                        OutlinedTextField(title, { title = it.take(120) }, label = { Text(stringResource(R.string.shared_goal_title)) },
                            enabled = !busy, maxLines = 2)
                        OutlinedTextField(description, { description = it.take(500) },
                            label = { Text(stringResource(R.string.shared_goal_description)) }, enabled = !busy, maxLines = 4)
                        Text(stringResource(R.string.shared_goal_date_optional), color = Muted, fontSize = 13.sp)
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = ::pickDate,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(targetDate?.let { localizedDate(context, it) } ?: stringResource(R.string.shared_goal_pick_date))
                            }
                            if (targetDate != null) {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        targetDate = null
                                        if (notice == R.string.shared_goal_past_date) notice = null
                                    },
                                    modifier = Modifier.align(Alignment.Start)
                                ) {
                                    Text(stringResource(R.string.shared_goal_clear_date), color = Muted)
                                }
                            }
                        }
                    }
                    goal == null -> if (notice == null) Text(stringResource(R.string.shared_goal_unavailable))
                    else -> {
                        val goalTitle = goal.optString("title")
                        Text(goalTitle, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        goal.optString("description").takeIf(String::isNotBlank)?.let { Text(it) }
                        Text(stringResource(statusLabel), color = Lavender)
                        val goalDate = goal.optNullableString("target_date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        val goalZone = goal.optNullableString("target_zone")
                        if (goalDate != null) {
                            Text(localizedDate(context, goalDate), color = Paper, fontSize = 14.sp)
                            if (!goalZone.isNullOrBlank() && goalZone != deviceZone.id) {
                                Text(stringResource(R.string.shared_goal_zone_note, goalZone), color = Muted, fontSize = 12.sp)
                            }
                        }
                        if (goal.optBoolean("my_done")) Text(stringResource(R.string.shared_goal_my_done), color = Gold)
                        if (goal.optBoolean("peer_done")) Text(stringResource(R.string.shared_goal_peer_done), color = Muted)

                        if (status == "pending" && goal.optBoolean("revision_mine")) {
                            TextButton(enabled = !busy, onClick = { change("withdraw") }) { Text(stringResource(R.string.social_withdraw)) }
                        } else if (status == "pending") {
                            TextButton(enabled = !busy, onClick = { change("reject") }) { Text(stringResource(R.string.shared_goal_reject)) }
                            TextButton(enabled = !busy, onClick = {
                                title = goalTitle
                                description = goal.optString("description")
                                targetDate = goalDate
                                notice = R.string.shared_goal_past_date.takeIf { goalDate?.isBefore(LocalDate.now(deviceZone)) == true }
                                editVersion = goal.getInt("version")
                                editing = true
                            }) { Text(stringResource(R.string.shared_goal_counter)) }
                        } else if (status in setOf("active", "scheduled")) {
                            TextButton(enabled = !busy, onClick = { change("leave") }) { Text(stringResource(R.string.shared_goal_leave)) }
                        }

                        if ((goal.optBoolean("my_done") || status == "completed") && (onSavePersonalMemory != null || onPublishExperience != null)) {
                            onSavePersonalMemory?.let { saveMemory ->
                                OutlinedButton(enabled = !busy, onClick = { onDismiss(); saveMemory(goalTitle) }) {
                                    Text(stringResource(R.string.shared_goal_save_memory))
                                }
                            }
                            onPublishExperience?.let { publishExp ->
                                TextButton(enabled = !busy, onClick = { onDismiss(); publishExp(goalTitle) }) {
                                    Text(stringResource(R.string.shared_goal_share_experience), color = Lavender)
                                }
                            }
                        }
                    }
                }
                if (id != null && !editing && !loading) {
                    TextButton(enabled = !busy, onClick = { notice = null; refresh++ }) {
                        Text(stringResource(R.string.common_refresh))
                    }
                }
            }
        },
        confirmButton = {
            when {
                editing -> DaynuPrimaryButton(enabled = !busy && !loading && (id == null || goal != null) && title.isNotBlank(), onClick = {
                    if (targetDate?.isBefore(LocalDate.now(deviceZone)) == true) {
                        notice = R.string.shared_goal_past_date
                    } else if (id != null) change("counteroffer", editVersion) else run {
                        val statusRes = client.rpc(owner, "propose_chat_goal", json(
                            "p_peer" to peer,
                            "p_id" to proposalId,
                            "p_title" to title,
                            "p_description" to description,
                            "p_stage" to stage,
                            "p_target_date" to targetDate?.toString(),
                            "p_target_zone" to targetDate?.let { deviceZone.id }
                        ))
                        if (statusRes == "sent") onSent() else notice = when (statusRes) {
                            "rate_limited" -> R.string.shared_goal_rate_limited
                            "stale" -> R.string.shared_goal_stale
                            "past_date" -> R.string.shared_goal_past_date
                            else -> R.string.shared_goal_unavailable
                        }
                    }
                }) { Text(stringResource(R.string.social_comments_send)) }
                goal != null && status == "pending" && !goal.optBoolean("revision_mine") ->
                    DaynuPrimaryButton(enabled = !busy, onClick = { change("accept") }) { Text(stringResource(R.string.shared_goal_accept), fontWeight = FontWeight.Bold) }
                goal != null && status == "active" && !goal.optBoolean("my_done") ->
                    DaynuPrimaryButton(enabled = !busy, onClick = { change("complete") }) { Text(stringResource(R.string.shared_goal_complete), fontWeight = FontWeight.Bold) }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = {
                if (id != null && editing) editing = false else onDismiss()
            }) {
                Text(stringResource(if (editing) R.string.common_cancel else R.string.common_close))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DirectSharedGoalFriendPicker(
    client: SocialClient,
    owner: String,
    onSelectFriend: (peerId: String) -> Unit,
    onInviteFriends: () -> Unit,
    onDismiss: () -> Unit
) {
    var friends by remember(owner) { mutableStateOf<List<JSONObject>?>(null) }
    var failed by remember(owner) { mutableStateOf(false) }

    LaunchedEffect(client, owner) {
        failed = false
        try {
            val all = client.rpc(owner, "list_friends").objects()
            friends = all.filter { it.optString("status") == "accepted" }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
            friends = emptyList()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.shared_goal_pick_friend),
                style = MaterialTheme.typography.headlineMedium,
                color = Paper
            )
            when {
                friends == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed -> Text(stringResource(R.string.social_open_error), color = Muted)
                friends!!.isEmpty() -> {
                    DaynuCard(color = SurfaceLow, border = null) {
                        Text(stringResource(R.string.shared_goal_empty_goals), style = MaterialTheme.typography.bodyMedium, color = Muted)
                        DaynuPrimaryButton(onClick = { onDismiss(); onInviteFriends() }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.shared_goal_invite_friend_cta), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        friends!!.forEach { friend ->
                            val peerId = friend.optString("user_id")
                            val name = friend.optString("display_name").ifBlank { "@${friend.optString("alias")}" }
                            val alias = friend.optString("alias")
                            val avatar = friend.optNullableString("avatar")
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = DaynuRowShape,
                                color = SurfaceLow,
                                border = BorderStroke(0.75.dp, Hairline),
                                onClick = { if (peerId.isNotBlank()) onSelectFriend(peerId) }
                            ) {
                                Row(
                                    Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    SocialAvatar(avatar, name, 40.dp)
                                    Column(Modifier.weight(1f)) {
                                        Text(name, style = MaterialTheme.typography.titleMedium, color = Paper)
                                        if (alias.isNotBlank()) Text("@$alias", style = MaterialTheme.typography.bodySmall, color = Lavender)
                                    }
                                    ChevronRightIcon(tint = Muted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
