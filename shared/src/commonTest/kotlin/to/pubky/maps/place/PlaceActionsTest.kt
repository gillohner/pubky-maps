package to.pubky.maps.place

import to.pubky.maps.config.OpenInApp
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.SavedEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaceActionsTest {
    private val google = OpenInAction(OpenInApp.GoogleMaps, "Google Maps", "https://www.google.com/maps", null, inBrowser = true)
    private val tapped = mutableListOf<String>()

    private fun writes(own: OwnPlace) =
        PlaceWriteActions(
            own = own,
            viewer = null,
            onToggleSave = { tapped += "save" },
            onTag = { tapped += "tag" },
            onToggleTag = {},
            onPost = { tapped += "post" },
            onPhoto = {},
            onAddToList = { tapped += "list" },
        )

    private fun actions(
        writes: PlaceWriteActions?,
        chosenStart: Boolean = false,
    ) = PlacePageActions(
        onClose = {},
        onShare = { tapped += "share" },
        openIn = listOf(google),
        onOpenIn = { tapped += "open ${it.title}" },
        onOpenLink = {},
        onLoadMorePosts = {},
        writes = writes,
        onDirections = { tapped += "directions" },
        routeStart = RouteStartChoice(chosen = chosenStart, onToggle = { tapped += "start" }),
    )

    @Test
    fun bookmarkComesRightAfterDirectionsThenStartHereWithTheirWordsAndLooks() {
        val row = placeActions(actions(writes(OwnPlace.None)))
        assertEquals(
            listOf("Directions", "Bookmark", "Start here", "Tag", "Post", "Add to collection", "Share", "Open in"),
            row.map { it.label },
        )
        assertEquals(
            listOf(
                ActionLook.Filled,
                ActionLook.Tonal,
                ActionLook.Outlined,
                ActionLook.Outlined,
                ActionLook.Outlined,
                ActionLook.Outlined,
                ActionLook.Outlined,
                ActionLook.Outlined,
            ),
            row.map { it.look },
        )
        // As icons only Directions is filled: nothing is on, so no tonal one.
        assertEquals(listOf(ActionLook.Filled) + List(7) { ActionLook.Outlined }, row.map { it.iconLook })
        val app = row.last().choices.single()
        row.forEach { it.onClick() }
        app.onClick()
        assertEquals(listOf("directions", "save", "start", "tag", "post", "list", "share", "open Google Maps"), tapped)
        assertEquals("Google Maps (web)", app.label)
        assertEquals("Open in Google Maps (web)", app.overflowLabel)
    }

    @Test
    fun aToggledActionSaysItsState() {
        val bookmarked = OwnPlace.None.copy(saved = listOf(SavedEntry("osm:node/1", Kept.Private, "Café")))
        val row = placeActions(actions(writes(bookmarked), chosenStart = true))
        assertEquals(listOf("Directions", "Bookmarked", "Starting here"), row.take(3).map { it.label })
        assertEquals(ActionLook.Tonal, row[2].look)
        assertEquals(listOf(ActionLook.Filled, ActionLook.Tonal, ActionLook.Tonal), row.take(3).map { it.iconLook })
        assertEquals(ActionLook.Outlined, row[3].iconLook)
    }

    @Test
    fun withoutWritesShareIsThePlacesOwnTonalAction() {
        val row = placeActions(actions(writes = null))
        assertEquals(listOf("Directions", "Start here", "Share", "Open in"), row.map { it.label })
        assertEquals(ActionLook.Tonal, row[2].look)
        assertEquals(ActionLook.Outlined, row[2].iconLook)
    }

    @Test
    fun theLowestStopHasDirectionsAndBookmarkAndTheRestComesWithShareAndMore() {
        val bar = placeActionBar(actions(writes(OwnPlace.None)))
        assertEquals(listOf("Directions", "Bookmark"), bar.primary.map { it.label })
        assertEquals("Share", bar.share?.label)
        assertEquals(listOf("Start here", "Tag", "Post", "Add to collection", "Open in"), bar.more.map { it.label })
    }

    @Test
    fun signedOutTheLowestStopHasDirectionsAlone() {
        val bar = placeActionBar(actions(writes = null))
        assertEquals(listOf("Directions"), bar.primary.map { it.label })
        assertEquals("Share", bar.share?.label)
        assertEquals(listOf("Start here", "Open in"), bar.more.map { it.label })
    }

    @Test
    fun withNeitherDirectionsNorBookmarkShareComesFirst() {
        val bar = placeActionBar(actions(writes = null).copy(onDirections = null, routeStart = null))
        assertEquals(listOf("Share"), bar.primary.map { it.label })
        assertEquals(null, bar.share)
        assertEquals(listOf("Open in"), bar.more.map { it.label })
    }

    @Test
    fun aBookmarkedPlaceKeepsItsBookmarkAtTheLowestStop() {
        val bookmarked = OwnPlace.None.copy(saved = listOf(SavedEntry("osm:node/1", Kept.Private, "Café")))
        val bar = placeActionBar(actions(writes(bookmarked)))
        assertEquals(listOf("Directions", "Bookmarked"), bar.primary.map { it.label })
    }
}
