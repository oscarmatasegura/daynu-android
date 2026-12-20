package app.daynu

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*

internal data class FaceGeometry(val cheek: Float, val jaw: Float, val chin: Float, val bottom: Float, val curve: Float)
internal val faces = listOf(
    FaceGeometry(0f,0f,0f,85f,0f), FaceGeometry(5f,6f,7f,82f,3f),
    FaceGeometry(-4f,-3f,5f,89f,3f), FaceGeometry(1f,3.5f,8f,85f,2.5f),
    FaceGeometry(6f,-4f,3f,86f,1f), FaceGeometry(2f,1f,7f,84f,4f)
)

private fun DrawScope.layer(color: Color, stroke: Color? = null, shape: Path.() -> Unit) {
    val path = Path().apply(shape)
    drawPath(path, color)
    stroke?.let { drawPath(path, it, style = Stroke(1.25f, join = StrokeJoin.Round)) }
}

internal fun DrawScope.drawBackHair(style: Int, hair: Color) {
    when (style) {
        8 -> drawRoundRect(hair, Offset(30f,24f), Size(61f,54f), CornerRadius(19f))
        9 -> layer(hair) {
            moveTo(30f,48f); quadraticTo(31f,17f,60f,18f); quadraticTo(89f,17f,90f,48f)
            lineTo(96f,105f); quadraticTo(60f,114f,24f,105f); close()
        }
        10 -> layer(hair) {
            moveTo(30f,38f); quadraticTo(47f,16f,69f,23f); quadraticTo(95f,27f,90f,54f)
            cubicTo(85f,68f,103f,81f,92f,107f); quadraticTo(80f,110f,69f,98f)
            lineTo(48f,97f); quadraticTo(35f,117f,23f,103f); cubicTo(38f,81f,18f,70f,30f,38f); close()
        }
        12 -> layer(hair) {
            moveTo(73f,43f); cubicTo(109f,37f,111f,66f,99f,79f)
            quadraticTo(90f,89f,102f,96f); quadraticTo(78f,96f,81f,71f); close()
        }
        13 -> drawCircle(hair, 12f, Offset(66f,15f))
        15 -> drawRoundRect(hair, Offset(33f,28f), Size(55f,67f), CornerRadius(13f))
    }
}

internal fun DrawScope.drawFrontHair(style: Int, hair: Color, ink: Color) {
    val shine = lerp(hair, Lavender, .20f)
    if (style == 11) {
        for ((x,y) in afroCurls) {
            drawCircle(hair, 13.5f, Offset(x,y))
            drawArc(shine, 205f, 110f, false, Offset(x-8,y-8), Size(16f,16f), style=Stroke(1f))
        }
        return
    }
    layer(hair, ink) {
        moveTo(34f,53f)
        when (style) {
            5 -> { lineTo(33f,30f); quadraticTo(53f,20f,75f,25f); lineTo(86f,33f); lineTo(85f,52f); lineTo(77f,37f); lineTo(42f,37f) }
            6 -> { quadraticTo(30f,18f,60f,20f); quadraticTo(90f,18f,87f,53f); lineTo(81f,52f); lineTo(80f,46f); lineTo(40f,46f) }
            7 -> { quadraticTo(23f,22f,52f,24f); lineTo(59f,17f); lineTo(65f,24f); quadraticTo(93f,23f,84f,52f); lineTo(73f,41f); lineTo(62f,49f); lineTo(63f,38f); lineTo(46f,48f); lineTo(49f,39f) }
            8 -> { quadraticTo(27f,18f,59f,19f); quadraticTo(94f,18f,89f,69f); lineTo(82f,68f); quadraticTo(83f,45f,69f,37f); quadraticTo(54f,43f,39f,43f); lineTo(37f,69f); lineTo(30f,69f) }
            9 -> { quadraticTo(29f,16f,59f,19f); quadraticTo(92f,17f,89f,54f); quadraticTo(74f,47f,59f,28f); quadraticTo(49f,46f,38f,49f) }
            10 -> { cubicTo(22f,26f,40f,12f,64f,21f); cubicTo(91f,12f,96f,39f,87f,54f); quadraticTo(86f,38f,68f,31f); cubicTo(59f,52f,40f,38f,38f,57f) }
            12,13 -> { quadraticTo(35f,20f,61f,20f); quadraticTo(87f,21f,86f,51f); quadraticTo(75f,34f,65f,29f); quadraticTo(47f,36f,38f,54f) }
            14 -> { cubicTo(28f,26f,31f,14f,70f,14f); quadraticTo(98f,13f,88f,38f); lineTo(84f,54f); lineTo(77f,36f); cubicTo(61f,41f,47f,29f,39f,45f) }
            15 -> { cubicTo(28f,30f,42f,17f,59f,24f); quadraticTo(86f,16f,88f,41f); lineTo(85f,58f); lineTo(77f,38f); lineTo(69f,42f); lineTo(60f,36f); lineTo(51f,45f); lineTo(49f,39f); lineTo(38f,61f) }
        }
        close()
    }
    if (style in setOf(9,10,12,13,14)) {
        drawArc(shine, 205f, 110f, false, Offset(40f,22f), Size(40f,25f), style=Stroke(1.1f))
    }
}

private val afroCurls = listOf(31f to 42f,36f to 29f,47f to 21f,60f to 18f,73f to 21f,84f to 29f,89f to 42f,53f to 29f,68f to 29f)

internal fun DrawScope.drawBrow(style: Int, x: Float, ink: Color, hair: Color) {
    if (style == 0) {
        drawLine(ink.copy(alpha=.7f), Offset(x-3.5f,51f), Offset(x+3.5f,50.5f),1.25f,StrokeCap.Round)
        return
    }
    val lift = when (style) { 4 -> 47f; 2 -> 49.5f; else -> 50f }
    val path = Path().apply { moveTo(x-4.5f,51.5f); quadraticTo(x,lift,x+4.5f,51.5f) }
    drawPath(path, lerp(hair,ink,.50f), style=Stroke(when(style) {1 -> .8f; 2 -> 2.05f; else -> 1.5f},cap=StrokeCap.Round))
}

internal fun DrawScope.drawBeard(style: Int, hair: Color, bottom: Float) {
    if (style in 1..2 || style == 5) layer(hair.copy(alpha=if(style == 5) .34f else .93f)) {
        moveTo(40f,64f); quadraticTo(46f,77f,52f,74f); quadraticTo(60f,78f,68f,74f)
        quadraticTo(75f,77f,80f,64f); quadraticTo(81f,bottom-7,70f,bottom+if(style == 2) 5f else -1f)
        quadraticTo(60f,bottom+if(style == 2) 10f else 1f,50f,bottom+if(style == 2) 5f else -1f)
        quadraticTo(40f,bottom-7,40f,64f); close()
    }
    if (style in 2..4) drawOval(hair, Offset(51f,68f), Size(18f,3.5f))
    if (style == 4) drawOval(hair, Offset(55f,77f), Size(10f,8f))
}

internal fun DrawScope.drawOutfitDetails(outfit: Int, fabric: Color, ink: Color) {
    val seam = lerp(fabric, ink, .42f)
    when (outfit) {
        3 -> for (x in listOf(52f,68f)) drawLine(ink.copy(alpha=.6f),Offset(x,91f),Offset(x,111f),1.5f,StrokeCap.Round)
        4 -> {
            layer(seam) { moveTo(49f,88f); lineTo(60f,96f); lineTo(53f,104f); lineTo(43f,92f); close() }
            layer(seam) { moveTo(71f,88f); lineTo(60f,96f); lineTo(67f,104f); lineTo(77f,92f); close() }
            drawLine(seam,Offset(60f,96f),Offset(60f,119f),2f)
        }
        5 -> for (x in 36..84 step 6) drawLine(seam.copy(alpha=.65f),Offset(x.toFloat(),102f),Offset(x.toFloat(),120f),1.1f)
        6 -> {
            drawLine(Paper.copy(alpha=.75f),Offset(40f,95f),Offset(26f,113f),2.7f)
            drawLine(Paper.copy(alpha=.75f),Offset(80f,95f),Offset(94f,113f),2.7f)
        }
        7 -> {
            drawLine(seam,Offset(42f,94f),Offset(47f,121f),5f)
            drawLine(seam,Offset(78f,94f),Offset(73f,121f),5f)
            drawRoundRect(seam,Offset(74f,106f),Size(12f,8f),CornerRadius(1.5f))
        }
    }
}

internal fun DrawScope.drawExtraAccessory(accessory: Int, ink: Color, fabric: Color) {
    when (accessory) {
        4,5 -> {
            for (x in listOf(42f,63f)) {
                if (accessory == 5) drawRoundRect(ink,Offset(x,52f),Size(15f,11f),CornerRadius(3f))
                else drawRoundRect(ink,Offset(x,52f),Size(15f,11f),CornerRadius(2f),style=Stroke(1.6f))
            }
            drawLine(ink,Offset(57f,55f),Offset(63f,55f),1.6f)
        }
        6 -> {
            drawArc(Gold,0f,180f,false,Offset(47f,85f),Size(26f,19f),style=Stroke(1.4f))
            drawCircle(Gold,2.3f,Offset(60f,95f))
        }
        7,8 -> {
            val trim = lerp(fabric, ink, .45f)
            layer(fabric,ink) {
                moveTo(32f,37f); cubicTo(28f,4f,87f,2f,91f,37f); close()
            }
            if (accessory == 7) layer(trim,ink) {
                moveTo(32f,35f); quadraticTo(69f,29f,94f,37f); quadraticTo(111f,46f,77f,43f); lineTo(32f,40f); close()
            } else drawRoundRect(trim,Offset(31f,31f),Size(61f,11f),CornerRadius(4f))
        }
    }
}
