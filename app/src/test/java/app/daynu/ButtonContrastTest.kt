package app.daynu

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ButtonContrastTest {
    private fun channelLuminance(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * channelLuminance(color.red) +
            0.7152 * channelLuminance(color.green) +
            0.0722 * channelLuminance(color.blue)

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun yellowPrimaryAndAllThemeButtonStatesMeetWcagAA() {
        assertEquals(Gold, DaynuColorScheme.primary)
        assertEquals(Night, DaynuColorScheme.onPrimary)

        val enabledPrimary = contrastRatio(DaynuColorScheme.onPrimary, DaynuColorScheme.primary)
        assertTrue("Expected Night on Gold >= 4.5 (got $enabledPrimary)", enabledPrimary >= 4.5)

        val disabledPrimary = contrastRatio(DaynuDisabledContent, DaynuDisabledContainer)
        assertTrue("Expected disabled button contrast >= 4.5 (got $disabledPrimary)", disabledPrimary >= 4.5)

        val tonal = contrastRatio(DaynuColorScheme.onSecondaryContainer, DaynuColorScheme.secondaryContainer)
        assertTrue("Expected tonal button contrast >= 4.5 (got $tonal)", tonal >= 4.5)

        val secondary = contrastRatio(DaynuColorScheme.onSecondary, DaynuColorScheme.secondary)
        assertTrue("Expected secondary contrast >= 4.5 (got $secondary)", secondary >= 4.5)
    }
}
