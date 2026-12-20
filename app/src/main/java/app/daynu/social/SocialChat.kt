package app.daynu.social

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.*
import app.daynu.R
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal data class ChatMessagesPage(
    val available: Boolean,
    val muted: Boolean,
    val lastSeq: Long,
    val lastReadSeq: Long,
    val items: List<JSONObject>,
    val more: Boolean
)

internal suspend fun SocialClient.listChats(owner: String): List<JSONObject> =
    rpc(owner, "list_chats").objects()

internal suspend fun SocialClient.listMessages(
    owner: String,
    peerId: String,
    beforeSeq: Long? = null
): ChatMessagesPage {
    val result = rpc(owner, "list_messages", json("p_peer" to peerId, "p_before_seq" to beforeSeq)) as JSONObject
    return ChatMessagesPage(
        available = result.optBoolean("available"),
        muted = result.optBoolean("muted"),
        lastSeq = result.optLong("last_seq"),
        lastReadSeq = result.optLong("last_read_seq"),
        items = result.opt("items").objects(),
        more = result.optBoolean("more")
    )
}

internal suspend fun SocialClient.sendMessage(
    owner: String,
    id: String,
    peerId: String,
    body: String,
    replyToId: String? = null,
    refPostId: String? = null
): JSONObject = rpc(
    owner,
    "send_message",
    json(
        "p_id" to id,
        "p_peer" to peerId,
        "p_body" to body,
        "p_reply_to" to replyToId,
        "p_ref_post" to refPostId
    )
) as JSONObject

internal suspend fun SocialClient.withdrawMessage(owner: String, id: String): Boolean =
    (rpc(owner, "withdraw_message", json("p_id" to id)) as? Boolean) == true

internal suspend fun SocialClient.markChatRead(owner: String, peerId: String, seq: Long): Boolean =
    (rpc(owner, "mark_chat_read", json("p_peer" to peerId, "p_seq" to seq)) as? Boolean) == true

internal suspend fun SocialClient.setChatMuted(owner: String, peerId: String, muted: Boolean): Boolean =
    (rpc(owner, "set_chat_muted", json("p_peer" to peerId, "p_muted" to muted)) as? Boolean) == true

internal suspend fun SocialClient.reportMessage(owner: String, messageId: String, reason: String): Boolean =
    (rpc(owner, "report_message", json("p_id" to messageId, "p_reason" to reason)) as? Boolean) == true

@Composable
internal fun SocialChatsInboxPanel(
    client: SocialClient,
    owner: String,
    acceptedFriends: List<JSONObject>,
    busy: Boolean,
    onNotice: (String) -> Unit,
    onOpenThread: (JSONObject) -> Unit
) {
    val context = LocalContext.current
    var chats by remember(owner) { mutableStateOf<List<JSONObject>?>(null) }
    var reload by remember(owner) { mutableIntStateOf(0) }

    LaunchedEffect(owner, reload) {
        try {
            chats = client.listChats(owner)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SocialError) {
            onNotice(error.message ?: context.getString(R.string.social_open_error))
        } catch (_: Exception) {
            chats = emptyList()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val list = chats
        if (list == null) {
            SheetCard { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        } else if (list.isEmpty()) {
            SheetCard {
                Text(stringResource(R.string.social_chats_empty), color = Muted)
            }
        } else {
            list.forEach { conv ->
                val peerId = conv.getString("peer_id")
                val name = conv.optString("display_name")
                val alias = conv.optString("alias")
                val avatar = conv.optNullableString("avatar")
                val unread = conv.optInt("unread_count")
                val muted = conv.optBoolean("muted")
                val last = conv.optJSONObject("last_message")
                val preview = when {
                    last == null -> ""
                    last.optString("state") != "active" -> stringResource(R.string.social_chats_withdrawn)
                    last.optString("kind") == "post_ref" -> last.optString("body").ifBlank { stringResource(R.string.social_chats_shared_post) }
                    last.optString("kind") == "goal_card" -> stringResource(R.string.shared_goal_label)
                    else -> last.optString("body")
                }

                SheetCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy, role = Role.Button) {
                                onOpenThread(
                                    json(
                                        "user_id" to peerId,
                                        "display_name" to name,
                                        "alias" to alias,
                                        "avatar" to avatar
                                    )
                                )
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SocialAvatar(avatar, name, 44.dp, ringColor = if (unread > 0) Gold else Lavender.copy(alpha = 0.4f))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (unread > 0) {
                                    Text(
                                        stringResource(R.string.social_chats_unread_badge, unread),
                                        color = Gold,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                } else if (muted) {
                                    Text(stringResource(R.string.social_chats_muted_badge), color = Muted, fontSize = 11.sp)
                                }
                            }
                            if (preview.isNotBlank()) {
                                Text(preview, color = if (unread > 0) Paper else Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        // Quick start with any accepted friend not yet in active list
        val activePeers = list.orEmpty().map { it.getString("peer_id") }.toSet()
        val others = acceptedFriends.filter { it.getString("user_id") !in activePeers }
        if (others.isNotEmpty()) {
            Text(stringResource(R.string.social_chats_start_with), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Muted)
            others.forEach { friend ->
                val name = friend.optString("display_name")
                val alias = friend.optString("alias")
                val avatar = friend.optNullableString("avatar")
                SheetCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy, role = Role.Button) { onOpenThread(friend) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SocialAvatar(avatar, name, 38.dp)
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text("@$alias", color = Lavender, fontSize = 12.sp)
                        }
                        Text(stringResource(R.string.social_chats_send_message), color = Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SocialChatThreadPanel(
    client: SocialClient,
    owner: String,
    peer: JSONObject,
    busy: Boolean,
    run: SocialAction,
    onNotice: (String) -> Unit,
    onReportMessage: (String) -> Unit,
    onInboxChanged: () -> Unit,
    onOpenSharedPost: (String) -> Unit
) {
    val context = LocalContext.current
    val peerId = peer.getString("user_id")
    val peerName = peer.optString("display_name")
    val peerAlias = peer.optNullableString("alias")
    val peerAvatar = peer.optNullableString("avatar")

    var reload by remember(owner, peerId) { mutableIntStateOf(0) }
    var page by remember(owner, peerId) { mutableStateOf<ChatMessagesPage?>(null) }
    var draft by remember(owner, peerId) { mutableStateOf("") }
    var draftId by remember(owner, peerId) { mutableStateOf(UUID.randomUUID().toString()) }
    var quoteTarget by remember(owner, peerId) { mutableStateOf<Triple<String, String, String>?>(null) } // id, senderName, body
    var goalStage by remember(owner, peerId) { mutableStateOf<Int?>(null) }
    var proposalStage by remember(owner, peerId) { mutableStateOf<Int?>(null) }
    var openedGoal by remember(owner, peerId) { mutableStateOf<String?>(null) }

    LaunchedEffect(owner, peerId, reload) {
        try {
            val loaded = client.listMessages(owner, peerId)
            page = loaded
            if (loaded.available && loaded.lastSeq > loaded.lastReadSeq) {
                if (client.markChatRead(owner, peerId, loaded.lastSeq)) onInboxChanged()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: SocialError) {
            onNotice(error.message ?: context.getString(R.string.social_open_error))
        } catch (_: Exception) {
            onNotice(context.getString(R.string.social_open_error))
        }
    }

    val messages = page?.items.orEmpty()
    LaunchedEffect(owner, peerId, page?.available, reload) {
        goalStage = null
        if (page?.available == true) {
            try {
                goalStage = client.chatGoal(owner, peerId)?.optInt("stage")?.takeIf { it > 0 }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Older deployments still support ordinary chat.
            }
        }
    }
    if (page?.available == true && (proposalStage != null || openedGoal != null)) {
        SocialSharedGoalDialog(client, owner, peerId, openedGoal, proposalStage, busy, run,
            onDismiss = {
                reload++
                proposalStage = null
                openedGoal = null
            },
            onSent = { proposalStage = null; reload++ }
        )
    }
    val messageScroll = key(owner, peerId) { rememberLazyListState() }
    val newestId = messages.lastOrNull()?.optString("id")
    LaunchedEffect(owner, peerId, newestId) {
        if (newestId != null) messageScroll.scrollToItem(0)
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SocialAvatar(peerAvatar, peerName, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(peerName, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (peerAlias != null) Text("@$peerAlias", color = Lavender, fontSize = 12.sp)
                }
                val muted = page?.muted == true
                TextButton(
                    enabled = !busy && page?.available == true,
                    onClick = {
                        run {
                            if (client.setChatMuted(owner, peerId, !muted)) reload++
                        }
                    }
                ) {
                    Text(stringResource(if (muted) R.string.social_chats_unmute else R.string.social_chats_mute), color = Muted, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = Muted.copy(alpha = .18f))
        }

        val current = page
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = messageScroll,
            reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                current == null -> item { SheetCard { LinearProgressIndicator(Modifier.fillMaxWidth()) } }
                !current.available -> item {
                    SheetCard { Text(stringResource(R.string.social_chats_unavailable), color = Muted) }
                }
            }

            items(messages.asReversed(), key = { it.getString("id") }) { msg ->
                val msgId = msg.getString("id")
                val senderId = msg.getString("sender_id")
                val isMine = senderId == owner
                val msgState = msg.optString("state", "active")
                val kind = msg.optString("kind", "text")
                val body = msg.optString("body")
                val replyTo = msg.optJSONObject("reply_to")
                val refPost = msg.optJSONObject("ref_post")
                val refUnavailable = msg.optBoolean("ref_unavailable")
                val goalReference = kind == "goal_card" && msgState == "active"
                val time = remember(msg.optString("created_at"), context) {
                    runCatching {
                        val zdt = Instant.parse(msg.getString("created_at")).atZone(ZoneId.systemDefault())
                        localizedTime(context, zdt.toLocalTime())
                    }.getOrDefault("")
                }

                val bubbleShape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isMine) 18.dp else 5.dp,
                    bottomEnd = if (isMine) 5.dp else 18.dp
                )
                var actionsOpen by remember(msgId) { mutableStateOf(false) }
                val hasActions = msgState == "active" && (kind != "goal_card" || !isMine)
                val actionsLabel = stringResource(R.string.social_chat_message_actions)
                val bubbleBg = if (isMine) Color(0xFF2B2640) else SurfaceLow
                val bubbleBorder = when {
                    goalReference -> Lavender.copy(alpha = 0.24f)
                    isMine -> Lavender.copy(alpha = 0.16f)
                    else -> Hairline
                }

                Row(
                    Modifier.fillMaxWidth().padding(
                        start = if (isMine) 44.dp else 0.dp,
                        end = if (isMine) 0.dp else 44.dp
                    ),
                    horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start
                ) {
                    Box {
                        @OptIn(ExperimentalFoundationApi::class)
                        Column(
                            Modifier
                                .widthIn(max = 290.dp)
                                .then(if (goalReference) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max))
                                .clip(bubbleShape)
                                .background(bubbleBg)
                                .border(0.75.dp, bubbleBorder, bubbleShape)
                                .then(
                                    if (hasActions && !busy) {
                                        Modifier.combinedClickable(
                                            onClick = {
                                                if (goalReference) openedGoal = msgId
                                                else if (kind == "post_ref" && refPost != null) onOpenSharedPost(msgId)
                                            },
                                            onLongClick = { actionsOpen = true },
                                            onLongClickLabel = actionsLabel
                                        )
                                    } else Modifier
                                )
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (replyTo != null) {
                                val qText = if (replyTo.optString("state") == "active") replyTo.optString("body")
                                else stringResource(R.string.social_chats_withdrawn)
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Night.copy(alpha = 0.45f))
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier
                                            .width(2.5.dp)
                                            .height(22.dp)
                                            .clip(DaynuPillShape)
                                            .background(Lavender)
                                    )
                                    Text(qText, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            if (msgState != "active") {
                                Text(stringResource(R.string.social_chats_withdrawn), color = Muted, style = MaterialTheme.typography.bodySmall)
                            } else {
                                if (kind == "goal_card") {
                                    val preview = msg.optJSONObject("goal_preview")
                                    val previewTitle = preview?.optString("title").orEmpty().trim()
                                    val previewDateRaw = preview?.optNullableString("target_date")
                                    val previewDate = remember(previewDateRaw, context) {
                                        previewDateRaw?.let { raw ->
                                            runCatching { localizedDate(context, java.time.LocalDate.parse(raw)) }.getOrNull()
                                        }
                                    }
                                    val previewStatusRes = when (preview?.optString("status")) {
                                        "pending" -> R.string.shared_goal_pending
                                        "scheduled" -> R.string.shared_goal_scheduled
                                        "active" -> R.string.shared_goal_active
                                        "completed" -> R.string.shared_goal_completed
                                        "rejected" -> R.string.shared_goal_rejected
                                        "cancelled" -> R.string.shared_goal_cancelled
                                        "abandoned" -> R.string.shared_goal_abandoned
                                        "expired" -> R.string.shared_goal_expired
                                        else -> null
                                    }
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable(enabled = !busy, role = Role.Button) { openedGoal = msgId }
                                            .padding(vertical = 2.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(stringResource(R.string.shared_goal_label).uppercase(), color = Lavender, style = MaterialTheme.typography.labelSmall)
                                        if (previewTitle.isNotEmpty()) {
                                            Text(previewTitle, color = Paper, style = MaterialTheme.typography.titleMedium)
                                        }
                                        if (previewStatusRes != null) {
                                            Text(stringResource(previewStatusRes), color = Gold, style = MaterialTheme.typography.labelMedium)
                                        }
                                        if (preview != null) {
                                            if (previewDate != null) Text(previewDate, color = Muted, style = MaterialTheme.typography.bodySmall)
                                            else if (previewDateRaw == null) {
                                                Text(stringResource(R.string.shared_goal_no_date), color = Muted, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                } else if (kind == "post_ref") {
                                    val openPost = if (refPost != null) {
                                        Modifier.clickable(enabled = !busy, role = Role.Button) { onOpenSharedPost(msgId) }
                                    } else Modifier
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Night.copy(alpha = 0.45f))
                                            .border(0.75.dp, Gold.copy(alpha = 0.24f), RoundedCornerShape(12.dp))
                                            .then(openPost)
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        if (refPost != null) {
                                            Text(stringResource(R.string.social_chats_shared_post), color = Gold, style = MaterialTheme.typography.labelSmall)
                                            Text(refPost.optString("display_name"), color = Lavender, style = MaterialTheme.typography.labelMedium)
                                            Text(refPost.optString("body"), color = Paper, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        } else if (refUnavailable) {
                                            Text(stringResource(R.string.social_chats_shared_unavailable), color = Muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                                if (kind != "goal_card" && body.isNotBlank()) {
                                    Text(body, color = Paper, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp))
                                }
                            }

                            if (time.isNotEmpty()) {
                                Text(
                                    time,
                                    color = Muted.copy(alpha = 0.72f),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.5.sp,
                                        fontFeatureSettings = TabularFeatures
                                    ),
                                    modifier = Modifier.align(Alignment.End)
                                )
                            }
                        }

                        if (hasActions) {
                            DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                                if (kind != "goal_card") DropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_chats_quote)) },
                                    onClick = {
                                        actionsOpen = false
                                        val sender = if (isMine) context.getString(R.string.social_chat_you) else peerName
                                        val snippet = body.ifBlank { context.getString(R.string.social_chats_shared_post) }
                                        quoteTarget = Triple(msgId, sender, snippet)
                                    }
                                )
                                if (kind != "goal_card" && body.isNotBlank()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_chats_copy)) },
                                        onClick = {
                                            actionsOpen = false
                                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                                            clipboard?.setPrimaryClip(ClipData.newPlainText("Daynu", body))
                                            onNotice(context.getString(R.string.social_chats_copied))
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (isMine) R.string.social_withdraw else R.string.social_connect_report)) },
                                    onClick = {
                                        actionsOpen = false
                                        if (isMine) {
                                            run { if (client.withdrawMessage(owner, msgId)) reload++ }
                                        } else {
                                            onReportMessage(msgId)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (current?.available == true && current.more && messages.isNotEmpty()) {
                item(key = "load-older") {
                    val oldestSeq = messages.first().getLong("seq")
                    OutlinedButton(
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            run {
                                val older = client.listMessages(owner, peerId, beforeSeq = oldestSeq)
                                page = if (older.available) {
                                    current.copy(items = older.items + messages, more = older.more)
                                } else older
                            }
                        }
                    ) { Text(stringResource(R.string.social_chats_load_older)) }
                }
            }
        }

        if (current?.available == true) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HorizontalDivider(color = Muted.copy(alpha = .18f))
                if (goalStage != null) TextButton(enabled = !busy, onClick = { proposalStage = goalStage },
                    modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.shared_goal_propose), color = if (busy) Muted else Lavender)
                }
                quoteTarget?.let { (_, who, snippet) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.social_chats_quoting, who), color = Lavender, fontSize = 12.sp)
                            Text(snippet, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { quoteTarget = null }) { Text(stringResource(R.string.common_cancel), color = Muted) }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(1000) },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        maxLines = 4,
                        shape = RoundedCornerShape(18.dp),
                        placeholder = { Text(stringResource(R.string.social_chats_message_placeholder)) }
                    )
                    DaynuPrimaryButton(
                        enabled = !busy && draft.trim().isNotEmpty(),
                        onClick = {
                            val text = draft.trim()
                            val idempotencyId = draftId
                            val replyId = quoteTarget?.first
                            run {
                                val res = client.sendMessage(owner, idempotencyId, peerId, text, replyToId = replyId)
                                if (res.optString("status") == "sent") {
                                    draft = ""
                                    quoteTarget = null
                                    draftId = UUID.randomUUID().toString()
                                    reload++
                                } else {
                                    onNotice(outcome(context, res.optString("status")))
                                }
                            }
                        }
                    ) { Text(stringResource(R.string.social_comments_send)) }
                }
            }
        }
    }
}

@Composable
internal fun SharePostToChatDialog(
    friends: List<JSONObject>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSelectFriend: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.social_chats_share_pick)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (friends.isEmpty()) {
                    Text(stringResource(R.string.social_chats_no_friends), color = Muted)
                } else {
                    friends.forEach { friend ->
                        val peerId = friend.getString("user_id")
                        val name = friend.optString("display_name")
                        val alias = friend.optString("alias")
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !busy, role = Role.Button) { onSelectFriend(peerId) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SocialAvatar(friend.optNullableString("avatar"), name, 34.dp)
                            Column {
                                Text(name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text("@$alias", color = Lavender, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}
