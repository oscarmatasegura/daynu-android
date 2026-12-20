package app.daynu

import androidx.compose.ui.res.stringResource
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.daynu.data.*

private val skinColors = listOf(0xFFF8D5B7, 0xFFEDAD88, 0xFFC88859, 0xFFAA6849, 0xFF81503D, 0xFF573934, 0xFFF9E2D4, 0xFFD0A477, 0xFF925340, 0xFF694537).map(::Color)
internal val hairPalette = listOf(0xFF292136, 0xFF51322C, 0xFF9C4C31, 0xFFDCAA65, 0xFF9A80C9, 0xFF956548, 0xFF888294, 0xFFE8DFE8, 0xFF485F99, 0xFFD891AF)
private val hairColors = hairPalette.map(::Color)
private val eyeColors = listOf(0xFF50342D, 0xFF315448, 0xFF36567B, 0xFF674778, 0xFF95672E, 0xFF627077).map(::Color)
private val fabricColors = listOf(0xFFB4A0FF, 0xFFE2AE45, 0xFF79ADA0, 0xFF5E709E, 0xFFDA8578, 0xFF795782, 0xFFD6E8ED, 0xFFA75346, 0xFF497877).map(::Color)

private val backdrops = listOf(0xFF382F4A, 0xFF605284, 0xFF784B64, 0xFF252538, 0xFF3D5D67).map(::Color)

@Composable
private fun avatarPresetLabel(preset: AvatarPreset): String = stringResource(when (preset) {
    AvatarPreset.Masculine -> R.string.avatar_masculine
    AvatarPreset.Feminine -> R.string.avatar_feminine
    AvatarPreset.Neutral -> R.string.avatar_neutral
})

@Composable
private fun avatarLabels(feature: AvatarFeature): Array<String> =
    androidx.compose.ui.res.stringArrayResource(when (feature) {
        AvatarFeature.Skin -> R.array.avatar_skin
        AvatarFeature.Shape -> R.array.avatar_shape
        AvatarFeature.Frame -> R.array.avatar_frame
        AvatarFeature.Hair -> R.array.avatar_hair
        AvatarFeature.HairColor -> R.array.avatar_haircolor
        AvatarFeature.Face -> R.array.avatar_face
        AvatarFeature.Eyes -> R.array.avatar_eyes
        AvatarFeature.EyeShape -> R.array.avatar_eyeshape
        AvatarFeature.Brows -> R.array.avatar_brows
        AvatarFeature.Nose -> R.array.avatar_nose
        AvatarFeature.Beard -> R.array.avatar_beard
        AvatarFeature.Top -> R.array.avatar_top
        AvatarFeature.TopColor -> R.array.avatar_topcolor
        AvatarFeature.Accessory -> R.array.avatar_accessory
        AvatarFeature.Backdrop -> R.array.avatar_backdrop
    })

@Composable
fun NuAvatar(style: AvatarStyle, modifier: Modifier = Modifier, describe: Boolean = true, animated: Boolean = false, detail: Boolean = false) {
    val skinTarget = skinColors[style[AvatarFeature.Skin]]
    val hairTarget = hairColors.getOrElse(style[AvatarFeature.HairColor]) { hairColors.first() }
    val topTarget = fabricColors[style[AvatarFeature.TopColor]]
    val skin = if (animated) animateColorAsState(skinTarget, label = "Piel").value else skinTarget
    val hair = if (animated) animateColorAsState(hairTarget, label = "Pelo").value else hairTarget
    val fabric = if (animated) animateColorAsState(topTarget, label = "Ropa").value else topTarget
    Canvas(if (describe) modifier.semantics { contentDescription = "Avatar Nu" } else modifier) {
        val side = size.minDimension
        translate((size.width - side) / 2, (size.height - side) / 2) {
            scale(side / 120f, side / 120f, Offset.Zero) {
                val frame = Path().apply { addOval(androidx.compose.ui.geometry.Rect(0f,0f,120f,120f)) }
                clipPath(frame) {
                    val scene = style[AvatarFeature.Backdrop]
                    drawCircle(backdrops[scene], 60f, Offset(60f,60f))
                    if (scene != 3) drawCircle((if (scene == 1) Color(0xFFF3DDFB) else Gold).copy(alpha=.85f), if (scene == 2) 20f else 12f, Offset(96f,28f))
                    val horizon = Path().apply { moveTo(0f,93f); cubicTo(40f,74f,80f,105f,120f,79f) }
                    if (scene != 3) drawPath(horizon, Lavender.copy(alpha=.45f), style=Stroke(if (scene == 4) 7f else 2f))
                    if (detail) scale(1.55f,1.55f,Offset(60f,56f)) { drawPortrait(style, skin, hair, fabric) }
                    else drawPortrait(style, skin, hair, fabric)
                }
            }
        }
    }
}

private fun DrawScope.drawPortrait(style: AvatarStyle, skin: Color, hair: Color, fabric: Color) {
    val ink = Color(0xFF251D31)
    val shadow = lerp(skin, Color(0xFF7A4440), .28f)
    val hairStyle = style[AvatarFeature.Hair]
    fun flat(color: Color, outline: Boolean = false, shape: Path.() -> Unit) {
        val path = Path().apply(shape)
        drawPath(path,color)
        if (outline) drawPath(path,ink,style=Stroke(1.35f, join=StrokeJoin.Round))
    }
    drawBackHair(hairStyle, hair)
    if (hairStyle == 3) drawRoundRect(hair,Offset(32f,25f),Size(57f,71f),CornerRadius(24f))
    val outfit = style[AvatarFeature.Top]
    if (outfit == 1 || outfit == 3) {
        drawOval(lerp(fabric,ink,.35f),Offset(32f,78f),Size(56f,33f))
        drawOval(fabric,Offset(37f,81f),Size(46f,26f))
    }
    val shoulder = when (style[AvatarFeature.Frame]) { 1 -> -6f; 2 -> 7f; else -> 0f }
    val neck = shoulder / 3f
    flat(fabric,true) {
        moveTo(18f-shoulder,122f); cubicTo(24f-shoulder,97f,37f-shoulder,91f,52f,89f); lineTo(68f,89f)
        cubicTo(85f+shoulder,91f,99f+shoulder,100f,102f+shoulder,122f); close()
    }
    drawRoundRect(shadow,Offset(51f-neck,73f),Size(18f+2f*neck,23f),CornerRadius(7f))
    flat(lerp(fabric,ink,.30f)) { moveTo(46f,91f); quadraticTo(60f,105f,75f,91f); lineTo(68f,88f); lineTo(52f,88f); close() }
    if (style[AvatarFeature.Top] == 2) {
        flat(lerp(fabric,ink,.25f)) {
            moveTo(48f,90f); lineTo(59f,108f); lineTo(54f,120f); lineTo(47f,102f); lineTo(39f,94f); close()
        }
        drawLine(ink.copy(alpha=.55f),Offset(61f,108f),Offset(61f,120f),1.2f)
    }
    drawOutfitDetails(outfit, fabric, ink)
    drawOval(shadow,Offset(33f,53f),Size(13f,18f))
    drawOval(shadow,Offset(74f,53f),Size(13f,18f))
    val shape = faces[style[AvatarFeature.Shape]]
    if (style[AvatarFeature.Shape] != 0) flat(skin,true) {
        moveTo(37f,45f)
        cubicTo(36f,29f,46f,23f,60f,23f)
        cubicTo(74f,23f,86f,32f,83f,51f)
        cubicTo(85f+shape.cheek,61f,81f+shape.jaw,shape.bottom-9f,60f+shape.chin,shape.bottom)
        quadraticTo(60f,shape.bottom+shape.curve,60f-shape.chin,shape.bottom)
        cubicTo(39f-shape.jaw,shape.bottom-9f,35f-shape.cheek,61f,37f,45f)
        close()
    } else flat(skin,true) {
        moveTo(37f,45f); cubicTo(36f,29f,46f,23f,60f,23f); cubicTo(74f,23f,86f,32f,83f,51f)
        lineTo(81f,65f); cubicTo(80f,77f,71f,85f,60f,85f)
        cubicTo(49f,85f,40f,77f,39f,65f); close()
    }
    when (hairStyle) {
        0 -> flat(hair,true) {
            moveTo(35f,53f); cubicTo(25f,32f,43f,18f,59f,20f); cubicTo(75f,15f,91f,29f,85f,52f)
            quadraticTo(79f,40f,73f,35f); cubicTo(62f,45f,48f,40f,44f,43f); lineTo(38f,58f); close()
        }
        1 -> {
            flat(hair) { moveTo(33f,53f); quadraticTo(27f,20f,60f,18f); quadraticTo(93f,20f,87f,52f); quadraticTo(71f,37f,37f,50f); close() }
            listOf(39f to 34f, 46f to 25f, 58f to 21f, 71f to 23f, 81f to 31f, 84f to 43f, 53f to 35f)
                .forEach { (x,y) -> drawCircle(hair,9.6f,Offset(x,y)); drawArc(lerp(hair,Lavender,.18f),205f,103f,false,Offset(x-6,y-6),Size(12f,12f),style=Stroke(1f)) }
        }
        2 -> flat(hair,true) {
            moveTo(35f,52f); lineTo(34f,37f); quadraticTo(38f,17f,58f,20f); quadraticTo(84f,17f,87f,37f)
            lineTo(85f,53f); lineTo(78f,37f); lineTo(72f,42f); lineTo(60f,36f); lineTo(44f,42f); close()
        }
        3 -> flat(hair,true) {
            moveTo(34f,66f); cubicTo(26f,38f,33f,20f,58f,20f); cubicTo(84f,17f,94f,33f,87f,69f)
            quadraticTo(81f,56f,81f,46f); quadraticTo(71f,41f,64f,31f); quadraticTo(54f,46f,40f,49f); close()
        }
        4 -> flat(lerp(hair,skin,.32f)) {
            moveTo(37f,47f); quadraticTo(34f,23f,59f,23f); quadraticTo(84f,23f,84f,48f)
            quadraticTo(78f,29f,59f,30f); quadraticTo(43f,32f,37f,47f); close()
        }
        else -> drawFrontHair(hairStyle, hair, ink)
    }
    val eyes = eyeColors[style[AvatarFeature.Eyes]]
    for (x in listOf(50f,70f)) {
        drawBrow(style[AvatarFeature.Brows], x, ink, hair)
        val eyeShape = style[AvatarFeature.EyeShape]
        val height = when (eyeShape) { 1 -> 7f; 2 -> 3.5f; 3 -> 4f; else -> 4.8f }
        val width = if (eyeShape == 1) 7f else if (eyeShape == 3) 10f else 8f
        rotate(if (eyeShape == 3) (if (x < 60) 12f else -12f) else 0f, Offset(x,57.4f)) {
            drawOval(Color(0xFFF8ECDD),Offset(x-width/2,57.4f-height/2),Size(width,height))
        }
        drawCircle(eyes,minOf(2.6f,height/2),Offset(x+.4f,57.4f))
        drawCircle(Color.White, .65f, Offset(x-.3f,56.7f))
    }
    when (style[AvatarFeature.Nose]) {
        1 -> drawArc(shadow,10f,165f,false,Offset(56f,61f),Size(7f,7f),style=Stroke(1.6f))
        2 -> drawLine(shadow,Offset(60f,59f),Offset(58f,67f),1.8f,StrokeCap.Round)
        3 -> drawOval(shadow,Offset(55f,64f),Size(10f,3.5f))
        else -> drawLine(shadow,Offset(59f,62f),Offset(58.5f,65.5f),1.5f,StrokeCap.Round)
    }
    drawBeard(style[AvatarFeature.Beard], hair, shape.bottom)
    for (x in listOf(45f,75f)) drawOval(Color(0xFFE48076).copy(alpha=.31f),Offset(x-3f,64f),Size(6f,3f))
    val face = style[AvatarFeature.Face]
    val mouth = Path().apply {
        moveTo(54f,72f)
        when (face) {
            1 -> quadraticTo(60f,81f,66f,72f)
            3 -> quadraticTo(60f,72.5f,65f,72f)
            4 -> cubicTo(60f,78f,65f,74f,68f,70f)
            else -> quadraticTo(60f,75.5f,66f,72f)
        }
    }
    drawPath(mouth,ink,style=Stroke(1.45f,cap=StrokeCap.Round))
    if (face == 2) listOf(45f,48f,51f,69f,72f,75f).forEachIndexed { i,x ->
        drawCircle(shadow,.65f,Offset(x,if (i%2==0) 65f else 66.5f))
    }
    val accessory = style[AvatarFeature.Accessory]
    drawExtraAccessory(accessory, ink, fabric)
    when (accessory) {
        1 -> {
            for (x in listOf(49f,71f)) drawCircle(ink,7.8f,Offset(x,57.5f),style=Stroke(1.7f))
            drawLine(ink,Offset(57f,57f),Offset(63f,57f),1.6f)
        }
        2 -> drawCircle(Gold,3.1f,Offset(84f,68f),style=Stroke(1.6f))
        3 -> flat(Gold) { moveTo(49f,91f); quadraticTo(61f,101f,71f,90f); lineTo(73f,96f); lineTo(63f,108f); lineTo(55f,98f); close() }
    }
}

@Composable
fun ProfileEditor(profile: PersonalProfile, onCancel: () -> Unit, onSave: (String,String,AvatarStyle) -> Unit) {
    var name by rememberSaveable { mutableStateOf(profile.name) }
    var bio by rememberSaveable { mutableStateOf(profile.bio) }
    var selection by rememberSaveable { mutableStateOf(profile.avatar) }
    var featureName by rememberSaveable { mutableStateOf(AvatarFeature.Skin.name) }
    var presetName by rememberSaveable { mutableStateOf<String?>(null) }
    val preset = presetName?.let(AvatarPreset::valueOf)
    val feature = AvatarFeature.valueOf(featureName)
    val avatar = remember(selection) { AvatarStyle.decode(selection) }
    val groups = remember { AvatarFeature.entries.groupBy { it.group } }
    if (preset != null) AlertDialog(onDismissRequest = { presetName = null },
        title = { Text(stringResource(R.string.avatar_apply_style, avatarPresetLabel(preset))) },
        text = { Text(stringResource(R.string.profile_avatar_draft)) },
        confirmButton = { TextButton(onClick = { selection = preset.style().encode(); presetName = null }) { Text(stringResource(R.string.common_apply)) } },
        dismissButton = { TextButton(onClick = { presetName = null }) { Text(stringResource(R.string.common_back)) } })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick=onCancel) { Text(stringResource(R.string.common_cancel)) }
                DaynuPrimaryButton(onClick={ onSave(name,bio,avatar) }) { Text(stringResource(R.string.profile_save), fontWeight = FontWeight.Bold) }
            }
            Text(stringResource(R.string.profile_avatar), fontSize=29.sp, fontWeight=FontWeight.Bold)
            Box(Modifier.fillMaxWidth().padding(vertical=14.dp), contentAlignment=Alignment.Center) {
                NuAvatar(avatar, Modifier.size(176.dp), animated=true)
            }
        }
        item {
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                items(groups.keys.toList()) { group ->
                    FilterChip(group==feature.group,{featureName=groups.getValue(group).first().name},label={Text(avatarLabels(groups.getValue(group).first())[0])})
                }
            }
            key(feature.group) {
                LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    items(groups.getValue(feature.group)) { category ->
                        FilterChip(category==feature,{featureName=category.name},label={Text(avatarLabels(category)[1])})
                    }
                }
            }
        }
        item {
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(feature.choices.size) { index ->
                    val label = avatarLabels(feature)[index + 2]
                    val active=avatar[feature]==index
                    val description = if (active) stringResource(R.string.avatar_selected, label) else label
                    val shape=RoundedCornerShape(16.dp)
                    Column(Modifier.width(91.dp).background(Panel,shape).border(1.dp,if(active) Gold else Color.Transparent,shape)
                        .selectable(selected=active,role=Role.RadioButton) { selection=avatar.with(feature,index).encode() }
                        .semantics { contentDescription = description }
                        .padding(8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        NuAvatar(remember(avatar, feature, index) { avatar.with(feature,index) },Modifier.size(68.dp),
                            describe=false, detail=feature.group=="Rostro")
                        Text(label,fontSize=11.sp,color=if(active) Gold else Paper)
                    }
                }
            }
        }
        item {
            var showPresets by rememberSaveable { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick={ showPresets = !showPresets }) {
                    Text(stringResource(R.string.profile_initial_styles) + if (showPresets) " ▴" else " ▾", color = Muted)
                }
                TextButton(onClick={ selection=AvatarStyle.random().encode() }) { Text(stringResource(R.string.profile_random)) }
            }
            if (showPresets) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    AvatarPreset.entries.forEach { choice ->
                        Column(Modifier.weight(1f).selectable(selected=avatar==choice.style(), role=Role.RadioButton) {
                            presetName=choice.name
                        }.padding(vertical=6.dp), horizontalAlignment=Alignment.CenterHorizontally) {
                            NuAvatar(remember(choice) { choice.style() },Modifier.size(54.dp),describe=false)
                            Text(avatarPresetLabel(choice),fontSize=12.sp)
                        }
                    }
                }
            }
        }
        item {
            OutlinedTextField(name,{name=it.take(40)},Modifier.fillMaxWidth(),label={Text(stringResource(R.string.profile_name))},
                singleLine=true,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Next))
            OutlinedTextField(bio,{bio=it.take(120)},Modifier.fillMaxWidth().padding(top=8.dp),
                label={Text(stringResource(R.string.profile_phrase))},maxLines=3)
        }
    }
}

@Composable
fun ProfileTabIcon(tint: Color) {
    Canvas(Modifier.size(24.dp)) {
        val width = size.width
        drawCircle(tint, width * .16f, Offset(width * .5f, width * .3f), style = Stroke(1.7.dp.toPx()))
        drawArc(tint, 195f, 150f, false,
            Offset(width * .2f, width * .53f), Size(width * .6f, width * .52f),
            style = Stroke(1.7.dp.toPx(), cap = StrokeCap.Round))
    }
}
