package app.daynu.social

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.*
import app.daynu.R
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal data class CommentsPage(
    val available: Boolean,
    val commentsEnabled: Boolean,
    val items: List<JSONObject>,
    val more: Boolean
)

internal suspend fun SocialClient.listComments(
    owner: String,
    postId: String,
    afterAt: String? = null,
    afterId: String? = null,
    rootId: String? = null
): CommentsPage {
    val result = if (rootId == null) {
        rpc(owner, "list_comments", json("p_post" to postId, "p_after_at" to afterAt, "p_after_id" to afterId))
    } else {
        rpc(owner, "comment_thread", json("p_post" to postId, "p_root" to rootId))
    } as JSONObject
    return CommentsPage(
        available = result.optBoolean("available"),
        commentsEnabled = result.optBoolean("comments_enabled"),
        items = result.opt("items").objects(),
        more = result.optBoolean("more")
    )
}

internal suspend fun SocialClient.addComment(
    owner: String,
    id: String,
    postId: String,
    parentId: String?,
    body: String
): JSONObject = rpc(
    owner,
    "add_comment",
    json("p_id" to id, "p_post" to postId, "p_parent" to parentId, "p_body" to body)
) as JSONObject

internal suspend fun SocialClient.editComment(
    owner: String,
    id: String,
    expectedRevision: Int,
    body: String
): String = (rpc(
    owner,
    "edit_comment",
    json("p_id" to id, "p_expected_revision" to expectedRevision, "p_body" to body)
) as? String) ?: "unavailable"

internal suspend fun SocialClient.removeComment(owner: String, id: String): Boolean =
    (rpc(owner, "remove_comment", json("p_id" to id)) as? Boolean) == true

internal suspend fun SocialClient.setPostCommentsEnabled(owner: String, postId: String, enabled: Boolean): Boolean =
    (rpc(owner, "set_post_comments_enabled", json("p_post" to postId, "p_enabled" to enabled)) as? Boolean) == true

internal suspend fun SocialClient.reportComment(owner: String, commentId: String, reason: String): Boolean =
    (rpc(owner, "report_comment", json("p_comment" to commentId, "p_reason" to reason)) as? Boolean) == true

@Composable
internal fun SocialCommentsPanel(
    client: SocialClient,
    owner: String,
    post: JSONObject,
    busy: Boolean,
    run: SocialAction,
    onNotice: (String) -> Unit,
    onReportComment: (String) -> Unit,
    focusRootId: String? = null,
    focusCommentId: String? = null,
    postHeader: @Composable ((() -> Unit)?) -> Unit
) {
    val context = LocalContext.current
    val postId = post.getString("id")
    val postAuthorId = post.getString("author_id")
    val isPostAuthor = postAuthorId == owner

    var reload by remember(owner, postId) { mutableIntStateOf(0) }
    var page by remember(owner, postId) { mutableStateOf<CommentsPage?>(null) }
    var loadError by remember(owner, postId) { mutableStateOf(false) }
    val likeOverrides = remember(owner, postId) { mutableStateMapOf<String, Boolean>() }

    var draft by remember(owner, postId) { mutableStateOf("") }
    var draftId by remember(owner, postId) { mutableStateOf(UUID.randomUUID().toString()) }
    var replyTarget by remember(owner, postId) { mutableStateOf<Pair<String, String>?>(null) } // id to display_name
    var editTarget by remember(owner, postId) { mutableStateOf<Triple<String, Int, String>?>(null) } // id, rev, body

    LaunchedEffect(owner, postId, reload) {
        loadError = false
        try {
            page = client.listComments(owner, postId, rootId = focusRootId)
            likeOverrides.clear()
        } catch (error: CancellationException) {
            throw error
        } catch (error: SocialError) {
            loadError = true
            onNotice(error.message ?: context.getString(R.string.social_open_error))
        } catch (_: Exception) {
            loadError = true
        }
    }

    val toggleLike: (JSONObject) -> Unit = { item ->
        val id = item.getString("id")
        val enabled = !(likeOverrides[id] ?: item.optJSONObject("likes")?.optBoolean("mine") ?: false)
        run {
            val changed = client.rpc(
                owner, "set_comment_like", json("p_comment" to id, "p_enabled" to enabled)
            )
            if (changed == true) likeOverrides[id] = enabled
            else onNotice(context.getString(R.string.social_comments_unavailable))
        }
    }

    val composerFocus = remember { FocusRequester() }
    val current = page
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (current?.available == true && !loadError) {
            postHeader(if (current.commentsEnabled) ({ composerFocus.requestFocus() }) else null)
        }
        if (isPostAuthor && current?.available == true && !loadError) {
            SheetCard {
                val enabled = current.commentsEnabled
                TextButton(
                    enabled = !busy,
                    onClick = {
                        run {
                            if (client.setPostCommentsEnabled(owner, postId, !enabled)) {
                                reload++
                            }
                        }
                    }
                ) {
                    Text(
                        stringResource(if (enabled) R.string.social_comments_turn_off else R.string.social_comments_turn_on),
                        color = Lavender
                    )
                }
            }
        }

        when {
            current == null && !loadError -> SheetCard {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            loadError && current == null -> SheetCard {
                Text(stringResource(R.string.social_open_error), color = Muted)
            }
            current != null && !current.available -> SheetCard {
                Text(stringResource(R.string.social_comments_unavailable), color = Muted)
            }
            current != null -> {
                if (current.items.isEmpty()) {
                    Text(
                        stringResource(
                            if (current.commentsEnabled) R.string.social_comments_empty
                            else R.string.social_comments_disabled
                        ),
                        color = Muted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                } else {
                    current.items.forEach { root ->
                        val rootId = root.getString("id")
                        val rootAuthorId = root.getString("author_id")
                        val rootState = root.optString("state", "active")
                        val rootName = root.optNullableString("display_name") ?: ""
                        val replies = (root.opt("replies") as? JSONArray).objects()

                        SheetCard {
                            CommentItemContent(
                                item = root,
                                owner = owner,
                                isPostAuthor = isPostAuthor,
                                canReply = current.commentsEnabled && rootState == "active",
                                busy = busy,
                                highlighted = rootId == focusCommentId,
                                likeOverride = likeOverrides[rootId],
                                onLike = { toggleLike(root) },
                                onReply = {
                                    editTarget = null
                                    replyTarget = rootId to rootName
                                    draftId = UUID.randomUUID().toString()
                                },
                                onEdit = {
                                    replyTarget = null
                                    editTarget = Triple(rootId, root.optInt("revision"), root.optString("body"))
                                    draft = root.optString("body")
                                },
                                onRemove = {
                                    run {
                                        if (client.removeComment(owner, rootId)) reload++
                                    }
                                },
                                onReport = if (rootAuthorId != owner && rootState == "active") ({
                                    onReportComment(rootId)
                                }) else null
                            )

                            if (replies.isNotEmpty()) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 18.dp, top = 6.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF1B1B26))
                                        .border(1.dp, Lavender.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    replies.forEach { rep ->
                                        val repId = rep.getString("id")
                                        val repAuthorId = rep.getString("author_id")
                                        CommentItemContent(
                                            item = rep,
                                            owner = owner,
                                            isPostAuthor = isPostAuthor,
                                            canReply = false,
                                            busy = busy,
                                            highlighted = repId == focusCommentId,
                                            likeOverride = likeOverrides[repId],
                                            onLike = { toggleLike(rep) },
                                            onReply = {},
                                            onEdit = {
                                                replyTarget = null
                                                editTarget = Triple(repId, rep.optInt("revision"), rep.optString("body"))
                                                draft = rep.optString("body")
                                            },
                                            onRemove = {
                                                run {
                                                    if (client.removeComment(owner, repId)) reload++
                                                }
                                            },
                                            onReport = if (repAuthorId != owner) ({ onReportComment(repId) }) else null
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (current.more) {
                        val last = current.items.last()
                        OutlinedButton(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                run {
                                    val next = client.listComments(owner, postId, last.getString("created_at"), last.getString("id"))
                                    page = current.copy(
                                        available = next.available,
                                        commentsEnabled = next.commentsEnabled,
                                        items = current.items + next.items,
                                        more = next.more
                                    )
                                }
                            }
                        ) { Text(stringResource(R.string.social_comments_more)) }
                    }
                }

                // Composer
                if (!current.commentsEnabled && editTarget == null) {
                    Text(stringResource(R.string.social_comments_disabled), color = Muted, fontSize = 13.sp)
                } else {
                    SheetCard {
                        replyTarget?.let { (_, name) ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.social_comments_replying_to, name), color = Lavender, fontSize = 12.sp)
                                TextButton(onClick = { replyTarget = null }) { Text(stringResource(R.string.common_cancel), color = Muted) }
                            }
                        }
                        editTarget?.let {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.social_comments_editing), color = Gold, fontSize = 12.sp)
                                TextButton(onClick = { editTarget = null; draft = "" }) { Text(stringResource(R.string.common_cancel), color = Muted) }
                            }
                        }
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it.take(500) },
                            modifier = Modifier.fillMaxWidth().focusRequester(composerFocus),
                            enabled = !busy,
                            maxLines = 4,
                            placeholder = {
                                Text(
                                    stringResource(
                                        if (replyTarget != null) R.string.social_comments_reply_placeholder
                                        else R.string.social_comments_placeholder
                                    )
                                )
                            }
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            DaynuPrimaryButton(
                                enabled = !busy && draft.trim().isNotEmpty(),
                                onClick = {
                                    val text = draft.trim()
                                    val editing = editTarget
                                    val parent = replyTarget?.first
                                    val idempotencyId = draftId
                                    run {
                                        if (editing != null) {
                                            val res = client.editComment(owner, editing.first, editing.second, text)
                                            if (res == "updated") {
                                                editTarget = null
                                                draft = ""
                                                reload++
                                            } else {
                                                onNotice(outcome(context, res))
                                            }
                                        } else {
                                            val res = client.addComment(owner, idempotencyId, postId, parent, text)
                                            if (res.optString("status") == "created") {
                                                draft = ""
                                                replyTarget = null
                                                draftId = UUID.randomUUID().toString()
                                                reload++
                                            } else {
                                                onNotice(outcome(context, res.optString("status")))
                                            }
                                        }
                                    }
                                }
                            ) {
                                Text(stringResource(if (editTarget != null) R.string.social_comments_save else R.string.social_comments_send))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentItemContent(
    item: JSONObject,
    owner: String,
    isPostAuthor: Boolean,
    canReply: Boolean,
    busy: Boolean,
    highlighted: Boolean,
    likeOverride: Boolean?,
    onLike: () -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onReport: (() -> Unit)?
) {
    val context = LocalContext.current
    val state = item.optString("state", "active")
    val authorId = item.getString("author_id")
    val isMine = authorId == owner
    val name = item.optNullableString("display_name") ?: ""
    val alias = item.optNullableString("alias") ?: ""
    val avatar = item.optNullableString("avatar")
    val created = remember(item.optString("created_at"), context) {
        runCatching {
            localizedInstant(context, Instant.parse(item.getString("created_at")).toEpochMilli(), ZoneId.systemDefault())
        }.getOrDefault("")
    }

    if (state != "active") {
        Text(
            stringResource(
                if (state == "removed_by_post_author") R.string.social_comments_removed_by_author
                else R.string.social_comments_withdrawn
            ),
            color = Muted,
            fontSize = 13.sp
        )
        return
    }

    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(highlighted) {
        if (highlighted) {
            withFrameNanos { }
            bringIntoView.bringIntoView()
        }
    }
    val emphasis = if (highlighted) {
        Modifier.bringIntoViewRequester(bringIntoView)
            .background(Lavender.copy(alpha = 0.12f), RoundedCornerShape(10.dp)).padding(8.dp)
    } else Modifier
    Column(modifier = emphasis, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SocialAvatar(avatar, name, 30.dp)
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (alias.isNotBlank()) Text("@$alias", color = Lavender, fontSize = 12.sp, maxLines = 1)
                }
                val edited = item.optInt("revision") > 0
                val meta = if (edited && created.isNotEmpty()) "$created · ${stringResource(R.string.social_comments_edited)}" else created
                if (meta.isNotEmpty()) Text(meta, color = Muted, fontSize = 11.sp)
            }
        }
        Text(item.optString("body"), color = Paper, fontSize = 14.sp, lineHeight = 20.sp)
        item.optJSONObject("likes")?.let { likes ->
            val saved = likes.optBoolean("mine")
            val mine = likeOverride ?: saved
            val count = (likes.optInt("count") + mine.compareTo(saved)).coerceAtLeast(0)
            if (isMine) {
                if (count > 0) Text(stringResource(R.string.social_comments_likes, count), color = Muted, fontSize = 12.sp)
            } else {
                FilterChip(
                    selected = mine,
                    enabled = !busy,
                    onClick = onLike,
                    label = {
                        val label = stringResource(if (mine) R.string.social_comments_liked else R.string.social_comments_like)
                        Text(if (count > 0) "$label · $count" else label)
                    }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (canReply) {
                TextButton(enabled = !busy, onClick = onReply, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text(stringResource(R.string.social_comments_reply), color = Lavender, fontSize = 12.sp)
                }
            }
            if (isMine) {
                TextButton(enabled = !busy, onClick = onEdit, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text(stringResource(R.string.social_connect_edit), color = Muted, fontSize = 12.sp)
                }
            }
            if (isMine || isPostAuthor) {
                TextButton(enabled = !busy, onClick = onRemove, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text(stringResource(R.string.social_withdraw), color = Muted, fontSize = 12.sp)
                }
            }
            if (onReport != null) {
                TextButton(enabled = !busy, onClick = onReport, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text(stringResource(R.string.social_connect_report), color = Muted, fontSize = 12.sp)
                }
            }
        }
    }
}
