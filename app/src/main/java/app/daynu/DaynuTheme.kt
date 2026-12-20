package app.daynu

import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Daynu surface elevation ladder & semantic tints over the corporate Night/Gold/Lavender palette.
 * - Enabled primary: Night (#171720) on Gold (#FFD447) -> 12.7:1 (WCAG AAA)
 * - Disabled primary: Paper (#F6F3FA) on #3D384A -> 9.8:1 (WCAG AAA)
 * - Tonal container: Paper (#F6F3FA) on #373142 -> 11.4:1 (WCAG AAA)
 */
val SurfaceLow = Color(0xFF1C1B27)
val SurfaceHigh = Color(0xFF2D2C3E)
val Hairline = Color(0x14F6F3FA)
val GoldSoft = Color(0x22FFD447)
val LavenderSoft = Color(0x22B4A0FF)
val DangerTint = Color(0xFFFF8A80)
val DangerSoft = Color(0x24FF8A80)

val DaynuDisabledContainer = Color(0xFF3D384A)
val DaynuDisabledContent = Color(0xFFDAD5E4)

val DaynuCardShape = RoundedCornerShape(22.dp)
val DaynuRowShape = RoundedCornerShape(16.dp)
val DaynuPillShape = RoundedCornerShape(999.dp)

fun <T> daynuSpring() = spring<T>(dampingRatio = 0.74f, stiffness = 360f)

val DaynuColorScheme = darkColorScheme(
    primary = Gold,
    onPrimary = Night,
    primaryContainer = Panel,
    onPrimaryContainer = Paper,
    secondary = Lavender,
    onSecondary = Night,
    secondaryContainer = Color(0xFF373142),
    onSecondaryContainer = Paper,
    tertiary = Gold,
    onTertiary = Night,
    background = Night,
    onBackground = Paper,
    surface = Night,
    onSurface = Paper,
    surfaceVariant = Panel,
    onSurfaceVariant = Muted,
    outline = Hairline,
    outlineVariant = Hairline,
    inversePrimary = Gold
)

@Composable
fun DaynuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DaynuColorScheme,
        typography = DaynuType,
        content = content
    )
}

@Composable
fun daynuPrimaryButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = Gold,
    contentColor = Night,
    disabledContainerColor = DaynuDisabledContainer,
    disabledContentColor = DaynuDisabledContent
)

@Composable
fun DaynuPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = DaynuPillShape,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = shape,
        colors = daynuPrimaryButtonColors(),
        contentPadding = contentPadding,
        content = content
    )
}

@Composable
fun DaynuCard(
    modifier: Modifier = Modifier,
    color: Color = SurfaceLow,
    border: BorderStroke? = BorderStroke(0.75.dp, Hairline),
    shape: Shape = DaynuCardShape,
    padding: Dp = 16.dp,
    spacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = color,
        contentColor = Paper,
        border = border
    ) {
        Column(
            modifier = Modifier.padding(padding),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content
        )
    }
}

@Composable
fun DaynuSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Muted
) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        color = color,
        fontFamily = NunitoFont,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.1.sp
    )
}

@Composable
fun DaynuPill(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = SurfaceHigh,
    contentColor: Color = Paper,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null
) {
    val pillModifier = modifier
        .clip(DaynuPillShape)
        .background(containerColor)
        .then(
            if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
            else Modifier
        )
        .padding(horizontal = 12.dp, vertical = 7.dp)
    Row(
        modifier = pillModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        leading?.invoke()
        Text(
            text = text,
            color = contentColor,
            fontFamily = NunitoFont,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun DaynuTopBar(
    title: String,
    onBack: () -> Unit,
    backDescription: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            BackArrowIcon(tint = Paper, contentDescription = backDescription)
        }
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.headlineMedium,
            color = Paper
        )
        trailing?.invoke(this)
    }
}
