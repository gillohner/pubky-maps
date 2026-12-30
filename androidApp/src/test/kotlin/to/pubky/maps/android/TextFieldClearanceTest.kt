package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.floatingLabelClearance
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class TextFieldClearanceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun normalFontAddsNoExtraTopClearanceAndEmptyLabelIsUnchanged() {
        var wrappedHeight = 0
        var bareHeight = 0
        var emptyHeight = 0
        var bareEmptyHeight = 0
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(248.dp)) {
                    OutlinedTextField(
                        value = "value",
                        onValueChange = {},
                        label = { Text("OAuth client ID (optional)") },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .floatingLabelClearance("OAuth client ID (optional)")
                                .onGloballyPositioned { wrappedHeight = it.size.height },
                    )
                    OutlinedTextField(
                        value = "value",
                        onValueChange = {},
                        label = { Text("OAuth client ID (optional)") },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { bareHeight = it.size.height },
                    )
                    OutlinedTextField(
                        value = "value",
                        onValueChange = {},
                        label = { Text("") },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .floatingLabelClearance("")
                                .onGloballyPositioned { emptyHeight = it.size.height },
                    )
                    OutlinedTextField(
                        value = "value",
                        onValueChange = {},
                        label = { Text("") },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { bareEmptyHeight = it.size.height },
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(bareHeight, wrappedHeight)
        assertEquals(bareEmptyHeight, emptyHeight)
    }

    @Test
    fun boundedContainerRespectsParentMaxHeightWhenReservingLabelClearance() {
        var outerHeight = 0
        var childBottom = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(
                        Modifier
                            .width(248.dp)
                            .height(100.dp)
                            .onGloballyPositioned { outerHeight = it.size.height },
                    ) {
                        OutlinedTextField(
                            value = "value",
                            onValueChange = {},
                            label = { Text("OAuth client ID (optional)") },
                            supportingText = { Text("Helper text") },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .floatingLabelClearance("OAuth client ID (optional)")
                                    .onGloballyPositioned { childBottom = it.boundsInRoot().bottom.roundToInt() },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val labelTop = compose.onNodeWithText("OAuth client ID (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("Label top ($labelTop) must stay inside parent (>= 0.dp)", labelTop >= 0.dp)
        assertTrue("Child bottom ($childBottom px) must stay within parent ($outerHeight px)", childBottom <= outerHeight)
    }
}
