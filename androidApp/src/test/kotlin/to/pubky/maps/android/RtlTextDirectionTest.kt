package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.abs

/**
 * Verifies that on RTL phones:
 * 1. Number- and symbol-leading English/numeric texts read left-to-right ("5 min · 1.4 km",
 *    "41 min", "1 stop", "1+", "+1", "© OpenMapTiles") rather than flipping the leading token
 *    to the far right ("min 41", "stop 1", "+1" -> "1+").
 * 2. Start-aligned English texts and text fields in RTL containers remain aligned to the layout
 *    start (right edge) instead of jumping to the left edge away from their leading icons.
 * 3. RTL scripts (Arabic) still resolve to RTL paragraph direction and right alignment.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-xxhdpi")
class RtlTextDirectionTest {
    @get:Rule
    val compose = createComposeRule()

    private fun measureInRtl(strings: List<String>): Map<String, TextLayoutResult> {
        val layouts = LinkedHashMap<String, TextLayoutResult>()
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    Column(Modifier.width(320.dp)) {
                        Text(
                            "5 min · 1.4 km",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.fillMaxWidth(),
                            onTextLayout = { layouts["titleLarge"] = it },
                        )
                        for (text in strings) {
                            Text(
                                text = text,
                                modifier = Modifier.fillMaxWidth(),
                                onTextLayout = { layouts[text] = it },
                            )
                        }
                        Text(
                            "41 min",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(),
                            onTextLayout = { layouts["bodySmall"] = it },
                        )
                        Text(
                            "1 stop",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.fillMaxWidth(),
                            onTextLayout = { layouts["labelLarge"] = it },
                        )
                        Text(
                            "© OpenMapTiles © OpenStreetMap",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.fillMaxWidth(),
                            onTextLayout = { layouts["labelSmall"] = it },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        return layouts
    }

    @Test
    fun numberLeadingEnglishStringsReadLtrAndStayRightAlignedInRtl() {
        val samples =
            listOf(
                "5 min · 1.4 km",
                "41 min",
                "1 stop",
                "1+",
                "+1",
                "2 areas on this phone",
                "850 m · Open · Closes 18:00",
            )
        val layouts = measureInRtl(samples)

        for (key in samples + listOf("titleLarge", "bodySmall", "labelLarge", "labelSmall")) {
            val layout = layouts.getValue(key)
            assertEquals("Expected LTR paragraph direction for '$key'", ResolvedTextDirection.Ltr, layout.getParagraphDirection(0))
            // Visual order: character 0 must be left of character 1 (e.g. '5' left of ' ' / '1' left of '+').
            val x0 = layout.getHorizontalPosition(0, usePrimaryDirection = true)
            val x1 = layout.getHorizontalPosition(1, usePrimaryDirection = true)
            assertTrue("Expected char 0 ($x0) left of char 1 ($x1) for '$key'", x0 < x1)
            // Start alignment in RTL: line must touch the right edge of the 320 dp container, not the left edge.
            val width = layout.size.width.toFloat()
            val rightGap = width - layout.getLineRight(0)
            assertTrue(
                "Expected right-aligned start for '$key' (lineLeft=${layout.getLineLeft(0)} " +
                    "lineRight=${layout.getLineRight(0)} width=$width)",
                rightGap < 8f,
            )
        }
    }

    @Test
    fun arabicTextStillResolvesRtlAndAlignsRightInRtl() {
        val arabic = listOf("5 دقائق", "مقهى القمر 5")
        val layouts = measureInRtl(arabic)

        for (text in arabic) {
            val layout = layouts.getValue(text)
            assertEquals("Expected RTL paragraph direction for '$text'", ResolvedTextDirection.Rtl, layout.getParagraphDirection(0))
            val width = layout.size.width.toFloat()
            val rightGap = width - layout.getLineRight(0)
            assertTrue("Expected right alignment for '$text', rightGap=$rightGap", rightGap < 8f)
        }
    }

    @Test
    fun explicitCenterAlignmentAndTextFieldsWorkInRtl() {
        var centered: TextLayoutResult? = null
        var basicFieldLayout: TextLayoutResult? = null
        var outlinedFieldLayout: TextLayoutResult? = null
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    Column(Modifier.width(320.dp)) {
                        Text(
                            "5 min",
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            onTextLayout = { centered = it },
                        )
                        BasicTextField(
                            value = "500 m",
                            onValueChange = {},
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth(),
                            onTextLayout = { basicFieldLayout = it },
                        )
                        OutlinedTextField(
                            value = "2 lists",
                            onValueChange = {},
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "2 lists",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth(),
                            onTextLayout = { outlinedFieldLayout = it },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val layout = requireNotNull(centered)
        val mid = (layout.getLineLeft(0) + layout.getLineRight(0)) / 2f
        val boxMid = layout.size.width / 2f
        assertTrue("Expected centered text (mid=$mid vs boxMid=$boxMid)", abs(mid - boxMid) < 4f)

        val basic = requireNotNull(basicFieldLayout)
        assertEquals(ResolvedTextDirection.Ltr, basic.getParagraphDirection(0))
        assertTrue("BasicTextField should stay right-aligned in RTL", basic.size.width - basic.getLineRight(0) < 8f)

        val fieldLike = requireNotNull(outlinedFieldLayout)
        assertEquals(ResolvedTextDirection.Ltr, fieldLike.getParagraphDirection(0))
        assertTrue("Field typography should stay right-aligned in RTL", fieldLike.size.width - fieldLike.getLineRight(0) < 8f)
    }
}
