package app.daynu

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Unified stroke-based vector icons (24.dp, 1.8.dp rounded caps) so navigation,
 * Hoy, Metas, Diario, Perfil, and Ajustes share one cohesive craft language.
 */
private fun Modifier.iconSemantics(desc: String?): Modifier =
    if (desc != null) semantics { contentDescription = desc } else this

@Composable
fun TodayTabIcon(tint: Color, selected: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = (if (selected) 1.95.dp else 1.65.dp).toPx(), cap = StrokeCap.Round)
        val sunCenter = Offset(w * 0.5f, h * 0.50f)
        val sunRadius = w * 0.19f
        if (selected) {
            drawCircle(Gold, radius = sunRadius, center = sunCenter)
        } else {
            drawCircle(tint, radius = sunRadius, center = sunCenter, style = stroke)
        }
        val rayColor = if (selected) Lavender else tint
        drawLine(rayColor, Offset(w * 0.5f, h * 0.15f), Offset(w * 0.5f, h * 0.23f), stroke.width, StrokeCap.Round)
        drawLine(rayColor, Offset(w * 0.24f, h * 0.26f), Offset(w * 0.30f, h * 0.32f), stroke.width, StrokeCap.Round)
        drawLine(rayColor, Offset(w * 0.76f, h * 0.26f), Offset(w * 0.70f, h * 0.32f), stroke.width, StrokeCap.Round)
        val horizon = Path().apply {
            moveTo(w * 0.12f, h * 0.76f)
            cubicTo(w * 0.34f, h * 0.66f, w * 0.66f, h * 0.86f, w * 0.88f, h * 0.74f)
        }
        drawPath(horizon, if (selected) Lavender else tint, style = stroke)
    }
}

@Composable
fun SettingsIcon(tint: Color = Muted, size: Dp = 22.dp, contentDescription: String? = null) {
    Canvas(Modifier.size(size).iconSemantics(contentDescription)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round)
        // Minimalist 3-slider control icon (clean, calm, never cluttered gear teeth)
        drawLine(tint, Offset(w * 0.16f, h * 0.28f), Offset(w * 0.84f, h * 0.28f), s.width, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), s.width, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.16f, h * 0.72f), Offset(w * 0.84f, h * 0.72f), s.width, StrokeCap.Round)
        drawCircle(Night, radius = w * 0.11f, center = Offset(w * 0.64f, h * 0.28f))
        drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.64f, h * 0.28f), style = s)
        drawCircle(Night, radius = w * 0.11f, center = Offset(w * 0.36f, h * 0.50f))
        drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.36f, h * 0.50f), style = s)
        drawCircle(Night, radius = w * 0.11f, center = Offset(w * 0.58f, h * 0.72f))
        drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.58f, h * 0.72f), style = s)
    }
}

@Composable
fun BackArrowIcon(tint: Color = Paper, size: Dp = 22.dp, contentDescription: String? = null) {
    Canvas(Modifier.size(size).iconSemantics(contentDescription)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.58f, h * 0.20f)
            lineTo(w * 0.26f, h * 0.50f)
            lineTo(w * 0.58f, h * 0.80f)
        }
        drawPath(p, tint, style = s)
    }
}

@Composable
fun ChevronRightIcon(tint: Color = Muted, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.38f, h * 0.22f)
            lineTo(w * 0.66f, h * 0.50f)
            lineTo(w * 0.38f, h * 0.78f)
        }
        drawPath(p, tint, style = s)
    }
}

@Composable
fun PlusIcon(tint: Color = Paper, size: Dp = 20.dp, contentDescription: String? = null) {
    Canvas(Modifier.size(size).iconSemantics(contentDescription)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 2.dp.toPx()
        drawLine(tint, Offset(w * 0.5f, h * 0.20f), Offset(w * 0.5f, h * 0.80f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.20f, h * 0.5f), Offset(w * 0.80f, h * 0.5f), sw, StrokeCap.Round)
    }
}

@Composable
fun CheckIcon(tint: Color = Night, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.20f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.74f)
            lineTo(w * 0.82f, h * 0.28f)
        }
        drawPath(p, tint, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun RoutineIcon(tint: Color = Lavender, size: Dp = 18.dp, contentDescription: String? = null) {
    Canvas(Modifier.size(size).iconSemantics(contentDescription)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawArc(tint, startAngle = -55f, sweepAngle = 250f, useCenter = false, topLeft = Offset(w * 0.16f, h * 0.16f), size = Size(w * 0.68f, h * 0.68f), style = s)
        val arrow = Path().apply {
            moveTo(w * 0.62f, h * 0.16f)
            lineTo(w * 0.80f, h * 0.22f)
            lineTo(w * 0.72f, h * 0.39f)
        }
        drawPath(arrow, tint, style = s)
    }
}

@Composable
fun SparkIcon(tint: Color = Gold, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val p = Path().apply {
            moveTo(cx, h * 0.08f)
            quadraticTo(cx, cy, w * 0.92f, cy)
            quadraticTo(cx, cy, cx, h * 0.92f)
            quadraticTo(cx, cy, w * 0.08f, cy)
            quadraticTo(cx, cy, cx, h * 0.08f)
            close()
        }
        drawPath(p, tint)
    }
}

@Composable
fun MoreVertIcon(tint: Color = Muted, size: Dp = 20.dp, contentDescription: String? = null) {
    Canvas(Modifier.size(size).iconSemantics(contentDescription)) {
        val cx = this.size.width * 0.5f
        val r = 1.7.dp.toPx()
        drawCircle(tint, r, Offset(cx, this.size.height * 0.26f))
        drawCircle(tint, r, Offset(cx, this.size.height * 0.50f))
        drawCircle(tint, r, Offset(cx, this.size.height * 0.74f))
    }
}

@Composable
fun CloseIcon(tint: Color = Muted, size: Dp = 16.dp, contentDescription: String? = null) {
    Canvas(Modifier.size(size).iconSemantics(contentDescription)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.8.dp.toPx()
        drawLine(tint, Offset(w * 0.25f, h * 0.25f), Offset(w * 0.75f, h * 0.75f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.75f, h * 0.25f), Offset(w * 0.25f, h * 0.75f), sw, StrokeCap.Round)
    }
}

@Composable
fun ClockIcon(tint: Color = Gold, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawCircle(tint, radius = w * 0.38f, center = Offset(w * 0.5f, h * 0.5f), style = s)
        drawLine(tint, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.28f), s.width, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.67f, h * 0.58f), s.width, StrokeCap.Round)
    }
}

@Composable
fun BellIcon(tint: Color = Lavender, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.26f, h * 0.68f)
            lineTo(w * 0.26f, h * 0.44f)
            cubicTo(w * 0.26f, h * 0.24f, w * 0.74f, h * 0.24f, w * 0.74f, h * 0.44f)
            lineTo(w * 0.74f, h * 0.68f)
            lineTo(w * 0.84f, h * 0.74f)
            lineTo(w * 0.16f, h * 0.74f)
            close()
        }
        drawPath(p, tint, style = s)
        drawArc(tint, 0f, 180f, false, Offset(w * 0.42f, h * 0.74f), Size(w * 0.16f, h * 0.12f), style = s)
    }
}

@Composable
fun CloudIcon(tint: Color = Lavender, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.28f, h * 0.72f)
            lineTo(w * 0.74f, h * 0.72f)
            cubicTo(w * 0.88f, h * 0.72f, w * 0.88f, h * 0.46f, w * 0.70f, h * 0.46f)
            cubicTo(w * 0.68f, h * 0.26f, w * 0.36f, h * 0.26f, w * 0.34f, h * 0.46f)
            cubicTo(w * 0.14f, h * 0.46f, w * 0.14f, h * 0.72f, w * 0.28f, h * 0.72f)
            close()
        }
        drawPath(p, tint, style = s)
    }
}

@Composable
fun WidgetIcon(tint: Color = Gold, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.65.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cr = CornerRadius(3.dp.toPx())
        // Clean 3-tile home-screen widget grid
        drawRoundRect(tint, Offset(w * 0.14f, h * 0.14f), Size(w * 0.31f, h * 0.72f), cr, style = s)
        drawRoundRect(tint, Offset(w * 0.55f, h * 0.14f), Size(w * 0.31f, h * 0.31f), cr, style = s)
        drawRoundRect(tint, Offset(w * 0.55f, h * 0.55f), Size(w * 0.31f, h * 0.31f), cr, style = s)
    }
}

@Composable
fun GlobeIcon(tint: Color = Lavender, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.65.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(tint, w * 0.36f, Offset(w * 0.5f, h * 0.5f), style = s)
        drawOval(tint, Offset(w * 0.32f, h * 0.14f), Size(w * 0.36f, h * 0.72f), style = s)
        drawLine(tint, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), s.width, StrokeCap.Round)
    }
}

@Composable
fun ArchiveIcon(tint: Color = Muted, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(tint, Offset(w * 0.14f, h * 0.18f), Size(w * 0.72f, h * 0.20f), CornerRadius(3.dp.toPx()), style = s)
        drawRoundRect(tint, Offset(w * 0.20f, h * 0.38f), Size(w * 0.60f, h * 0.44f), CornerRadius(3.dp.toPx()), style = s)
        drawLine(tint, Offset(w * 0.40f, h * 0.56f), Offset(w * 0.60f, h * 0.56f), s.width, StrokeCap.Round)
    }
}
