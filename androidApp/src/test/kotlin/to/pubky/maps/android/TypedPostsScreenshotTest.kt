package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.ViewTag
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.SignInAgainDialog
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.typed.NexusTypedState
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.typedPlaceUi
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.FactLinkKind
import to.pubky.maps.write.FoundChoice
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnPostTag
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage

/**
 * Screenshots of typed posts (experimental): Settings > Experimental, the typed post page for each
 * kind, and a place page's Typed posts section. Phone 412x915 dp and tablet 1280x800 dp, light and dark.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class TypedPostsScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),

        /** A phone as tall as a place page with its Typed posts section. */
        TallPhone(412, 1950),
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

    private val osm = "https://www.openstreetmap.org/node/270803095"

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"

    // A park (a way): the place itself is offered for a find; a node, such as the café, is a point.
    private val mapped = FoundChoices.of("https://www.openstreetmap.org/way/26286213", GeoPoint(47.3722, 8.5446))
    private val pin = FoundChoices.of("geo:47.37689,8.54169", null)

    @Composable
    private fun Experimental(
        on: Boolean,
        grant: TypedPostsGrant = TypedPostsGrant.Unknown,
        dialog: SignInAgainDialog? = null,
    ) = ExperimentalScreen(
        settings = AppSettings(typedPosts = on),
        grant = grant,
        onTypedPostsChange = {},
        onOpenService = {},
        onSignInAgain = {},
        onBack = {},
        dialog = dialog,
    )

    @Composable
    private fun Page(
        form: TypedForm,
        choices: FoundChoices = mapped,
        grant: TypedPostsGrant = TypedPostsGrant.Allowed,
        focusLink: Boolean = false,
    ) = TypedPostPage(
        placeName = "Conditorei Schober",
        form = form,
        onFormChange = {},
        choices = choices,
        grant = grant,
        onPost = {},
        onSignInAgain = {},
        onClose = {},
        focusLink = focusLink,
    )

    private val condition =
        TypedForm(
            kind = TypedKind.Condition,
            about = "amenity=toilets",
            state = ConditionIs.Closed,
            conditionNote = "Locked after 22:00",
        )
    private val hazard =
        TypedForm(
            kind = TypedKind.Hazard,
            hazardType = HazardKind.Obstacle,
            hazardHeading = "120",
            hazardNote = "Fallen branch",
        )
    private val rating = TypedForm(kind = TypedKind.Rating, rating = 9, ratingText = "Good coffee, they take Lightning.")
    private val facts =
        TypedForm(
            kind = TypedKind.Facts,
            factTags = mapOf("wheelchair" to "yes", "toilets:wheelchair" to "yes"),
        )
    private val addLink =
        TypedForm(
            kind = TypedKind.Facts,
            factLinkKind = FactLinkKind.Instagram,
            factLinkValue = "@conditoreischober",
        )
    private val found =
        TypedForm(
            kind = TypedKind.Found,
            scientificName = "Cantharellus cibarius",
            vernacularName = "Chanterelle",
            speciesEmbed = "https://www.wikidata.org/wiki/Q188749",
            count = "12",
            eventDate = "2026-09-12",
        )

    @Composable
    private fun Section(withReads: Boolean = true) {
        val place =
            PlaceRef(
                uri = osm,
                name = "Conditorei Schober",
                point = GeoPoint(47.3722, 8.5446),
                osm = OsmId(OsmType.Node, 270803095),
                source = PlaceSource.Map,
            )
        val own =
            OwnPlace.None.copy(
                tags = emptyList(),
                typedPosts =
                    listOf(
                        OwnTypedPost(osm, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), 1_795_607_000_000, uri = null),
                        OwnTypedPost(
                            osm,
                            TypedDraft.Rating(9, "Good coffee"),
                            1_795_600_000_000,
                            uri = "pubky://$me/pub/social/v1/posts/A",
                        ),
                    ),
            )
        val now = 1_795_608_000_000
        val hour = 3_600_000L
        val dryConditionUri = "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM01"
        val typed =
            if (!withReads) {
                null
            } else {
                typedPlaceUi(
                    links = setOf(osm),
                    normalize = { it },
                    index =
                        listOf(
                            TypedPostView(
                                dryConditionUri,
                                anna,
                                now - 2 * hour,
                                osm,
                                content =
                                    TypedContent.Condition(
                                        "amenity=drinking_water",
                                        ConditionIs.Dry,
                                        "Tap is off",
                                        now + 5 * 24 * hour,
                                    ),
                            ),
                            TypedPostView(
                                "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM02",
                                anna,
                                now - 80 * hour,
                                osm,
                                content =
                                    TypedContent.Condition(
                                        "amenity=toilets",
                                        ConditionIs.Closed,
                                        null,
                                        now - 8 * hour,
                                    ),
                            ),
                            TypedPostView(
                                "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM03",
                                anna,
                                now - 30 * hour,
                                osm,
                                content =
                                    TypedContent.Paid(
                                        accepted = true,
                                        methods = listOf(PaidHow.Lightning),
                                        at = now - 30 * hour,
                                    ),
                            ),
                            TypedPostView(
                                "pubky://$anna/pub/social/v1/posts/0034GTJ9NFM04",
                                anna,
                                now - 40 * hour,
                                osm,
                                content = TypedContent.Rating(10, null),
                            ),
                            TypedPostView(
                                "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM05",
                                anna,
                                now - 50 * hour,
                                osm,
                                content =
                                    TypedContent.Facts(
                                        mapOf(
                                            "wheelchair" to "yes",
                                            "toilets:wheelchair" to "yes",
                                            "website:menu" to "https://schober.example/menu_2026",
                                        ),
                                        null,
                                    ),
                            ),
                            TypedPostView(
                                "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM06",
                                anna,
                                now - 60 * hour,
                                osm,
                                embed = "https://www.wikidata.org/wiki/Q188749",
                                content =
                                    TypedContent.Found(
                                        scientificName = "Cantharellus cibarius",
                                        vernacularName = "Chanterelle",
                                        count = 12,
                                        eventDate = "2026-09-12",
                                        embed = "https://www.wikidata.org/wiki/Q188749",
                                    ),
                            ),
                            TypedPostView(
                                "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM07",
                                anna,
                                now - hour,
                                osm,
                                content = TypedContent.Hazard(HazardKind.Obstacle, 120, "Fallen branch", now + 3 * hour),
                            ),
                        ),
                    own = own.typedPosts,
                    deleted = emptySet(),
                    nexus =
                        NexusTypedState(
                            setOf(osm),
                            counts = mapOf(TypedKind.Paid to 4),
                            postTags =
                                mapOf(
                                    dryConditionUri to
                                        listOf(
                                            ViewTag("still-there", listOf(me, anna), 2, tagUri = "pubky://$me/pub/social/v1/tags/t1.json"),
                                        ),
                                ),
                            people = mapOf(anna to PlacePerson(anna, "Anna", avatarUrl = null, followed = true)),
                            loading = false,
                        ),
                    viewer = me,
                    now = now,
                    follows = setOf(anna),
                    ownPostTags = listOf(OwnPostTag(dryConditionUri, "still-there", pending = false)),
                    onConfirmCondition = { _, _, _ -> },
                    onDelete = {},
                )
            }
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                writes =
                    PlaceWriteActions(
                        own = own,
                        viewer = me,
                        onToggleSave = {},
                        onTag = {},
                        onToggleTag = {},
                        onPost = {},
                        onPhoto = {},
                        onAddToList = {},
                        waiting = true,
                        onTypedPost = {},
                        onAddLink = {},
                    ),
                typed = typed,
            )
        Surface(Modifier.fillMaxSize()) {
            PlaceSections(
                page =
                    PlacePageState(
                        place,
                        people = mapOf(anna to PlacePerson(anna, "Anna", null, followed = true)),
                        loading = emptySet(),
                    ),
                context =
                    PlacePageContext(
                        now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                        nowMillis = 1_795_608_000_000,
                        timeZone = TimeZone.UTC,
                        language = "en",
                        distance = null,
                    ),
                actions = actions,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        }
    }

    @Test fun experimentalPhoneLight() = capture("typed-experimental", Device.Phone, dark = false) { Experimental(on = false) }

    @Test fun experimentalPhoneDark() = capture("typed-experimental", Device.Phone, dark = true) { Experimental(on = false) }

    @Test fun experimentalTabletLight() = capture("typed-experimental", Device.Tablet, dark = false) { Experimental(on = false) }

    @Test fun experimentalTabletDark() = capture("typed-experimental", Device.Tablet, dark = true) { Experimental(on = false) }

    @Test
    fun experimentalLargeFontPhoneLight() =
        capture("typed-experimental", Device.Phone, dark = false, largeFont = true) { Experimental(on = true, TypedPostsGrant.NotAllowed) }

    @Test
    fun experimentalSignInAgainPhoneLight() =
        capture("typed-experimental-sign-in", Device.Phone, dark = false) {
            Experimental(on = true, TypedPostsGrant.NotAllowed, SignInAgainDialog.Offer)
        }

    @Test
    fun experimentalSignInAgainPhoneDark() =
        capture("typed-experimental-sign-in", Device.Phone, dark = true) {
            Experimental(on = true, TypedPostsGrant.NotAllowed, SignInAgainDialog.Offer)
        }

    @Test
    fun experimentalSignInLaterPhoneLight() =
        capture("typed-experimental-sign-in-later", Device.Phone, dark = false) {
            Experimental(on = true, TypedPostsGrant.NotAllowed, SignInAgainDialog.AfterWaiting(2))
        }

    @Test fun paidPhoneLight() = capture("typed-post-paid", Device.Phone, dark = false) { Page(TypedForm()) }

    @Test fun paidPhoneDark() = capture("typed-post-paid", Device.Phone, dark = true) { Page(TypedForm()) }

    @Test fun paidTabletLight() = capture("typed-post-paid", Device.Tablet, dark = false) { Page(TypedForm()) }

    @Test fun paidTabletDark() = capture("typed-post-paid", Device.Tablet, dark = true) { Page(TypedForm()) }

    @Test
    fun paidNotAllowedPhoneLight() =
        capture("typed-post-not-allowed", Device.Phone, dark = false) { Page(TypedForm(), grant = TypedPostsGrant.NotAllowed) }

    @Test fun conditionPhoneLight() = capture("typed-post-condition", Device.Phone, dark = false) { Page(condition) }

    @Test fun conditionPhoneDark() = capture("typed-post-condition", Device.Phone, dark = true) { Page(condition) }

    @Test
    fun conditionLargeFontPhoneLight() = capture("typed-post-condition", Device.Phone, dark = false, largeFont = true) { Page(condition) }

    @Test fun hazardPhoneLight() = capture("typed-post-hazard", Device.Phone, dark = false) { Page(hazard) }

    @Test fun hazardPhoneDark() = capture("typed-post-hazard", Device.Phone, dark = true) { Page(hazard) }

    @Test fun hazardTabletLight() = capture("typed-post-hazard", Device.Tablet, dark = false) { Page(hazard) }

    @Test fun hazardTabletDark() = capture("typed-post-hazard", Device.Tablet, dark = true) { Page(hazard) }

    @Test
    fun hazardLargeFontPhoneLight() = capture("typed-post-hazard", Device.Phone, dark = false, largeFont = true) { Page(hazard) }

    @Test fun ratingPhoneLight() = capture("typed-post-rating", Device.Phone, dark = false) { Page(rating) }

    @Test fun ratingPhoneDark() = capture("typed-post-rating", Device.Phone, dark = true) { Page(rating) }

    @Test fun factsPhoneLight() = capture("typed-post-facts", Device.Phone, dark = false) { Page(facts) }

    @Test fun factsPhoneDark() = capture("typed-post-facts", Device.Phone, dark = true) { Page(facts) }

    @Test
    fun addLinkPhoneLight() = capture("typed-post-add-link", Device.Phone, dark = false) { Page(addLink, focusLink = true) }

    @Test
    fun addLinkPhoneDark() = capture("typed-post-add-link", Device.Phone, dark = true) { Page(addLink, focusLink = true) }

    @Test
    fun addLinkTabletLight() = capture("typed-post-add-link", Device.Tablet, dark = false) { Page(addLink, focusLink = true) }

    @Test
    fun addLinkTabletDark() = capture("typed-post-add-link", Device.Tablet, dark = true) { Page(addLink, focusLink = true) }

    @Test
    fun addLinkLargeFontPhoneLight() =
        capture("typed-post-add-link", Device.Phone, dark = false, largeFont = true) { Page(addLink, focusLink = true) }

    @Test fun foundPhoneLight() = capture("typed-post-found", Device.Phone, dark = false) { Page(found) }

    @Test fun foundPhoneDark() = capture("typed-post-found", Device.Phone, dark = true) { Page(found) }

    @Test fun foundTabletLight() = capture("typed-post-found", Device.Tablet, dark = false) { Page(found) }

    @Test
    fun foundAtAPinPhoneLight() = capture("typed-post-found-pin", Device.Phone, dark = false) { Page(found, choices = pin) }

    @Test
    fun foundExactPhoneLight() =
        capture("typed-post-found-exact", Device.Phone, dark = false) { Page(found.copy(found = FoundChoice.Exact), choices = pin) }

    @Test fun sectionPhoneLight() = capture("typed-place-section", Device.Phone, dark = false) { Section() }

    @Test fun sectionPhoneDark() = capture("typed-place-section", Device.Phone, dark = true) { Section() }

    @Test fun sectionTabletLight() = capture("typed-place-section", Device.Tablet, dark = false) { Section() }

    @Test fun sectionTabletDark() = capture("typed-place-section", Device.Tablet, dark = true) { Section() }

    @Test fun sectionAllTallPhoneLight() = capture("typed-place-section-all", Device.TallPhone, dark = false) { Section() }

    @Test fun sectionAllTallPhoneDark() = capture("typed-place-section-all", Device.TallPhone, dark = true) { Section() }

    @Test
    fun sectionAllLargeFontTallPhoneLight() =
        capture("typed-place-section-all", Device.TallPhone, dark = false, largeFont = true) { Section() }

    @Test fun sectionOwnOnlyPhoneLight() = capture("typed-place-section-own", Device.Phone, dark = false) { Section(withReads = false) }
}
