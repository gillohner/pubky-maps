package to.pubky.maps

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.FakeWebPagePlaces
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.AppLinks
import to.pubky.maps.links.FakeMapLinks
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.InstalledApps
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.write.FakePubkyWrites
import to.pubky.maps.write.MemoryOutboxFiles
import to.pubky.maps.write.MemoryPhoneStore
import to.pubky.maps.write.MemoryWriteStore
import to.pubky.maps.write.PhoneSaved
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteTarget
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AppAccountWiringTest {
    private val target = WriteTarget("https://www.openstreetmap.org/node/270803095", "Conditorei Schober")

    private fun TestScope.writeController(
        account: MutableStateFlow<AccountState> = MutableStateFlow(AccountState.SignedOut()),
        writes: FakePubkyWrites = FakePubkyWrites(),
        phone: MemoryPhoneStore = MemoryPhoneStore(),
        store: MemoryWriteStore = MemoryWriteStore(),
    ): WriteController {
        val io = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        return WriteController(
            writes = { writes },
            store = store,
            phone = phone,
            files = MemoryOutboxFiles(),
            account = account,
            updateAccount = {},
            refreshAccount = {},
            settings = { AppSettings() },
            scope = backgroundScope,
            io = io,
            now = { 1_000L },
            webPages = FakeWebPagePlaces(),
        )
    }

    private fun TestScope.appLinks(): AppLinks {
        val mapLinks = FakeMapLinks()
        return AppLinks(
            mapLinks = mapLinks,
            linkedPlaces = LinkedPlaces(mapLinks, backgroundScope, clock = TestClock()),
            share = {},
            installedApps =
                object : InstalledApps {
                    override fun isInstalled(packageName: String) = false

                    override fun canOpenGeo() = false
                },
            openApp = {},
        )
    }

    @Test
    fun leaveAccountSignInClearsPendingWriteOnlyWhenNavigationPops() =
        runTest {
            val controller = writeController()
            controller.signInFirst(target, WriteIntent.Save)

            leaveAccountSignIn(controller) { false }
            assertNotNull(controller.signInFirst.value)

            leaveAccountSignIn(controller) { true }
            assertNull(controller.signInFirst.value)
        }

    @Test
    fun accountPlaceOpenerReturnsNullWithoutLinksAndResolvesPointPlacesAndNormalizedKeys() =
        runTest {
            val phone = MemoryPhoneStore()
            phone.save(PhoneSaved("geo:47.37031,8.55601", "Home", 1_000L, GeoPoint(47.37031, 8.55601)))
            phone.putPointPlace("geo:47.37031,8.55601")
            val controller = writeController(writes = FakePubkyWrites(), phone = phone)
            runCurrent()

            assertNull(accountPlaceOpener(links = null, writes = controller) { _, _ -> })

            val opened = mutableListOf<Pair<String, PlaceRef?>>()
            val opener = accountPlaceOpener(links = appLinks(), writes = controller) { place, point -> opened += place to point }
            assertNotNull(opener)

            opener("geo:47.37031,8.55601")
            opener("https://osm.org/node/2405123")

            assertEquals(2, opened.size)
            assertEquals("geo:47.37031,8.55601", opened[0].first)
            assertEquals(PlaceSource.Coordinates, opened[0].second?.source)
            assertEquals("https://www.openstreetmap.org/node/2405123", opened[1].first)
            assertNull(opened[1].second)
        }

    @Test
    fun resumeWriteAfterSignInHandlesInlineTagTaggedLabelComposerAndDestination() =
        runTest {
            val signedIn =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada"),
                        CachedAccount("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada", 1_000L, emptyList(), emptyList()),
                        Connection.Online,
                    ),
                )
            val writes = FakePubkyWrites()
            val controller = writeController(account = signedIn, writes = writes)
            runCurrent()

            var cleared = 0
            var popped = 0
            val openedDestinations = mutableListOf<Pair<WriteIntent, WriteTarget>>()

            // Inline tag without label requests inline tag field on the place page.
            controller.signInFirst(target, WriteIntent.Tag)
            resumeWriteAfterSignIn(controller, { cleared++ }, { popped++ }) { intent, t -> openedDestinations += intent to t }
            assertEquals(1, cleared)
            assertEquals(1, popped)
            assertEquals(target.uri, controller.inlineTagRequested.value)

            // Tag with label executes tag write.
            controller.signInFirst(target, WriteIntent.Tag, tagLabel = "coffee")
            resumeWriteAfterSignIn(controller, { cleared++ }, { popped++ }) { intent, t -> openedDestinations += intent to t }
            runCurrent()
            assertTrue(writes.calls.any { it.startsWith("tag(${target.uri}, coffee") })

            // Post/Photo opens composer sheet; SleptHere opens it in stay mode.
            controller.signInFirst(target, WriteIntent.Post)
            resumeWriteAfterSignIn(controller, { cleared++ }, { popped++ }) { intent, t -> openedDestinations += intent to t }
            assertEquals(target.uri, controller.composerRequested.value)
            assertFalse(controller.composerSleptHere.value)
            controller.clearComposerRequest(target.uri)

            controller.signInFirst(target, WriteIntent.SleptHere)
            resumeWriteAfterSignIn(controller, { cleared++ }, { popped++ }) { intent, t -> openedDestinations += intent to t }
            assertEquals(target.uri, controller.composerRequested.value)
            assertTrue(controller.composerSleptHere.value)
            controller.clearComposerRequest(target.uri)
            assertNull(controller.composerRequested.value)
            assertFalse(controller.composerSleptHere.value)

            // AddToList navigates to WriteDestination.
            controller.signInFirst(target, WriteIntent.AddToList)
            resumeWriteAfterSignIn(controller, { cleared++ }, { popped++ }) { intent, t -> openedDestinations += intent to t }
            assertEquals(listOf(WriteIntent.AddToList to target), openedDestinations)

            // AddLink navigates to WriteDestination with WriteIntent.AddLink.
            controller.signInFirst(target, WriteIntent.AddLink)
            resumeWriteAfterSignIn(controller, { cleared++ }, { popped++ }) { intent, t -> openedDestinations += intent to t }
            assertEquals(listOf(WriteIntent.AddToList to target, WriteIntent.AddLink to target), openedDestinations)
        }
}
