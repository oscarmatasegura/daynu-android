package app.daynu.social

import androidx.compose.ui.res.stringResource
import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.*
import app.daynu.R
import app.daynu.data.AvatarStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class SocialSummary(
    val enabled: Boolean = false,
    val invitedOnly: Boolean = true,
    val eligible: Boolean = false,
    val hasProfile: Boolean = false,
    val profile: JSONObject? = null,
    val acceptedFriends: Int = 0,
    val pendingIncoming: Int = 0,
    val loaded: Boolean = false
)

internal fun JSONObject.optNullableString(key: String): String? =
    takeUnless { it.isNull(key) }?.optString(key)?.takeIf { it.isNotBlank() }

internal fun relativePublishedTime(context: android.content.Context, iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return try {
        val instant = Instant.parse(iso)
        val seconds = Duration.between(instant, Instant.now()).seconds.coerceAtLeast(0)
        when {
            seconds < 60 -> context.getString(R.string.relative_now)
            seconds < 3600 -> context.getString(R.string.relative_minutes, seconds / 60)
            seconds < 86_400 -> context.getString(R.string.relative_hours, seconds / 3600)
            seconds < 172_800 -> context.getString(R.string.relative_yesterday)
            else -> localizedDate(context, instant.atZone(ZoneId.systemDefault()).toLocalDate(), java.time.format.FormatStyle.MEDIUM)
        }
    } catch (_: Exception) {
        ""
    }
}

@Composable
internal fun SocialTabIcon(tint: Color, hasBadge: Boolean = false) {
    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(24.dp)) {
            val w = size.width
            // Primary person
            drawCircle(tint, w * .15f, Offset(w * .38f, w * .31f), style = Stroke(1.7.dp.toPx()))
            drawArc(
                tint, 195f, 150f, false,
                Offset(w * .11f, w * .52f), androidx.compose.ui.geometry.Size(w * .54f, w * .48f),
                style = Stroke(1.7.dp.toPx(), cap = StrokeCap.Round)
            )
            // Secondary companion arc
            drawCircle(tint.copy(alpha = 0.85f), w * .115f, Offset(w * .71f, w * .36f), style = Stroke(1.5.dp.toPx()))
            drawArc(
                tint.copy(alpha = 0.85f), 220f, 125f, false,
                Offset(w * .52f, w * .55f), androidx.compose.ui.geometry.Size(w * .38f, w * .38f),
                style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
            )
        }
        if (hasBadge) {
            val unreadLabel = stringResource(R.string.social_alert_tab)
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(11.dp)
                    .semantics { contentDescription = unreadLabel }
                    .clip(CircleShape)
                    .background(Gold)
                    .border(1.5.dp, Panel, CircleShape)
            )
        }
    }
}

@Composable
internal fun HorizonBanner(
    modifier: Modifier = Modifier,
    height: Dp = 88.dp,
    accent: Color = Lavender
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        accent.copy(alpha = 0.22f),
                        Panel
                    )
                )
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(Gold.copy(alpha = 0.14f), h * 0.62f, Offset(w * 0.84f, h * 0.24f))
            drawCircle(Gold.copy(alpha = 0.24f), h * 0.28f, Offset(w * 0.84f, h * 0.24f))
            val curve = Path().apply {
                moveTo(0f, h * 0.78f)
                cubicTo(w * 0.30f, h * 0.50f, w * 0.65f, h * 0.96f, w, h * 0.62f)
            }
            drawPath(curve, accent.copy(alpha = 0.55f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
internal fun SocialAvatar(
    avatar: String?,
    displayName: String,
    size: Dp,
    modifier: Modifier = Modifier,
    ringColor: Color? = null
) {
    val ringModifier = if (ringColor != null) {
        modifier
            .size(size + 6.dp)
            .clip(CircleShape)
            .border(2.dp, ringColor, CircleShape)
            .padding(3.dp)
    } else {
        modifier.size(size)
    }
    Box(
        ringModifier
            .clip(CircleShape)
            .background(Color(0xFF312C40)),
        contentAlignment = Alignment.Center
    ) {
        if (!avatar.isNullOrBlank()) {
            NuAvatar(remember(avatar) { AvatarStyle.decode(avatar) }, Modifier.fillMaxSize(), describe = false)
        } else {
            val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "D"
            Text(
                initial,
                color = Lavender,
                fontWeight = FontWeight.ExtraBold,
                fontSize = (size.value * 0.40f).sp
            )
        }
    }
}

@Composable
internal fun GoalKindPill(kind: String, modifier: Modifier = Modifier) {
    val (symbol, label, tint, bg) = when (kind) {
        "weekly" -> Quad("◎", stringResource(R.string.period_weekly), Lavender, Lavender.copy(alpha = 0.16f))
        "monthly" -> Quad("✦", stringResource(R.string.period_monthly), Paper, Lavender.copy(alpha = 0.24f))
        else -> Quad("☀", stringResource(R.string.goal_daily), Gold, Gold.copy(alpha = 0.14f))
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(symbol, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(label, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
internal fun StatTile(
    value: String,
    label: String,
    symbol: String,
    accent: Color = Gold,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val shape = DaynuCardShape
    Column(
        modifier
            .clip(shape)
            .background(SurfaceLow)
            .border(0.75.dp, Hairline, shape)
            .then(
                if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
            )
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(symbol, color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            if (onClick != null) ChevronRightIcon(tint = Muted, size = 16.dp)
        }
        Text(
            value,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontFamily = NunitoFont,
                fontWeight = FontWeight.ExtraBold,
                fontFeatureSettings = TabularFeatures
            ),
            color = Paper
        )
        Text(label, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2)
    }
}

@Composable
internal fun SegmentedSwitch(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(DaynuRowShape)
            .background(SurfaceLow)
            .border(0.75.dp, Hairline, DaynuRowShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (key, label) ->
            val active = key == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) SurfaceHigh else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(key) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    color = if (active) Gold else Muted,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun CircleStrip(
    friends: List<JSONObject>,
    pendingIncoming: Int,
    onOpenFriend: (String) -> Unit,
    onOpenFriends: () -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        item(key = "add-circle") {
            Column(
                Modifier
                    .width(58.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.social_open_friends), onClick = onOpenFriends),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Panel)
                            .border(1.5.dp, if (pendingIncoming > 0) Gold else Lavender.copy(alpha = 0.55f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("+", color = if (pendingIncoming > 0) Gold else Lavender, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    if (pendingIncoming > 0) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .clip(CircleShape)
                                .background(Gold)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(pendingIncoming.toString(), color = Night, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
                Text(
                    if (pendingIncoming > 0) stringResource(R.string.social_requests) else stringResource(R.string.common_add),
                    fontSize = 11.sp,
                    color = if (pendingIncoming > 0) Gold else Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
        items(friends, key = { it.getString("user_id") }) { friend ->
            val userId = friend.getString("user_id")
            val name = friend.optString("display_name").ifBlank { friend.optString("alias") }
            Column(
                Modifier
                    .width(58.dp)
                    .clickable(role = Role.Button, onClickLabel = name) { onOpenFriend(userId) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SocialAvatar(
                    avatar = friend.optNullableString("avatar"),
                    displayName = name,
                    size = 44.dp,
                    ringColor = Lavender.copy(alpha = 0.65f)
                )
                Text(
                    name,
                    fontSize = 11.sp,
                    color = Paper,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SocialPostCard(
    post: JSONObject,
    client: SocialClient,
    owner: String,
    refresh: Int,
    busy: Boolean,
    onOpenProfile: (() -> Unit)?,
    onSetCheer: (suspend (Boolean) -> Boolean)?,
    onWithdraw: (() -> Unit)?,
    onReport: (() -> Unit)?,
    onOpenComments: (() -> Unit)? = null,
    onShareInChat: (() -> Unit)? = null,
    onOpenPost: (() -> Unit)? = null,
    expanded: Boolean = false
) {
    val id = post.getString("id")
    val authorId = post.getString("author_id")
    val isMine = authorId == owner
    val postOptions = stringResource(R.string.social_post_options)
    val name = post.optString("display_name").ifBlank { post.optString("alias") }
    val alias = post.optString("alias")
    val avatar = post.optNullableString("avatar")
    val languageContext = androidx.compose.ui.platform.LocalContext.current
    val timeText = remember(post.optString("published_at"), languageContext) {
        relativePublishedTime(languageContext, post.optString("published_at"))
    }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var full by remember(id, owner, refresh) { mutableStateOf(false) }
    var menuOpen by remember(id, owner) { mutableStateOf(false) }
    var cheered by remember(id, owner, refresh, post.optBoolean("cheered_by_me")) {
        mutableStateOf(post.optBoolean("cheered_by_me"))
    }
    var cheerBusy by remember(id, owner) { mutableStateOf(false) }
    var showCheers by remember(id, owner, refresh) { mutableStateOf(false) }
    val cheersList = remember(post) {
        (post.opt("cheers") as? JSONArray)?.let { arr ->
            List(arr.length()) { arr.getJSONObject(it) }
        }.orEmpty()
    }

    val shape = RoundedCornerShape(22.dp)
    val openPost = if (onOpenPost != null) {
        Modifier.clickable(
            enabled = !busy,
            role = Role.Button,
            onClickLabel = stringResource(R.string.social_open_post),
            onClick = onOpenPost
        )
    } else Modifier
    val openProfile = if (onOpenProfile != null) {
        Modifier.clickable(
            enabled = !busy,
            role = Role.Button,
            onClickLabel = stringResource(R.string.social_open_author, name),
            onClick = onOpenProfile
        )
    } else Modifier
    Column(
        Modifier
            .fillMaxWidth()
            .clip(DaynuCardShape)
            .background(SurfaceLow)
            .then(openPost)
            .border(0.75.dp, Hairline, DaynuCardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header: Avatar + Name + @alias · time + Overflow menu
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .then(openProfile)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SocialAvatar(avatar = avatar, displayName = name, size = 42.dp)
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (timeText.isNotEmpty()) "@$alias · $timeText" else "@$alias",
                        color = Muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (onWithdraw != null || onReport != null) {
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        enabled = !busy,
                        modifier = Modifier.semantics { contentDescription = postOptions }
                    ) {
                        MoreVertIcon(tint = Muted, size = 20.dp)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (onWithdraw != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.social_post_withdraw)) },
                                onClick = { menuOpen = false; onWithdraw() }
                            )
                        }
                        if (onReport != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.social_post_report)) },
                                onClick = { menuOpen = false; onReport() }
                            )
                        }
                    }
                }
            }
        }

        // Goal kind pill + Achievement text
        GoalKindPill(post.optString("goal_kind"))
        Text(
            post.optString("body"),
            fontSize = if (expanded) 22.sp else 17.sp,
            lineHeight = if (expanded) 30.sp else 23.sp,
            fontWeight = FontWeight.SemiBold,
            color = Paper
        )

        if (post.optBoolean("has_photo")) {
            val image by produceState<Result<ImageBitmap>?>(null, id, owner, refresh, expanded) {
                val bitmap = readSocialImage(client, owner, id, expanded)
                value = if (bitmap != null) Result.success(bitmap) else Result.failure(IllegalStateException())
            }
            val loaded = image?.getOrNull()
            val ratio = if (expanded && loaded != null) {
                (loaded.width.toFloat() / loaded.height).coerceIn(0.65f, 2.25f)
            } else 1.35f
            val openPhoto = if (onOpenPost == null && loaded != null) {
                Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.social_view_full_photo)) {
                    full = true
                }
            } else Modifier
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(ratio)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF1D1D29))
                    .then(openPhoto),
                contentAlignment = Alignment.Center
            ) {
                if (loaded != null) {
                    Image(
                        loaded,
                        stringResource(R.string.social_shared_photo),
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Image(painterResource(app.daynu.R.drawable.sun_start), null, Modifier.size(38.dp))
                        Text(
                            stringResource(if (image == null) R.string.social_loading_photo else R.string.social_photo_unavailable),
                            color = Muted,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Footer: Cheer button for friends OR warm audience + cheers summary for author
        if (!isMine && onSetCheer != null) {
            val cheerBg by animateColorAsState(
                if (cheered) Gold.copy(alpha = 0.18f) else Color(0xFF2D2C3D),
                label = "Fondo celebrar"
            )
            val cheerTint by animateColorAsState(
                if (cheered) Gold else Paper,
                label = "Texto celebrar"
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(50))
                        .background(cheerBg)
                        .border(1.dp, if (cheered) Gold.copy(alpha = 0.55f) else Color.Transparent, RoundedCornerShape(50))
                        .clickable(enabled = !busy && !cheerBusy, role = Role.Button) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val previous = cheered
                            val desired = !previous
                            cheered = desired
                            cheerBusy = true
                            scope.launch {
                                try {
                                    val ok = onSetCheer(desired)
                                    if (!ok) cheered = previous
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    cheered = previous
                                } finally {
                                    cheerBusy = false
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("✦", color = if (cheered) Gold else Lavender, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (cheered) stringResource(R.string.social_cheered) else stringResource(R.string.social_cheer),
                        color = cheerTint,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (onOpenComments != null) {
                    val count = post.optInt("comment_count", 0)
                    TextButton(enabled = !busy, onClick = onOpenComments) {
                        Text(
                            if (count > 0) stringResource(R.string.social_comments_count, count)
                            else stringResource(R.string.social_comments),
                            color = Lavender,
                            fontSize = 13.sp
                        )
                    }
                }
                if (onShareInChat != null) {
                    TextButton(enabled = !busy, onClick = onShareInChat) {
                        Text(stringResource(R.string.social_chats_share_in_chat), color = Muted, fontSize = 12.sp)
                    }
                }
            }
        } else if (isMine) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.social_friends_only), color = Muted, fontSize = 12.sp)
                    if (onOpenComments != null) {
                        val count = post.optInt("comment_count", 0)
                        TextButton(enabled = !busy, onClick = onOpenComments, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                            Text(
                                if (count > 0) stringResource(R.string.social_comments_count, count)
                                else stringResource(R.string.social_comments),
                                color = Lavender,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                if (onShareInChat != null) {
                    TextButton(enabled = !busy, onClick = onShareInChat) {
                        Text(stringResource(R.string.social_chats_share_in_chat))
                    }
                }
                if (cheersList.isNotEmpty()) {
                    val names = cheersList.take(2).map { "@${it.optString("alias")}" }
                    val summary = when (cheersList.size) {
                        1 -> stringResource(R.string.social_celebrated_one, names[0])
                        2 -> stringResource(R.string.social_celebrated_two, names[0], names[1])
                        else -> stringResource(R.string.social_celebrated_more, names[0], names[1])
                    }
                    TextButton(onClick = { showCheers = true }) {
                        Text(summary, color = Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (showCheers && isMine && cheersList.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showCheers = false },
            title = { Text(stringResource(R.string.social_cheers_list)) },
            text = {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(cheersList, key = { it.getString("user_id") }) { person ->
                        val name = person.optString("display_name")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SocialAvatar(person.optNullableString("avatar"), name, 36.dp)
                            Column {
                                Text(name, color = Paper, fontWeight = FontWeight.SemiBold)
                                Text("@${person.optString("alias")}", color = Lavender, fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCheers = false }) { Text(stringResource(R.string.common_close)) }
            }
        )
    }

    if (full) {
        val result by produceState<Result<ImageBitmap>?>(null, id, owner, refresh) {
            val photo = readSocialImage(client, owner, id, true)
            value = if (photo != null) Result.success(photo) else Result.failure(IllegalStateException())
        }
        AlertDialog(
            onDismissRequest = { full = false },
            title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    result?.getOrNull()?.let {
                        Image(
                            it,
                            stringResource(R.string.social_shared_photo),
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 430.dp)
                                .clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Fit
                        )
                    } ?: Text(
                        if (result == null) stringResource(R.string.social_loading_photo) else stringResource(R.string.social_photo_unavailable),
                        color = Muted
                    )
                }
            },
            confirmButton = { TextButton(onClick = { full = false }) { Text(stringResource(R.string.common_close)) } }
        )
    }
}

internal suspend fun readSocialImage(client: SocialClient, owner: String, id: String, full: Boolean): ImageBitmap? = try {
    val bytes = client.image(owner, id, full)
    withContext(Dispatchers.Default) {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}
