package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.OsmDietChoice
import to.pubky.maps.osm.OsmEditAnswer
import to.pubky.maps.osm.OsmEditPage
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditSend
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmElementSnapshot
import to.pubky.maps.osm.OsmPaymentKind
import to.pubky.maps.osm.OsmPlaceFormState
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.osm.OsmTagConflict
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.Wheelchair

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class OsmEditScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    private val bakery = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446))
    private val baseTags =
        mapOf(
            "name" to "Conditorei Schober",
            "shop" to "bakery",
            "opening_hours" to "Mo-Fr 09:00-17:00",
            "phone" to "+41 44 251 51 50",
        )
    private val editedForm =
        OsmPlaceFormState.fromOsmTags(baseTags).copy(
            openingHours = "Mo-Fr 08:00-18:30; Sa 08:00-17:00",
            wheelchair = Wheelchair.Yes,
            vegan = OsmDietChoice.Yes,
            payments = mapOf(OsmPaymentKind.Cash to true, OsmPaymentKind.Contactless to true),
            surveyed = true,
        )
    private val user = OsmUser(id = 42, displayName = "mapper42")

    @Test
    fun editForm() {
        for (device in Device.entries) {
            for (dark in listOf(false, true)) {
                capture("osm-edit-form", device, dark) {
                    OsmEditPage(
                        target = bakery,
                        form = editedForm,
                        onFormChange = {},
                        baseTags = baseTags,
                        fetching = false,
                        fetchError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onAcceptRemote = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
    }

    @Test
    fun editReviewAndConflict() {
        for (device in Device.entries) {
            for (dark in listOf(false, true)) {
                capture("osm-edit-review", device, dark) {
                    OsmEditPage(
                        target = bakery,
                        form = editedForm,
                        onFormChange = {},
                        baseTags = baseTags,
                        fetching = false,
                        fetchError = null,
                        reviewing = true,
                        onReview = {},
                        onBackToForm = {},
                        comment = "Update opening hours, wheelchair access, vegan options and payment for Conditorei Schober",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onAcceptRemote = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
        capture("osm-edit-review", Device.Phone, dark = false, largeFont = true) {
            OsmEditPage(
                target = bakery,
                form = editedForm,
                onFormChange = {},
                baseTags = baseTags,
                fetching = false,
                fetchError = null,
                reviewing = true,
                onReview = {},
                onBackToForm = {},
                comment = "Update opening hours and payment for Conditorei Schober",
                onCommentChange = {},
                send = null,
                onSend = {},
                onAcceptRemote = {},
                onClose = {},
                osmUser = user,
            )
        }
        val conflict =
            OsmEditAnswer.Conflict(
                liveElement = OsmElementSnapshot(bakery.osm, 5, latText = "47.3722", lonText = "8.5446", tags = baseTags),
                conflicts =
                    listOf(
                        OsmTagConflict(
                            "opening_hours",
                            "Opening hours",
                            "Mo-Fr 09:00-17:00",
                            "Mo-Fr 08:00-18:30; Sa 08:00-17:00",
                            "Mo-Sa 07:30-19:00",
                        ),
                    ),
            )
        capture("osm-edit-conflict", Device.Phone, dark = false) {
            OsmEditPage(
                target = bakery,
                form = editedForm,
                onFormChange = {},
                baseTags = baseTags,
                fetching = false,
                fetchError = null,
                reviewing = true,
                onReview = {},
                onBackToForm = {},
                comment = "Update opening hours for Conditorei Schober",
                onCommentChange = {},
                send = OsmEditSend.NotSent(conflict),
                onSend = {},
                onAcceptRemote = {},
                onClose = {},
                osmUser = user,
            )
        }
    }

    @Test
    fun deletedWaitingEditLargeFontSmallPhone() {
        captureRoboImage(
            filePath = "screenshots/osm-edit-deleted-large-font-small-phone-light.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = 320, heightDp = 780)
                    uiMode(Configuration.UI_MODE_NIGHT_NO)
                    fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                OsmEditPage(
                    target = bakery,
                    form = editedForm,
                    onFormChange = {},
                    baseTags = null,
                    fetching = false,
                    fetchError = to.pubky.maps.osm.OsmEditFetchResult.Deleted,
                    reviewing = false,
                    onReview = {},
                    onBackToForm = {},
                    comment = "",
                    onCommentChange = {},
                    send = null,
                    onSend = {},
                    onAcceptRemote = {},
                    onClose = {},
                    osmUser = user,
                    onDeleteWaiting = {},
                )
            }
        }
    }

    @Test
    fun placeWithLocalOsmEdit() {
        val patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:30", "payment:cash" to "yes"))
        val page =
            PlacePageState(
                place = PlaceRef(bakery.osm.url, "Conditorei Schober", GeoPoint(47.3722, 8.5446), bakery.osm, PlaceSource.Map),
                loading = emptySet(),
                localOsmEdit = LocalOsmEdit(bakery.osm, patch, sent = true, editedAt = 1000L),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate(2026, 12, 26), LocalTime(10, 0)),
                nowMillis = 1_700_000_000_000L,
                timeZone = TimeZone.of("Europe/Zurich"),
                language = "en",
                distance = "120 m",
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onReportProblem = {},
                onEditPlace = {},
            )
        capture("place-edited-locally", Device.Phone, dark = false) {
            PlacePanel(page, context, actions)
        }
    }

    @Test
    fun editCampsiteServices() {
        val campsite =
            OsmEditTarget(
                OsmId(OsmType.Node, 808111),
                "Bondi Beach Camp",
                GeoPoint(-33.8915, 151.2767),
                OsmSiteKind.CampSite,
            )
        val campTags =
            mapOf(
                "tourism" to "camp_site",
                "name" to "Bondi Beach Camp",
                "opening_hours" to "24/7",
                "fee" to "25 AUD",
                "power_supply" to "yes",
                "water_point" to "yes",
                "toilets" to "yes",
                "shower" to "no",
            )
        val campForm = OsmPlaceFormState.fromOsmTags(campTags)
        for (device in Device.entries) {
            for (dark in listOf(false, true)) {
                capture("osm-edit-campsite", device, dark) {
                    OsmEditPage(
                        target = campsite,
                        form = campForm,
                        onFormChange = {},
                        baseTags = campTags,
                        fetching = false,
                        fetchError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onAcceptRemote = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
    }
}
