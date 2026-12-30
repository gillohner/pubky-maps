package to.pubky.maps.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhoneContrastTest {
    @Test
    fun mediumAndHighContrastAndHighContrastTextAskForMoreContrast() {
        assertFalse(asksForHighContrast(contrast = 0f, highContrastText = false))
        assertFalse(asksForHighContrast(contrast = -0.5f, highContrastText = false))
        assertTrue(asksForHighContrast(contrast = 0.5f, highContrastText = false))
        assertTrue(asksForHighContrast(contrast = 1f, highContrastText = false))
        assertTrue(asksForHighContrast(contrast = 0f, highContrastText = true))
    }
}
