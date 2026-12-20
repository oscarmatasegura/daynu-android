package app.daynu.social

import androidx.compose.ui.res.stringResource
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.*
import app.daynu.R
import app.daynu.data.Photo
import app.daynu.data.photoFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

internal data class SocialGoal(
    val title: String,
    val kind: String,
    val photos: List<Photo>,
    val localKey: String? = null
)

private suspend fun prepareJpeg(context: Context, photo: Photo) = withContext(Dispatchers.IO) {
    val file = photoFile(context, photo.id)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    require(longest > 0) { context.getString(R.string.publication_photo_read) }
    var sample = 1
    while (longest / sample > 2880) sample *= 2
    val original = requireNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })) {
        context.getString(R.string.publication_photo_read)
    }
    val factor = (1440f / maxOf(original.width, original.height)).coerceAtMost(1f)
    val resized = Bitmap.createScaledBitmap(
        original,
        (original.width * factor).roundToInt().coerceAtLeast(1),
        (original.height * factor).roundToInt().coerceAtLeast(1),
        true
    )
    try {
        val buffer = ByteArrayOutputStream()
        for (quality in listOf(85, 72, 58, 44)) {
            buffer.reset()
            check(resized.compress(Bitmap.CompressFormat.JPEG, quality, buffer))
            if (buffer.size() <= SOCIAL_LIMIT) return@withContext buffer.toByteArray()
        }
        error(context.getString(R.string.publication_photo_large))
    } finally {
        if (resized !== original) resized.recycle()
        original.recycle()
    }
}

@Composable
internal fun PublishGoalScreen(
    goal: SocialGoal,
    client: SocialClient,
    localAvatar: String?,
    close: () -> Unit,
    published: (String) -> Unit,
    shared: () -> Unit,
    openSocial: () -> Unit
) {
    val context = LocalContext.current
    val session by client.session.collectAsState()
    val owner = session?.id
    val scope = rememberCoroutineScope()
    var status by remember(owner) { mutableStateOf<JSONObject?>(null) }
    var profile by remember(owner) { mutableStateOf<JSONObject?>(null) }
    var loading by remember(owner) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(owner) {
        loading = true
        notice = null
        try {
            val s = client.rpc(owner, "social_status") as JSONObject
            status = s
            profile = if (owner != null && s.optBoolean("enabled") && s.optBoolean("eligible") && s.optBoolean("has_profile")) {
                client.rpc(owner, "get_profile", json("p_user" to owner)) as? JSONObject
            } else null
        } catch (error: CancellationException) {
            throw error
        } catch (error: SocialError) {
            notice = error.message
        } catch (_: Exception) {
            notice = context.getString(R.string.publication_network)
        } finally {
            loading = false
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
                    notice = context.getString(R.string.publication_failed)
                } finally {
                    busy = false
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.story_back)) }
            Brand()
        }
        if (busy || loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it, color = Lavender) }

        val activeProfile = profile
        when {
            loading -> Text(stringResource(R.string.social_preparing_post), color = Muted)
            owner == null || status?.optBoolean("enabled") != true || status?.optBoolean("eligible") != true || activeProfile == null -> {
                SheetCard {
                    SectionTitle(stringResource(R.string.social_connect))
                    Text(
                        when {
                            status?.optBoolean("enabled") == false -> stringResource(R.string.social_disabled)
                            owner == null -> stringResource(R.string.publication_sign_in)
                            status?.optBoolean("eligible") == false -> stringResource(R.string.publication_pilot)
                            else -> stringResource(R.string.publication_profile_required)
                        },
                        color = Muted
                    )
                    DaynuPrimaryButton(onClick = openSocial, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.social_go), fontWeight = FontWeight.Bold) }
                }
            }
            else -> {
                PublishGoal(
                    goal = goal,
                    profile = activeProfile,
                    fallbackAvatar = localAvatar,
                    client = client,
                    owner = owner,
                    busy = busy,
                    run = run,
                    close = close,
                    published = published,
                    shared = shared
                )
            }
        }
    }
}

@Composable
internal fun PublishGoal(
    goal: SocialGoal,
    profile: JSONObject,
    fallbackAvatar: String?,
    client: SocialClient,
    owner: String,
    busy: Boolean,
    run: SocialAction,
    close: () -> Unit,
    published: (String) -> Unit,
    shared: () -> Unit
) {
    val context = LocalContext.current
    val post = rememberSaveable(owner) { UUID.randomUUID().toString() }
    var body by rememberSaveable(owner) { mutableStateOf(goal.title.take(280)) }
    var photoIndex by rememberSaveable(owner) { mutableIntStateOf(if (goal.photos.size == 1) 0 else -1) }
    var attempted by rememberSaveable(owner) { mutableStateOf(false) }
    var directPeer by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var directPostId by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var recipients by remember(owner) { mutableStateOf<List<JSONObject>?>(null) }
    val photo = goal.photos.getOrNull(photoIndex)
    val authorName = profile.optString("display_name").ifBlank { profile.optString("alias") }
    val authorAlias = profile.optString("alias")
    val authorAvatar = profile.optNullableString("avatar") ?: fallbackAvatar

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle(stringResource(R.string.social_publish_title))
        Text(
            stringResource(R.string.publication_copy_only),
            color = Muted,
            fontSize = 14.sp
        )

        // Live preview card matching the editorial SocialPostCard look
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Panel)
                .border(1.dp, Lavender.copy(alpha = 0.25f), RoundedCornerShape(22.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.social_preview), color = Lavender, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SocialAvatar(authorAvatar, authorName, 38.dp)
                Column {
                    Text(authorName, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.publication_preview_byline, authorAlias), color = Muted, fontSize = 12.sp)
                }
            }
            GoalKindPill(goal.kind)
            Text(
                body.ifBlank { stringResource(R.string.publication_text_hint) },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (body.isBlank()) Muted else Paper
            )
            photo?.let {
                StoryImage(
                    it,
                    Modifier.fillMaxWidth().aspectRatio(1.35f),
                    stringResource(R.string.publication_photo_label)
                )
            }
        }

        OutlinedTextField(
            value = body,
            onValueChange = { body = it.take(280); directPostId = null },
            label = { Text(stringResource(R.string.social_post_text)) },
            supportingText = { Text("${body.length}/280") },
            enabled = !attempted && !busy,
            modifier = Modifier.fillMaxWidth(),
            maxLines = 4
        )

        if (goal.photos.isNotEmpty()) {
            Text(stringResource(R.string.social_optional_photo), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "no-photo") {
                    val selected = photoIndex == -1
                    val shape = RoundedCornerShape(14.dp)
                    Box(
                        Modifier
                            .size(76.dp)
                            .clip(shape)
                            .background(Panel)
                            .border(2.dp, if (selected) Gold else Paper.copy(alpha = 0.08f), shape)
                            .clickable(enabled = !attempted && !busy, role = Role.RadioButton) { photoIndex = -1; directPostId = null },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            stringResource(R.string.publication_no_photo),
                            color = if (selected) Gold else Muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 15.sp
                        )
                    }
                }
                itemsIndexed(goal.photos, key = { _, item -> item.id }) { index, item ->
                    val selected = photoIndex == index
                    val shape = RoundedCornerShape(14.dp)
                    Box(
                        Modifier
                            .size(76.dp)
                            .clip(shape)
                            .border(2.dp, if (selected) Gold else Color.Transparent, shape)
                            .clickable(enabled = !attempted && !busy, role = Role.RadioButton) { photoIndex = index; directPostId = null }
                    ) {
                        StoryImage(item, Modifier.fillMaxSize(), stringResource(R.string.publication_choose_photo, index + 1))
                    }
                }
            }
        }

        SheetCard {
            Text(stringResource(R.string.social_accepted_only), fontWeight = FontWeight.SemiBold, color = Gold)
            Text(stringResource(R.string.social_direct_share_hint), color = Muted, fontSize = 13.sp)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DaynuPrimaryButton(
                enabled = !busy && body.isNotBlank(),
                modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                onClick = {
                    val existing = PublishedAchievementsStore(context).postId(owner, goal.localKey)
                    if (existing != null) {
                        published(existing)
                        return@DaynuPrimaryButton
                    }
                    attempted = true
                    run {
                        val jpeg = photo?.let { prepareJpeg(context, it) }
                        val status = client.rpc(
                            owner, "prepare_post",
                            json(
                                "p_id" to post,
                                "p_body" to body.trim(),
                                "p_goal_kind" to goal.kind,
                                "p_audience" to "friends",
                                "p_photo" to (jpeg != null)
                            )
                        )
                        if (status != "published") {
                            if (status != "draft") throw SocialError(0, outcome(context, status))
                            jpeg?.let { client.upload(owner, post, it) }
                            val result = client.rpc(owner, "publish_post", json("p_id" to post))
                            if (result != "published") throw SocialError(0, outcome(context, result))
                        }
                        published(post)
                    }
                }
            ) {
                Text(if (attempted) stringResource(R.string.publication_retry) else stringResource(R.string.publication_submit), fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                enabled = !busy && !attempted && body.isNotBlank(),
                modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                onClick = {
                    run {
                        recipients = client.rpc(owner, "list_friends").objects()
                            .filter { it.optString("status") == "accepted" }
                    }
                }
            ) { Text(stringResource(R.string.social_direct_share)) }
        }
        TextButton(enabled = !busy, onClick = close, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.common_cancel), color = Muted) }
    }

    recipients?.let { friends ->
        SharePostToChatDialog(
            friends = friends,
            busy = busy,
            onDismiss = { recipients = null },
            onSelectFriend = { peer ->
                recipients = null
                val id = directPostId.takeIf { directPeer == peer } ?: UUID.randomUUID().toString()
                directPeer = peer
                directPostId = id
                run {
                    val jpeg = photo?.let { prepareJpeg(context, it) }
                    val state = client.rpc(
                        owner, "prepare_direct_post",
                        json(
                            "p_id" to id, "p_peer" to peer, "p_body" to body.trim(),
                            "p_goal_kind" to goal.kind, "p_photo" to (jpeg != null)
                        )
                    )
                    if (state == "draft") jpeg?.let { client.upload(owner, id, it) }
                    else if (state != "published") throw SocialError(0, outcome(context, state))
                    val sent = client.rpc(owner, "send_direct_post", json("p_id" to id))
                    if (sent != "sent") throw SocialError(0, outcome(context, sent))
                    shared()
                }
            }
        )
    }

}
