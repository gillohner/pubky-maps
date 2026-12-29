package to.pubky.maps.place

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.search.SearchJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The recorded Pinakes and Nexus answers in src/commonTest/fixtures/place (scripts/place/record-fixtures.py). */
internal object PlaceFixtures {
    private val dir = "src/commonTest/fixtures/place".toPath()

    fun read(name: String): String = FileSystem.SYSTEM.read(dir / name) { readUtf8() }

    const val NEXUS = "https://nexus.example.org"
    const val TESTER = "466weoro4e45cxdfdtxfjcuss1x6w91dfjn9mcmkksh6fexmx5xy"
}

class PlaceParsersTest {
    private fun read(name: String) = PlaceFixtures.read(name)

    @Test
    fun anOsmCardWithAddressAlsoOnAndLists() {
        val card = parsePinakesCard(read("pinakes-card-kunsthaus.json"))
        assertEquals("49d6eb1c6a69946a41fe45ccd44c4a72", card.id)
        assertEquals("https://www.openstreetmap.org/relation/3768127", card.uri)
        assertEquals("Kunsthaus", card.name)
        assertEquals("Museum", card.type)
        assertEquals("tourism/museum", card.category)
        assertEquals("Heimplatz 1, 8001 Zürich", card.address)
        assertEquals(47.3702241, card.point?.lat)
        assertEquals(2, card.collections)
        assertEquals("© OpenStreetMap contributors (ODbL)", card.attribution)
        assertTrue(card.alsoOn.any { it.site == "Wikipedia (de)" && it.derived })
        assertTrue(card.alsoOn.any { it.site == "Official website" && it.uri == "http://www.kunsthaus.ch/" })
        // Pinakes does not serve OSM details on its cards yet.
        assertEquals(emptyMap(), card.facts)
        assertNull(card.image)
    }

    @Test
    fun aWikidataCardWithACreditedImage() {
        val card = parsePinakesCard(read("pinakes-card-grossmuenster-wikidata.json"))
        assertEquals("church buildings in the city of Zurich, Switzerland", card.description)
        assertTrue(card.image!!.startsWith("https://thumb.wikimedia.org/"))
        val credit = card.credit("image")!!
        assertEquals("Ilya Hirschberg (Kreecher)", credit.author)
        assertEquals("CC-BY-SA-4.0", credit.license)
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/", credit.licenseUrl)
        assertTrue(credit.sourceUrl.startsWith("https://commons.wikimedia.org/wiki/File:"))
        // Its OSM element is an exact "Also on" link (people referenced it).
        assertTrue(card.alsoOn.any { it.uri == "https://www.openstreetmap.org/way/36916418" && !it.derived })
        assertNull(card.address)
    }

    @Test
    fun aCardImageIsLoadedOnlyOverHttpsFromAPublicName() {
        fun cardJson(
            image: String,
            extra: String = "",
        ): String =
            SearchJson.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("id", JsonPrimitive("c1"))
                    put("uri", JsonPrimitive("https://www.openstreetmap.org/node/1"))
                    put("name", JsonPrimitive("Café Example"))
                    put("image", JsonPrimitive(image))
                    if (extra == "ok") put("status", JsonPrimitive("ok"))
                },
            )

        assertEquals(
            "https://cdn.example.ch/photo.jpg",
            parsePinakesCard(cardJson("  HTTPS://cdn.example.ch/photo.jpg  ")).image,
        )
        assertEquals(
            "https://cdn.example.ch:8443/photo.jpg",
            parsePinakesCard(cardJson("https://cdn.example.ch:8443/photo.jpg")).image,
        )

        for (bad in listOf(
            "http://cdn.example.ch/photo.jpg",
            "https://localhost/photo.jpg",
            "https://LOCALHOST/photo.jpg",
            "https://localhost./photo.jpg",
            "https://a.localhost/photo.jpg",
            "https://router/photo.jpg",
            "https://nas.local/photo.jpg",
            "https://host.internal/photo.jpg",
            "https://host.lan/photo.jpg",
            "https://host.home/photo.jpg",
            "https://1.0.0.127.in-addr.arpa/photo.jpg",
            "https://a.b\u3002localhost/photo.jpg",
            "https://a.b\uFF0Elocalhost/photo.jpg",
            "https://a.b\uFF61localhost/photo.jpg",
            "https://a%2Elocalhost/photo.jpg",
            "https://127.0.0.1/photo.jpg",
            "https://127.1/photo.jpg",
            "https://127.0.0.1./photo.jpg",
            "https://2130706433/photo.jpg",
            "https://0x7f.0x0.0x0.0x1/photo.jpg",
            "https://10.0.0.1/photo.jpg",
            "https://192.168.1.1:8443/photo.jpg",
            "https://[::1]/photo.jpg",
            "https://[::ffff:127.0.0.1]:8443/photo.jpg",
            "https://user@cdn.example.ch/photo.jpg",
            "https://cdn.example.ch\\evil/photo.jpg",
            "https:///photo.jpg",
            "https://cdn.example.ch/a b.jpg",
        )) {
            assertNull(parsePinakesCard(cardJson(bad)).image, bad)
        }

        val badLocal = cardJson("https://127.0.0.1/photo.jpg", extra = "ok")
        assertEquals("Café Example", parseKnownCard(badLocal)?.name)
        assertNull(parseKnownCard(badLocal)?.image)
        assertEquals("Café Example", parseResolvedCard(badLocal)?.name)
        assertNull(parseResolvedCard(badLocal)?.image)
        val batch = parsePinakesCards("""[${cardJson("https://127.0.0.1/photo.jpg")},${cardJson("https://cdn.example.ch/ok.jpg")}]""")
        assertEquals(listOf(null, "https://cdn.example.ch/ok.jpg"), batch.map { it.image })
    }

    @Test
    fun aGroupMemberKeepsTheSpellingsPeopleUsedAndTheyAreAskedOfNexus() {
        // Grossmünster's Wikidata card in a group with its OSM way (people referenced it under two spellings,
        // Pinakes' member refs) and its German Wikipedia page; a derived link's refs are never used.
        val json =
            """
            {"id":"6e15f1d4f2a4a66b1b0eb50140b135e5","uri":"https://www.wikidata.org/wiki/Q684948",
             "refs":["https://www.wikidata.org/wiki/Q684948"],"group":{"id":"d806da983aacde60b130fbf060cf1882","size":2},
             "also_on":[
              {"id":"9237006a33bf5c9f206c5d0b4d3bf233","uri":"https://www.openstreetmap.org/way/36916418","site":"OpenStreetMap",
               "refs":["https://www.openstreetmap.org/way/36916418","http://openstreetmap.org/way/36916418/"]},
              {"id":"aa00aa00aa00aa00aa00aa00aa00aa00","uri":"https://de.wikipedia.org/wiki/Grossm%C3%BCnster","site":"Wikipedia (de)",
               "refs":["https://de.wikipedia.org/wiki/Grossmünster"]},
              {"uri":"https://www.grossmuenster.ch/","site":"Official website","derived":true,"via":"wikidata",
               "refs":["https://grossmuenster.ch/"]}
             ]}
            """.trimIndent()
        val card = parsePinakesCard(json)
        val member = card.alsoOn.first { !it.derived }
        assertEquals(listOf("https://www.openstreetmap.org/way/36916418", "http://openstreetmap.org/way/36916418/"), member.refs)
        assertEquals(emptyList(), card.alsoOn.single { it.derived }.refs)

        val place = PlaceRef(uri = card.uri, name = null, point = null, osm = null, source = PlaceSource.Pinakes)
        assertEquals(
            listOf(
                "https://www.wikidata.org/wiki/Q684948",
                // The members' own links first, then their spellings; nothing of the derived website.
                "https://www.openstreetmap.org/way/36916418",
                "https://de.wikipedia.org/wiki/Grossm%C3%BCnster",
                "http://openstreetmap.org/way/36916418/",
                "https://de.wikipedia.org/wiki/Grossmünster",
            ),
            PlacePageController.placeLinks(place, card),
        )
    }

    @Test
    fun aCardKeepsTheLinksPeopleUsed() {
        val card = parsePinakesCard(read("pinakes-card-schober.json"))
        assertEquals("Stegengasse, 8001 Zürich", card.address)
        assertEquals(4, card.refs.size)
        assertTrue("https://www.openstreetmap.org/node/270803095/" in card.refs)
        assertEquals(3, card.collections)
    }

    @Test
    fun aLookupGivesTheCardsItKnowsInTheOrderAsked() {
        // Asked: Kunsthaus, OSM node 1 (unknown), Schober, Hauptbahnhof, Henrici.
        val cards = parsePinakesCards(read("pinakes-lookup-zurich.json"))
        assertEquals(listOf("Kunsthaus", "Conditorei schober", "Zürich Hauptbahnhof", "Henrici"), cards.map { it.name })
        assertTrue(cards.all { it.isPlace && it.point != null })
        // The other spellings of Schober's link people used.
        assertTrue("http://www.openstreetmap.org/node/270803095" in cards[1].refs)
        // A lookup's card is a short one: no address.
        assertNull(cards[0].address)
    }

    @Test
    fun aLinkPinakesReadOnDemandGivesItsCardOnlyWhenItCouldReadIt() {
        val card = parseResolvedCard(read("pinakes-resolve-cafe8.json"))!!
        assertEquals("Café 8", card.name)
        assertEquals("CafeOrCoffeeShop", card.type)
        assertEquals("Ohmstalerstrasse, 6247 Schötz", card.address)
        assertEquals(47.1704669, card.lat)
        // An element that no longer exists, and one Pinakes has not finished reading: nothing to show.
        assertNull(parseResolvedCard(read("pinakes-resolve-missing.json")))
        assertNull(parseResolvedCard(read("pinakes-resolve-cafe8.json").replace("\"status\": \"ok\"", "\"status\": \"pending\"")))
    }

    @Test
    fun aCardThatIsOnlyAFailedOrRunningReadNobodyReferencedIsNoCard() {
        // Pinakes keeps the reads it ran on demand: a card read finds this one afterwards, with nothing in it.
        val missing = read("pinakes-resolve-missing.json")
        assertNull(parseKnownCard(missing))
        assertNull(parseKnownCard(missing.replace("\"status\": \"missing\"", "\"status\": \"pending\"")))
        // People referenced it: its links and lists count, whatever Pinakes could read.
        val referenced = missing.replace("\"refs\": []", "\"refs\": [\"https://www.openstreetmap.org/node/3815076017/\"]")
        assertEquals(1, parseKnownCard(referenced)?.refs?.size)
        assertEquals("Conditorei schober", parseKnownCard(read("pinakes-card-schober.json"))?.name)
        // An older Pinakes sends no status.
        assertEquals("Café 8", parseKnownCard(read("pinakes-resolve-cafe8.json").replace("\"status\": \"ok\",", ""))?.name)
    }

    @Test
    fun osmDetailsFromTheCardFacts() {
        // Babu's Bakery's attributes as Pinakes stores them (its dump), the way the card's facts carry them.
        val details =
            OsmDetails.from(
                mapOf(
                    "opening_hours" to "Tu-Fr 07:30-17:00, Sa 08:30-18:00, Su 09:00-15:00; PH off",
                    "website" to "https://babus.ch/",
                    "wheelchair" to "no",
                    "phone" to "+41 44 251 54 54;+41 79 000 00 00",
                    "cuisine" to "coffee_shop;tea",
                    "payment:lightning" to "yes",
                    "diet:vegan" to "only",
                    "level" to "0",
                ),
            )!!
        assertEquals("https://babus.ch/", details.website)
        assertEquals(Wheelchair.No, details.wheelchair)
        assertEquals("+41 44 251 54 54", details.phone)
        assertEquals(listOf("Coffee shop", "Tea"), details.cuisine)
        assertEquals(listOf("Lightning"), details.bitcoin)
        assertEquals(Vegan.Only, details.vegan)
        assertEquals("Floor 0", details.level)
        assertEquals(Vegan.Yes, veganFromFacts("""{"diet:vegan":"yes"}"""))
        assertEquals(Vegan.Limited, veganFromFacts("""{"diet:vegan":"limited"}"""))
        assertNull(veganFromFacts("""{"diet:vegan":"no"}"""))
        assertNull(veganFromFacts("""["not a map"]"""))
        assertNull(veganFromFacts(null))
        assertNull(OsmDetails.from(emptyMap()))
        assertEquals("https://www.kunsthaus.ch", OsmDetails.webLink("www.kunsthaus.ch"))
        assertEquals("https://example.ch:8443/about", OsmDetails.webLink("example.ch:8443/about"))
        assertEquals("https://example.ch/Path", OsmDetails.webLink("HTTPS://example.ch/Path"))
        assertEquals("http://example.ch/", OsmDetails.webLink("HTTP://example.ch/"))
        assertEquals("https://localhost:8080/x", OsmDetails.webLink("localhost:8080/x"))
        assertNull(OsmDetails.webLink("tel:12345"))
        assertNull(OsmDetails.webLink("sms:12345"))
        assertNull(OsmDetails.webLink("javascript://x"))
        assertNull(OsmDetails.webLink("javascript:alert(1)"))
        assertNull(OsmDetails.webLink("mailto:info@cafe.ch"))
        assertNull(OsmDetails.webLink("info@cafe.ch"))
        assertNull(OsmDetails.webLink("https:///"))
        assertNull(OsmDetails.webLink("/relative/path"))
        assertTrue(hasBitcoinFromFacts("""{"currency:XBT":"yes"}"""))
        assertTrue(hasBitcoinFromFacts("""{"payment:lightning":"yes"}"""))
        assertTrue(hasBitcoinFromFacts("""{"payment:lightning_contactless":"yes"}"""))
        assertTrue(hasBitcoinFromFacts("""{"payment:onchain":"yes"}"""))
        assertFalse(hasBitcoinFromFacts("""{"payment:lightning":"no"}"""))
        assertFalse(hasBitcoinFromFacts("""["not a map"]"""))
        assertFalse(hasBitcoinFromFacts(null))
    }

    @Test
    fun nexusViewsMergeIntoTags() {
        val views = parseNexusResourceViews(read("nexus-by-ids-zurich.json"))
        assertEquals(4, views.size)
        val schober = views.single { it.uri == "https://www.openstreetmap.org/node/270803095" }
        assertEquals(1, schober.replies)
        assertEquals(2, schober.embeds)
        val social = mergeResourceViews(listOf(schober))
        assertEquals(listOf("coffee", "cake", "rtiafter", "zurich"), social.tags.map { it.label })
        assertEquals(3, social.tags[0].count)
        assertEquals(3, social.tags[0].taggers.size)
        assertFalse(social.tags.any { it.mine })
    }

    @Test
    fun aTaggerOnTwoLinksOfAPlaceCountsOnce() {
        val a = ResourceView("a", "https://www.openstreetmap.org/node/1", listOf(ViewTag("coffee", listOf("p1", "p2"), 2, null)), 1, 0)
        val b =
            ResourceView(
                "b",
                "https://maps.app.goo.gl/x",
                listOf(ViewTag("coffee", listOf("p2", "p3"), 7, "pubky://p2/pub/social/v1/tags/X"), ViewTag("cake", listOf("p3"), 1, null)),
                2,
                1,
            )
        val social = mergeResourceViews(listOf(a, b))
        val coffee = social.tags.single { it.label == "coffee" }
        assertEquals(listOf("p1", "p2", "p3"), coffee.taggers)
        // 2 + 7 counted, p2 listed on both.
        assertEquals(8, coffee.count)
        assertTrue(coffee.mine)
        assertEquals(listOf("a", "b"), social.resourceIds)
        assertEquals(3, social.replyCount)
        assertEquals(1, social.embedCount)
    }

    @Test
    fun repliesEmbedsAndWhatIsNotAPost() {
        val replies = parseNexusPosts(read("nexus-replies-schober.json"), PlaceFixtures.NEXUS)
        assertEquals(1, replies.size)
        assertEquals("note", replies[0].kind)
        assertTrue(replies[0].content.startsWith("Test data (pinakes-test, staging): reply"))
        assertEquals(2, parseNexusPosts(read("nexus-embeds-schober.json"), PlaceFixtures.NEXUS).size)
        // The Kunsthaus' only reply is a rating (social specs 1.1, not shown yet).
        assertEquals(emptyList(), parseNexusPosts(read("nexus-replies-kunsthaus.json"), PlaceFixtures.NEXUS))
    }

    @Test
    fun duplicateImageAttachmentsAreRemovedPerPost() {
        val file = "pubky://${PlaceFixtures.TESTER}/pub/social/v1/files/0035ZRTMYFEZ2.jpg"
        val json =
            """[{"details":{"uri":"pubky://${PlaceFixtures.TESTER}/pub/social/v1/posts/1","author":"${PlaceFixtures.TESTER}","kind":"image","content":"Same photo twice","indexed_at":1000,"attachments":["$file","$file"],"deleted":false}}]"""
        val parsed = parseNexusPosts(json, PlaceFixtures.NEXUS).single()
        assertEquals(
            listOf("${PlaceFixtures.NEXUS}/v1/static/files/${PlaceFixtures.TESTER}/0035ZRTMYFEZ2.jpg/main"),
            parsed.images.map { it.url },
        )
    }

    @Test
    fun imageAttachmentsBecomeNexusFileUrls() {
        // No image post about a place is on the development Nexus yet: the attachment form of the specs.
        val photo = nexusImage("pubky://${PlaceFixtures.TESTER}/pub/social/v1/files/0035ZRTMYFEZ2.jpg", "${PlaceFixtures.NEXUS}/")!!
        assertEquals("${PlaceFixtures.NEXUS}/v1/static/files/${PlaceFixtures.TESTER}/0035ZRTMYFEZ2.jpg/main", photo.url)
        assertEquals("${PlaceFixtures.NEXUS}/v1/static/files/${PlaceFixtures.TESTER}/0035ZRTMYFEZ2.jpg/feed", photo.thumbnailUrl)
        assertEquals(PlaceFixtures.TESTER, photo.author)
        assertNull(nexusImage("pubky://${PlaceFixtures.TESTER}/pub/social/v1/files/0035ZRTMYFEZ2.pdf", PlaceFixtures.NEXUS))
        assertNull(nexusImage("https://example.org/a.jpg", PlaceFixtures.NEXUS))
    }

    @Test
    fun people() {
        val people = parseNexusUsers(read("nexus-users.json"), PlaceFixtures.NEXUS)
        assertEquals(6, people.size)
        assertEquals("Pinakes Test 10", people.single { it.id == PlaceFixtures.TESTER }.name)
        // None of the test accounts has a picture; none is followed without a viewer.
        assertTrue(people.all { it.avatarUrl == null && !it.followed })
    }

    @Test
    fun placesInAnArea() {
        val page = parseMapPlaces(read("pinakes-bbox-zurich.json"))
        assertEquals(11, page.places.size)
        assertNull(page.cursor)
        val schober = page.places.single { it.uri == "https://www.openstreetmap.org/node/270803095" }
        assertEquals("Conditorei schober", schober.name)
        assertEquals("CafeOrCoffeeShop", schober.type)
        // With its ancestors, which give its kind (PubkyPois).
        assertEquals(listOf("Thing", "Organization", "Place", "LocalBusiness", "FoodEstablishment", "CafeOrCoffeeShop"), schober.typePath)
        // The other spellings people referenced, for asking Nexus about all of them.
        assertEquals(
            listOf(
                "https://www.openstreetmap.org/node/270803095",
                "http://www.openstreetmap.org/node/270803095",
                "https://openstreetmap.org/node/270803095",
                "https://www.openstreetmap.org/node/270803095/",
            ),
            page.refs[schober.uri],
        )
    }

    @Test
    fun anEventCardSaysWhenWhereAndHowItStands() {
        val card = parsePinakesCard(read("pinakes-card-meetup-event.json"))
        val event = card.event!!
        assertEquals(Instant.parse("2027-01-06T18:00:00Z").toEpochMilliseconds(), event.startMillis)
        assertEquals(Instant.parse("2027-01-06T21:00:00Z").toEpochMilliseconds(), event.endMillis)
        assertFalse(event.allDay)
        assertEquals("Europe/Zurich", event.zone)
        assertEquals(EventStatus.Scheduled, event.status)
        assertEquals("Löwenstrasse 64", event.venue)
        assertEquals(
            EventOrganizer("Bitcoin Switzerland 🇨🇭", "https://www.meetup.com/bitcoin-meetup-switzerland/"),
            event.organizer,
        )
        assertNull(card.address, "an event's venue is no postal address")
        assertNull(parsePinakesCard(read("pinakes-card-kunsthaus.json")).event, "a place's card has no event")
    }

    @Test
    fun anEventsOrganizerIsKeptOnlyWithNameOrWebLink() {
        fun event(fields: String) =
            parsePinakesCard(
                """{"id": "e", "uri": "https://lu.ma/e", "type": "Event", "type_path": ["Thing", "Event"],
                "start": "2026-12-19T18:00:00Z" $fields}""",
            ).event!!

        assertEquals(
            EventOrganizer("GDG Cloud Zürich", "https://luma.com/gdgzrh"),
            event(""", "organizer": {"name": " GDG Cloud Zürich ", "url": "https://luma.com/gdgzrh"}""").organizer,
        )
        assertEquals(
            EventOrganizer("GDG Cloud Zürich", null),
            event(""", "organizer": {"name": "GDG Cloud Zürich", "url": "javascript:alert(1)"}""").organizer,
            "non-web links are dropped",
        )
        assertEquals(
            EventOrganizer("GDG Cloud Zürich", null),
            event(""", "organizer": {"name": "GDG Cloud Zürich", "url": "pubkyauth://relay"}""").organizer,
            "pubkyauth links are dropped",
        )
        assertEquals(
            EventOrganizer("GDG Cloud Zürich", null),
            event(""", "organizer": {"name": "GDG Cloud Zürich"}""").organizer,
        )
        assertEquals(
            EventOrganizer(null, "https://luma.com/gdgzrh"),
            event(""", "organizer": {"name": "  ", "url": "https://luma.com/gdgzrh"}""").organizer,
        )
        assertNull(event(""", "organizer": {"name": "  ", "url": "intent://x"}""").organizer)
        assertNull(event("").organizer)
        val nonEvent =
            """{"id": "p", "uri": "https://example.org/p", "type": "Place", "start": "2026-12-19T18:00:00Z",
            "organizer": {"name": "Not an event", "url": "https://example.org"}}"""
        assertNull(parsePinakesCard(nonEvent).event, "non-event cards ignore organizer")
    }

    @Test
    fun aCachedEventSnapshotWithoutOrganizerStillReads() {
        val legacySnapshot =
            """{
            "uri": "https://www.meetup.com/e",
            "card": {
                "id": "e",
                "uri": "https://www.meetup.com/e",
                "name": "Meetup",
                "type": "Event",
                "category": null,
                "address": null,
                "lat": 47.37,
                "lon": 8.54,
                "description": null,
                "image": null,
                "credits": [],
                "attribution": null,
                "alsoOn": [],
                "refs": ["https://www.meetup.com/e"],
                "collections": 0,
                "facts": {},
                "event": {"startMillis": 1795629600000}
            },
            "savedAt": 1000
        }"""
        val snapshot = SearchJson.decodeFromString(PlaceSnapshot.serializer(), legacySnapshot)
        val event = snapshot.card?.event!!
        assertEquals(1_795_629_600_000L, event.startMillis)
        assertNull(event.organizer)
    }

    @Test
    fun anEventsStatusDaysAndZone() {
        fun event(fields: String) =
            parsePinakesCard(
                """{"id": "e", "uri": "https://lu.ma/e", "type": "MusicEvent", "type_path": ["Thing", "Event", "MusicEvent"],
                "start": "2026-12-19T00:00:00+01:00" $fields}""",
            ).event

        assertEquals(EventStatus.Cancelled, event(""", "event_status": "cancelled"""")?.status)
        assertEquals(EventStatus.Postponed, event(""", "event_status": "postponed"""")?.status)
        assertEquals(EventStatus.MovedOnline, event(""", "event_status": "moved_online"""")?.status)
        assertEquals(EventStatus.Scheduled, event(""", "event_status": "rescheduled"""")?.status, "its times are the new ones")
        assertEquals(EventStatus.Scheduled, event("")?.status)
        assertTrue(event(""", "all_day": true""")!!.allDay)
        assertNull(event(""", "tz": "Mars/Olympus"""")?.zone, "a zone the phone does not know")
        assertNull(event(""", "venue": {"name": "  "}""")?.venue)
        assertEquals(Instant.parse("2026-12-18T23:00:00Z").toEpochMilliseconds(), event("")?.startMillis)
        val noStart = """{"id": "e", "uri": "https://lu.ma/e", "type": "Event", "type_path": ["Thing", "Event"], "start": "soon"}"""
        assertNull(parsePinakesCard(noStart).event, "a start Pinakes could not read")
        val place = """{"id": "p", "uri": "https://lu.ma/p", "type": "Place", "start": "2026-12-19T00:00:00Z"}"""
        assertNull(parsePinakesCard(place).event, "only an event's card")
    }

    @Test
    fun batchParsersSkipMalformedElementsAndRejectOutOfRangeCardPoint() {
        val badPointCard =
            parsePinakesCard(
                """{"id":"c1","uri":"https://www.openstreetmap.org/node/1","name":"Bad","point":{"lat":95.0,"lon":200.0}}""",
            )
        assertNull(badPointCard.lat)
        assertNull(badPointCard.lon)
        assertNull(badPointCard.point)

        val cards =
            parsePinakesCards(
                """[
                    null,
                    {"uri":"https://example.org/missing-id"},
                    {"id":"ok","uri":"https://www.openstreetmap.org/node/2","name":"Valid Cafe","point":{"lat":47.37,"lon":8.54}}
                ]""",
            )
        assertEquals(listOf("ok"), cards.map { it.id })

        val views =
            parseNexusResourceViews(
                """[
                    null,
                    {"tags":[]},
                    {"details":{"id":"r1","uri":"https://www.openstreetmap.org/node/2"},"tags":[],"replies_count":1,"embeds_count":0}
                ]""",
            )
        assertEquals(listOf("r1"), views.map { it.id })

        val posts =
            parseNexusPosts(
                """[
                    null,
                    {"details":{"kind":"note"}},
                    {"details":{"uri":"pubky://${PlaceFixtures.TESTER}/pub/social/v1/posts/1","author":"${PlaceFixtures.TESTER}","kind":"note","content":"Hello","indexed_at":1000,"deleted":false}}
                ]""",
                PlaceFixtures.NEXUS,
            )
        assertEquals(listOf("Hello"), posts.map { it.content })

        val users =
            parseNexusUsers(
                """[
                    null,
                    {"unexpected":true},
                    {"details":{"id":"${PlaceFixtures.TESTER}","name":"Alice","deleted":false}}
                ]""",
                PlaceFixtures.NEXUS,
            )
        assertEquals(listOf("Alice"), users.map { it.name })

        val mapPage =
            parseMapPlaces(
                """{
                    "items":[
                        null,
                        {"name":"Missing URI"},
                        {"id":"m1","uri":"https://www.openstreetmap.org/node/3","name":"Good Place","point":{"lat":47.38,"lon":8.55}}
                    ],
                    "cursor":"next-1"
                }""",
            )
        assertEquals(listOf("Good Place"), mapPage.places.map { it.name })
        assertEquals("next-1", mapPage.cursor)

        assertFailsWith<IllegalArgumentException> { parsePinakesCards("""{"error":"bad"}""") }
        assertFailsWith<IllegalArgumentException> { parseNexusResourceViews("""{"error":"bad"}""") }
        assertFailsWith<IllegalArgumentException> { parseNexusPosts("""{"error":"bad"}""", PlaceFixtures.NEXUS) }
        assertFailsWith<IllegalArgumentException> { parseNexusUsers("""{"error":"bad"}""", PlaceFixtures.NEXUS) }
        assertFailsWith<IllegalArgumentException> { parseMapPlaces("""{"error":"bad"}""") }
        assertFailsWith<IllegalArgumentException> { parseMapPlaces("""[]""") }
    }

    @Test
    fun batchParsersFailWhenNoElementCanBeReadSoTheNextServerIsAsked() {
        assertFailsWith<IllegalArgumentException> { parsePinakesCards("""[{"other":1}]""") }
        assertFailsWith<IllegalArgumentException> { parseNexusResourceViews("""[null,{"other":1}]""") }
        assertFailsWith<IllegalArgumentException> { parseNexusPosts("""[{"other":1}]""", PlaceFixtures.NEXUS) }
        assertFailsWith<IllegalArgumentException> { parseNexusUsers("""[{"other":1}]""", PlaceFixtures.NEXUS) }
        assertFailsWith<IllegalArgumentException> { parseMapPlaces("""{"items":[{"other":1}]}""") }
        assertEquals(emptyList(), parsePinakesCards("[]"))
        assertEquals(emptyList(), parseNexusResourceViews("[]"))
        assertEquals(emptyList(), parseMapPlaces("""{"items":[]}""").places)
    }
}
