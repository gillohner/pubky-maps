package to.pubky.maps.ui

import androidx.compose.ui.graphics.vector.ImageVector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The icons that point or read one way are mirrored where the phone reads from the right; the others never are. */
class AppIconsTest {
    private val mirrored: List<ImageVector> =
        listOf(
            AppIcons.ArrowBack,
            AppIcons.ArrowForward,
            AppIcons.ChevronLeft,
            AppIcons.ChevronRight,
            AppIcons.OpenInNew,
            AppIcons.Tag,
            AppIcons.Post,
            AppIcons.AddToList,
            AppIcons.SavedList,
            AppIcons.Directions,
            AppIcons.VolumeUp,
            AppIcons.VolumeOff,
            AppIcons.SkipNext,
        )

    /** A turn to the left stays a turn to the left, a clock keeps its hands, a place its pin. */
    private val neverMirrored: List<ImageVector> =
        listOf(
            AppIcons.TurnLeft,
            AppIcons.TurnRight,
            AppIcons.UTurnLeft,
            AppIcons.ForkRight,
            AppIcons.Roundabout,
            AppIcons.Navigation,
            AppIcons.Route,
            AppIcons.SwapHoriz,
            AppIcons.Schedule,
            AppIcons.Event,
            AppIcons.Place,
            AppIcons.AddLocation,
            AppIcons.Search,
            AppIcons.Straighten,
            AppIcons.Height,
            AppIcons.Close,
            AppIcons.Edit,
            AppIcons.Share,
            AppIcons.Bookmark,
            AppIcons.BookmarkAdd,
            AppIcons.Keep,
            AppIcons.KeepFilled,
            AppIcons.Forest,
            AppIcons.Bus,
            AppIcons.Tram,
            AppIcons.Subway,
            AppIcons.Mic,
            AppIcons.LocalParking,
            AppIcons.RvHookup,
            AppIcons.Camping,
            AppIcons.Hotel,
            AppIcons.Valve,
            AppIcons.Wc,
            AppIcons.Shower,
            AppIcons.Pets,
            AppIcons.LocalLaundryService,
            AppIcons.Bedtime,
            AppIcons.Group,
            AppIcons.Warning,
            AppIcons.Tune,
            AppIcons.Shield,
        )

    @Test
    fun iconsThatPointOneWayAreMirrored() {
        for (icon in mirrored) assertTrue(icon.autoMirror, "${icon.name} is not mirrored")
    }

    @Test
    fun turnsAndSymmetricIconsAreNot() {
        for (icon in neverMirrored) assertTrue(!icon.autoMirror, "${icon.name} is mirrored")
    }

    @Test
    fun everyIconIsDrawnOnMaterialSymbolsGridAt24Dp() {
        for (icon in mirrored + neverMirrored) {
            assertEquals(960f, icon.viewportWidth, icon.name)
            assertEquals(960f, icon.viewportHeight, icon.name)
            assertEquals(24f, icon.defaultWidth.value, icon.name)
        }
    }
}
