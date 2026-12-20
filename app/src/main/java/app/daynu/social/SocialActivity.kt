package app.daynu.social

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.daynu.Gold
import app.daynu.Lavender
import app.daynu.Muted
import app.daynu.R
import app.daynu.SheetCard
import app.daynu.localizedInstant
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class ActivityPage(val entries: List<JSONObject>, val unread: Int, val more: Boolean)

internal data class SocialUnread(val activity: Int, val messages: Int, val unmutedMessages: Int) {
    val hasUnread: Boolean get() = activity > 0 || messages > 0
}

internal suspend fun SocialClient.fetchSocialUnread(owner: String): SocialUnread = coroutineScope {
    val activityUnread = async { activity(owner, summary = true).unread }
    val chats = listChats(owner)
    SocialUnread(
        activity = activityUnread.await(),
        messages = chats.sumOf { it.optInt("unread_count") },
        unmutedMessages = chats.filterNot { it.optBoolean("muted") }.sumOf { it.optInt("unread_count") }
    )
}

internal suspend fun SocialClient.activity(owner: String, summary: Boolean = false, before: JSONObject? = null): ActivityPage {
    val value = rpc(owner, "activity_inbox", json(
        "p_summary" to summary,
        "p_before_at" to before?.getString("created_at"),
        "p_before_id" to before?.getString("id")
    )) as JSONObject
    return ActivityPage(value.opt("items").objects(), value.getInt("unread"), value.getBoolean("more"))
}

@Composable
internal fun ActivityRow(entry: JSONObject, busy: Boolean, open: () -> Unit, mark: () -> Unit) {
    val name = entry.getString("display_name")
    val instant = entry.getString("created_at")
    val context = LocalContext.current
    val date = remember(instant, context) {
        runCatching {
            localizedInstant(context, Instant.parse(instant).toEpochMilli(), ZoneId.systemDefault())
        }.getOrDefault("")
    }
    val unread = entry.getBoolean("unread")
    val label = when (entry.getString("kind")) {
        "friend_request" -> R.string.social_activity_request
        "friend_accepted" -> R.string.social_activity_accepted
        "cheer" -> R.string.social_activity_cheer
        "comment" -> R.string.social_activity_comment
        "comment_reply" -> R.string.social_activity_comment_reply
        "shared_goal_update" -> R.string.social_activity_shared_goal_update
        "shared_goal_completed" -> R.string.social_activity_shared_goal_completed
        else -> return
    }
    val postTitle = entry.optNullableString("post_title")?.trim().orEmpty()
    SheetCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SocialAvatar(entry.optNullableString("avatar"), name, 40.dp)
            TextButton(onClick = open, enabled = !busy, modifier = Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth()) {
                    Text(stringResource(label, name), fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal)
                    if (postTitle.isNotEmpty()) {
                        Text(
                            text = postTitle,
                            color = Gold,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        if (date.isNotEmpty()) Text(date, color = Muted)
        if (unread) {
            Text(stringResource(R.string.social_activity_unread), color = Lavender)
            TextButton(onClick = mark, enabled = !busy) { Text(stringResource(R.string.social_activity_mark_read)) }
        }
    }
}
