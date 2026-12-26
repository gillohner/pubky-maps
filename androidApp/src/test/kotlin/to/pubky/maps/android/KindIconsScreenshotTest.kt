package to.pubky.maps.android

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.badgeIcon
import to.pubky.maps.search.icon
import to.pubky.maps.search.overturePinIcon
import to.pubky.maps.search.pinIcon
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.isAppDark

private const val PHONE_LIGHT_XXHDPI = "w412dp-h915dp-notnight-xxhdpi"
private const val PHONE_DARK_XXHDPI = "w412dp-h915dp-night-xxhdpi"

/**
 * Draws every [PlaceKind]'s row icon, category badge (`18 dp`), Pubky place badge (`24 dp`), and
 * search pin (`24 x 30 dp`), plus the Overture search pin (`18 x 22 dp`), at real map sizes over
 * the map land colour (light and dark, xxhdpi).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KindIconsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Composable
    private fun KindIconsGrid() {
        val textColor = MaterialTheme.colorScheme.onSurface
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(placeholderMapColor(isAppDark))
                    .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Kind", style = MaterialTheme.typography.labelMedium, color = textColor, modifier = Modifier.width(108.dp))
                Text("Row", style = MaterialTheme.typography.labelMedium, color = textColor, modifier = Modifier.width(28.dp))
                Text("18", style = MaterialTheme.typography.labelMedium, color = textColor, modifier = Modifier.width(28.dp))
                Text("24", style = MaterialTheme.typography.labelMedium, color = textColor, modifier = Modifier.width(28.dp))
                Text("Pin", style = MaterialTheme.typography.labelMedium, color = textColor, modifier = Modifier.width(32.dp))
            }
            for (kind in PlaceKind.entries) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        kind.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = textColor,
                        modifier = Modifier.width(108.dp),
                    )
                    Icon(
                        kind.icon,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp),
                    )
                    Image(
                        painter = rememberVectorPainter(badgeIcon(kind, MapColors.Pin)),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Image(
                        painter = rememberVectorPainter(badgeIcon(kind, MapColors.PubkyPlace)),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                    Image(
                        painter = rememberVectorPainter(pinIcon(kind, MapColors.Pin)),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp, 30.dp),
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Overture",
                    style = MaterialTheme.typography.bodyMedium,
                    color = textColor,
                    modifier = Modifier.width(108.dp),
                )
                Spacer(Modifier.size(24.dp))
                Spacer(Modifier.size(18.dp))
                Spacer(Modifier.size(24.dp))
                Image(
                    painter = rememberVectorPainter(overturePinIcon(MapColors.OverturePin)),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp, 22.dp),
                )
            }
        }
    }

    private fun capture(name: String) {
        compose.setContent { PubkyMapsTheme { KindIconsGrid() } }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT_XXHDPI)
    fun allKindsLight() = capture("kind-icons-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK_XXHDPI)
    fun allKindsDark() = capture("kind-icons-phone-dark")
}
