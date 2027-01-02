package to.pubky.maps.config

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsCodecTest {
    private val codec = SettingsCodec()

    private val edited =
        assertAdded(AppSettings().withServerAdded(Service.MapStyleLight, "https://tiles.example.org/style.json", "Mine"))
            .withServerMoved(Service.MapStyleLight, "https://tiles.example.org/style.json", -2)
            .withServerRemoved(Service.PkarrRelay, "https://pkarr.pubky.org")
            .withStorage(DataKind.CheckIns, StorageChoice.Public)
            .withOpenIn(OpenInApp.Waze, false)
            .withLookUp(LookUpSite.Tripadvisor, false)
            .copy(
                mushroomPickingBans = false,
                cameraRulesByCountry = false,
                hazardSpeedCameras = false,
                hazardPolice = false,
                cameraWarnings = false,
                voiceGuidance = false,
                streetPhotosLayer = true,
                theme = ThemeChoice.Dark,
                typedPosts = true,
            ).copy(regionsWifiOnly = false, regionsOnRemovable = true)
            .copy(mapType = MapType.Satellite)
            .withDetail(MapDetail.Hiking, true)
            .withDetail(MapDetail.PubkyPlaces, false)

    private fun assertAdded(result: AppSettings.AddServerResult) = (result as AppSettings.AddServerResult.Added).settings

    @Test
    fun everySettingSurvivesARoundTrip() {
        assertEquals(edited, codec.decode(codec.encode(edited)))
        assertEquals(AppSettings(), codec.decode(codec.encode(AppSettings())))
    }

    @Test
    fun satelliteServerListEditsKeepShortChipCreditsAcrossRoundTrip() {
        val reordered = AppSettings().withServerMoved(Service.Satellite, ServerDefaults.USGS_URL, -1)
        val roundTripped = codec.decode(codec.encode(reordered))
        val sentinel = roundTripped.servers[Service.Satellite].single { it.url == ServerDefaults.SENTINEL2_URL }
        val usgs = roundTripped.servers[Service.Satellite].single { it.url == ServerDefaults.USGS_URL }
        assertEquals("Sentinel-2 by EOX", sentinel.attribution.single().chipLabel)
        assertEquals("USGS", usgs.attribution.single().chipLabel)
    }

    @Test
    fun satelliteServerListStoredWithoutChipLabelTakesBuiltInChipCredits() {
        val reordered = AppSettings().withServerMoved(Service.Satellite, ServerDefaults.USGS_URL, -1)
        val storedWithoutChipLabel =
            codec
                .encode(reordered)
                .replace(Regex(""",?\s*"chipLabel":\s*"[^"]*""""), "")
        assertFalse("chipLabel" in storedWithoutChipLabel, storedWithoutChipLabel)

        val decoded = codec.decode(storedWithoutChipLabel)
        val sentinel = decoded.servers[Service.Satellite].single { it.url == ServerDefaults.SENTINEL2_URL }
        val usgs = decoded.servers[Service.Satellite].single { it.url == ServerDefaults.USGS_URL }
        assertEquals("Sentinel-2 by EOX", sentinel.attribution.single().chipLabel)
        assertEquals("USGS", usgs.attribution.single().chipLabel)

        val movedBack = decoded.withServerMoved(Service.Satellite, ServerDefaults.USGS_URL, 1)
        assertTrue(movedBack.isDefaultServerList(Service.Satellite))
        assertEquals(AppSettings(), movedBack)
    }

    @Test
    fun theFileNamesItsSchemaVersionAndOnlyHoldsChanges() {
        val text = codec.encode(AppSettings().withOpenIn(OpenInApp.Waze, false))

        assertTrue("\"schemaVersion\": $SETTINGS_SCHEMA_VERSION" in text, text)
        assertTrue("\"waze\": false" in text, text)
        assertFalse("photon" in text, text)
    }

    @Test
    fun settingsEqualToTheDefaultsAreNotWritten() {
        val text = codec.encode(AppSettings().withOpenIn(OpenInApp.Waze, false).withOpenIn(OpenInApp.Waze, true))

        assertFalse("waze" in text, text)
        assertFalse("mushroomPickingBans" in text, text)
        assertFalse("cameraRulesByCountry" in text, text)
        assertFalse("cameraWarnings" in text, text)
        assertFalse("followLocalRules" in text, text)
        assertFalse("hazardSpeedCameras" in text, text)
        assertFalse("hazardPolice" in text, text)
        assertTrue("\"hazardSpeedCameras\": false" in codec.encode(AppSettings(hazardSpeedCameras = false)))
        assertTrue("\"hazardPolice\": false" in codec.encode(AppSettings(hazardPolice = false)))
        // On by default (a feature with a legal side has its own switch, default on).
        assertTrue(codec.decode("{}").hazardSpeedCameras)
        assertTrue(codec.decode("{}").hazardPolice)
        assertFalse(codec.decode("""{"hazardSpeedCameras": false}""").hazardSpeedCameras)
        assertTrue(codec.decode("""{"hazardSpeedCameras": false}""").hazardPolice)
        assertTrue("\"mushroomPickingBans\": false" in codec.encode(AppSettings(mushroomPickingBans = false)))
        assertTrue("\"cameraRulesByCountry\": false" in codec.encode(AppSettings(cameraRulesByCountry = false)))
        assertTrue("\"cameraWarnings\": false" in codec.encode(AppSettings(cameraWarnings = false)))
        assertFalse("guidanceOnLockScreen" in text, text)
        assertTrue("\"guidanceOnLockScreen\": false" in codec.encode(AppSettings(guidanceOnLockScreen = false)))
        assertEquals(false, codec.decode("""{"guidanceOnLockScreen": false}""").guidanceOnLockScreen)
        assertEquals(true, codec.decode("{}").guidanceOnLockScreen)
        assertFalse("voiceGuidance" in text, text)
        assertTrue("\"voiceGuidance\": false" in codec.encode(AppSettings(voiceGuidance = false)))
        assertFalse("streetPhotosLayer" in text, text)
        assertTrue("\"streetPhotosLayer\": true" in codec.encode(AppSettings(streetPhotosLayer = true)))
        assertFalse("theme" in text, text)
        assertTrue("\"theme\": \"light\"" in codec.encode(AppSettings(theme = ThemeChoice.Light)))
        assertFalse("distance" in text, text)
        assertTrue("\"distance\": \"miles\"" in codec.encode(AppSettings(distance = DistanceChoice.Miles)))
        assertEquals(
            DistanceChoice.Kilometres,
            codec.decode(codec.encode(AppSettings(distance = DistanceChoice.Kilometres))).distance,
        )
    }

    @Test
    fun distanceFollowsAutomaticUntilPicked() {
        assertEquals(DistanceChoice.Automatic, codec.decode("{}").distance)
        assertEquals(DistanceChoice.Automatic, codec.decode("""{"schemaVersion": 1}""").distance)
        assertEquals(
            DistanceChoice.Kilometres,
            codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "distance": "kilometres"}""").distance,
        )
        assertEquals(DistanceChoice.Miles, codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "distance": "miles"}""").distance)
        val later = codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "distance": "leagues", "voiceGuidance": false}""")
        assertEquals(DistanceChoice.Automatic, later.distance)
        assertFalse(later.voiceGuidance)
    }

    @Test
    fun theThemeFollowsThePhoneUntilTheUserPicksOne() {
        assertEquals(ThemeChoice.System, codec.decode("{}").theme)
        assertEquals(ThemeChoice.Light, codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "theme": "light"}""").theme)
        assertEquals(ThemeChoice.Dark, codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "theme": "dark"}""").theme)
        // A theme a later version added reads as the phone's, and the rest of the file is kept.
        val later = codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "theme": "sepia", "voiceGuidance": false}""")
        assertEquals(ThemeChoice.System, later.theme)
        assertFalse(later.voiceGuidance)
    }

    @Test
    fun theStreetPhotoLayerIsOffUntilTheUserTurnsItOn() {
        assertFalse(codec.decode("{}").streetPhotosLayer)
        assertTrue(codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "streetPhotosLayer": true}""").streetPhotosLayer)
    }

    @Test
    fun zoomButtonsAreOffUntilTheUserTurnsThemOnAndTheFileIsAsBeforeWhileOff() {
        assertFalse(codec.decode("{}").zoomButtons)
        assertFalse("zoomButtons" in codec.encode(AppSettings()), "off: no new member in the file")
        assertTrue("\"zoomButtons\": true" in codec.encode(AppSettings(zoomButtons = true)))
        assertTrue(codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "zoomButtons": true}""").zoomButtons)
    }

    @Test
    fun typedPostsAreOffUntilTheUserTurnsThemOnAndTheFileIsAsBeforeWhileOff() {
        assertFalse(codec.decode("{}").typedPosts)
        assertFalse("typedPosts" in codec.encode(AppSettings()), "off: no new member in the file")
        assertTrue("\"typedPosts\": true" in codec.encode(AppSettings(typedPosts = true)))
        assertTrue(codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "typedPosts": true}""").typedPosts)
        assertFalse(AppSettings.afterLostFile().typedPosts, "a lost file never turns an experiment on")
    }

    @Test
    fun regionsWaitForWifiAndStayInternalUntilTheUserSaysOtherwise() {
        val defaults = codec.decode("{}")
        assertTrue(defaults.regionsWifiOnly)
        assertFalse(defaults.regionsOnRemovable)
        val text = codec.encode(AppSettings())
        assertFalse("regions" in text, text)
        val changed = codec.decode(codec.encode(AppSettings(regionsWifiOnly = false, regionsOnRemovable = true)))
        assertFalse(changed.regionsWifiOnly)
        assertTrue(changed.regionsOnRemovable)
    }

    @Test
    fun theRegionListIsAServerListWithTheReleasesManifestFirst() {
        assertEquals(
            listOf("https://github.com/gillohner/pubky-maps-regions/releases/latest/download/regions.json"),
            AppSettings().servers[Service.Regions].map { it.url },
        )
    }

    @Test
    fun guidanceSpeaksUntilTheUserSwitchesItOff() {
        assertTrue(codec.decode("{}").voiceGuidance)
        assertFalse(codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "voiceGuidance": false}""").voiceGuidance)
    }

    @Test
    fun aStorageChoiceTheKindDoesNotOfferBecomesItsMostPrivateOne() {
        val settings =
            codec.decode(
                """{ "storage": { "saved_places": "public", "lists": "elsewhere", "photo_locations": "homeserver_private" } }""",
            )

        assertEquals(StorageChoice.PhoneOnly, settings.storage(DataKind.SavedPlaces))
        assertEquals(StorageChoice.PhoneOnly, settings.storage(DataKind.Lists))
        assertEquals(StorageChoice.PhoneOnly, settings.storage(DataKind.PhotoLocations))
    }

    @Test
    fun creditLinksThatAreNotServerAddressesAreDropped() {
        val text =
            """{ "servers": { "map_style_dark": [{ "name": "Own", "url": "https://tiles.example.org/dark.json",
            "attribution": [{ "label": "Own", "url": "javascript:alert(1)" }, { "label": "OSM", "url": "https://www.openstreetmap.org/copyright" }] }] } }"""

        val credits =
            codec
                .decode(text)
                .servers[Service.MapStyleDark]
                .single()
                .attribution

        assertEquals(listOf(AttributionLink("OSM", "https://www.openstreetmap.org/copyright")), credits)
    }

    @Test
    fun aMigrationThatFailsMakesTheFileUnreadableInsteadOfCrashing() {
        val v2 = SettingsCodec(schemaVersion = 2, migrations = mapOf(1 to SettingsMigration { error("unexpected file") }))

        assertFailsWith<UnreadableSettingsException> { v2.decode("{}") }
    }

    @Test
    fun anEmptyDocumentGivesTheDefaults() {
        assertEquals(AppSettings(), codec.decode("{}"))
    }

    @Test
    fun aFileFromANewerVersionKeepsWhatThisVersionUnderstands() {
        val newer =
            """
            {
              "schemaVersion": 7,
              "servers": {
                "photon": [{ "name": "Own", "url": "https://photon.example.org", "weight": 3 }],
                "routing": [{ "url": "https://valhalla.example.org" }]
              },
              "storage": { "lists": "public", "voice_notes": "public" },
              "openIn": { "waze": false, "magic_earth": true },
              "lookUp": { "booking_com": false, "unknown_site": false },
              "mushroomPickingBans": false,
              "theme": "sepia"
            }
            """.trimIndent()

        val settings = codec.decode(newer)

        assertEquals(listOf(ServerEntry("Own", "https://photon.example.org")), settings.servers[Service.Photon])
        assertEquals(StorageChoice.Public, settings.storage(DataKind.Lists))
        assertFalse(settings.isOpenInEnabled(OpenInApp.Waze))
        assertFalse(settings.isLookUpEnabled(LookUpSite.BookingCom))
        assertTrue(settings.isLookUpEnabled(LookUpSite.Tripadvisor))
        assertFalse(settings.mushroomPickingBans)
        assertEquals(setOf(Service.Photon), settings.serverOverrides.keys)
    }

    @Test
    fun invalidEntriesFallBackToTheDefaults() {
        val text =
            """
            {
              "schemaVersion": 1,
              "servers": {
                "nexus": [{ "url": "http://nexus.example.org" }, { "url": "not a url" }],
                "photon": [{ "url": "https://photon.example.org/" }, { "url": "https://PHOTON.example.org" }, { "url": "https://b.example" }]
              },
              "storage": { "location_history": "public", "check_ins": "somewhere" }
            }
            """.trimIndent()

        val settings = codec.decode(text)

        assertTrue(settings.isDefaultServerList(Service.Nexus))
        assertEquals(listOf("https://photon.example.org", "https://b.example"), settings.servers[Service.Photon].map { it.url })
        assertEquals("photon.example.org", settings.servers[Service.Photon].first().name)
        assertEquals(StorageChoice.PhoneOnly, settings.storage(DataKind.LocationHistory))
        assertEquals(StorageChoice.PhoneOnly, settings.storage(DataKind.CheckIns))
    }

    @Test
    fun anUnreadableFileIsReported() {
        for (text in listOf("", "not json", "[]", "{\"servers\": \"photon\"}", "{\"schemaVersion\": \"one\"")) {
            assertFailsWith<UnreadableSettingsException>(text) { codec.decode(text) }
        }
    }

    @Test
    fun version1FollowLocalRulesMigratesToMushroomPickingBansOnly() {
        val migratedOff = codec.decode("""{ "schemaVersion": 1, "followLocalRules": false }""")
        assertFalse(migratedOff.mushroomPickingBans)
        val reencodedOff = codec.encode(migratedOff)
        assertTrue("\"schemaVersion\": $SETTINGS_SCHEMA_VERSION" in reencodedOff, reencodedOff)
        assertTrue("\"mushroomPickingBans\": false" in reencodedOff, reencodedOff)
        assertFalse("followLocalRules" in reencodedOff, reencodedOff)

        val migratedOn = codec.decode("""{ "schemaVersion": 1, "followLocalRules": true }""")
        assertTrue(migratedOn.mushroomPickingBans)
        val reencodedOn = codec.encode(migratedOn)
        assertFalse("followLocalRules" in reencodedOn, reencodedOn)
        assertFalse("mushroomPickingBans" in reencodedOn, reencodedOn)

        val explicitWins = codec.decode("""{ "schemaVersion": 1, "followLocalRules": false, "mushroomPickingBans": true }""")
        assertTrue(explicitWins.mushroomPickingBans)
    }

    @Test
    fun olderFilesAreMigratedOneVersionAtATime() {
        // A future version 3 that renamed "follow_local_rules" (version 1) to "mushroomPickingBans" in
        // version 2, and "open_in" to "openIn" in version 3.
        val steps = mutableListOf<Int>()
        val migrations =
            mapOf(
                1 to
                    SettingsMigration { doc ->
                        steps +=
                            doc
                                .getValue("schemaVersion")
                                .jsonPrimitive.content
                                .toInt()
                        JsonObject(doc - "follow_local_rules" + ("mushroomPickingBans" to doc.getValue("follow_local_rules")))
                    },
                2 to
                    SettingsMigration { doc ->
                        steps +=
                            doc
                                .getValue("schemaVersion")
                                .jsonPrimitive.content
                                .toInt()
                        JsonObject(doc - "open_in" + ("openIn" to doc.getValue("open_in")))
                    },
            )
        val v3 = SettingsCodec(schemaVersion = 3, migrations = migrations)
        val v1File = """{ "schemaVersion": 1, "follow_local_rules": false, "open_in": { "osmand": false } }"""

        val settings = v3.decode(v1File)

        assertEquals(listOf(1, 2), steps)
        assertFalse(settings.mushroomPickingBans)
        assertFalse(settings.isOpenInEnabled(OpenInApp.OsmAnd))
        assertTrue("\"schemaVersion\": 3" in v3.encode(settings))
    }

    @Test
    fun aFileWithoutAVersionIsReadAsTheFirstVersion() {
        val v2 =
            SettingsCodec(
                schemaVersion = 2,
                migrations = mapOf(1 to SettingsMigration { JsonObject(it + ("mushroomPickingBans" to JsonPrimitive(false))) }),
            )

        assertFalse(v2.decode("{}").mushroomPickingBans)
    }

    @Test
    fun aMissingMigrationMakesTheFileUnreadable() {
        val v2 = SettingsCodec(schemaVersion = 2, migrations = emptyMap())

        assertFailsWith<UnreadableSettingsException> { v2.decode("""{ "schemaVersion": 1 }""") }
    }

    @Test
    fun reorderedBuiltInRasterServersKeepTheirTileSpecsAcrossPersistence() {
        val awsFirst = AppSettings().withServerMoved(Service.Terrain, ServerDefaults.lists[Service.Terrain].last().url, -1)
        val restored = codec.decode(codec.encode(awsFirst))
        assertEquals(awsFirst, restored)
        assertEquals(ServerDefaults.lists[Service.Terrain].reversed(), restored.servers[Service.Terrain])
        // Moving the server back clears the override cleanly because tile specs matched ServerDefaults.
        val movedBack = restored.withServerMoved(Service.Terrain, ServerDefaults.lists[Service.Terrain].first().url, -1)
        assertTrue(movedBack.isDefaultServerList(Service.Terrain))
        assertEquals(AppSettings(), movedBack)
        // A persisted override whose entries match the new default order drops the override on decode.
        val legacyMatchingOverride =
            AppSettings(serverOverrides = mapOf(Service.Terrain to ServerDefaults.lists[Service.Terrain]))
        val decodedDefault = codec.decode(codec.encode(legacyMatchingOverride))
        assertTrue(decodedDefault.isDefaultServerList(Service.Terrain))
        assertEquals(AppSettings(), decodedDefault)
    }

    @Test
    fun departuresServersKeepTheirApiTypeAndUpgradeLegacySettingsSafely() {
        val custom =
            (
                AppSettings().withServerAdded(
                    Service.Departures,
                    "https://motis.example.org",
                    "Custom MOTIS",
                    DeparturesApi.Motis,
                ) as AppSettings.AddServerResult.Added
            ).settings
                .withServerMovedTo(Service.Departures, "https://api.transitous.org", 0)
        val roundTripped = codec.decode(codec.encode(custom))
        assertEquals(custom, roundTripped)
        assertEquals(
            listOf(DeparturesApi.Motis, DeparturesApi.TransportApi, DeparturesApi.Motis),
            roundTripped.servers[Service.Departures].map { it.departuresApi },
        )

        val legacyJson =
            """{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "servers": {"departures": [{"name": "Transport", "url": "https://transport.opendata.ch"}, {"name": "Custom", "url": "https://custom.example.org"}]}}"""
        val upgraded = codec.decode(legacyJson)
        assertEquals(
            listOf(DeparturesApi.TransportApi, DeparturesApi.TransportApi),
            upgraded.servers[Service.Departures].map { it.departuresApi },
        )
    }

    @Test
    fun osmServersKeepBuiltInAndCustomOAuthClientIdsAcrossRoundTrip() {
        val withDev =
            (
                AppSettings().withServerAdded(
                    Service.OsmApi,
                    ServerDefaults.OSM_DEV_SERVER_URL,
                    "OSM Dev",
                ) as AppSettings.AddServerResult.Added
            ).settings
        val withCustom =
            (
                withDev.withServerAdded(
                    Service.OsmApi,
                    "https://osm.example.org",
                    "Custom OSM",
                    oauthClientId = "custom-client-id",
                ) as AppSettings.AddServerResult.Added
            ).settings
        val roundTripped = codec.decode(codec.encode(withCustom))
        assertEquals(withCustom, roundTripped)
        assertEquals(
            listOf(ServerDefaults.OSM_LIVE_CLIENT_ID, ServerDefaults.OSM_DEV_CLIENT_ID, "custom-client-id"),
            roundTripped.servers[Service.OsmApi].map { it.oauthClientId },
        )
    }

    @Test
    fun vehicleProfileIsOmittedWhenDefaultAndSanitizedAcrossRoundTrip() {
        assertFalse("vehicle" in codec.encode(AppSettings()), "default vehicle adds nothing to the file")
        val configured =
            AppSettings(
                vehicle =
                    VehicleProfile(
                        kind = VehicleKind.Motorhome,
                        heightMeters = 3.2,
                        widthMeters = 2.3,
                        lengthMeters = 7.4,
                        weightTonnes = 3.5,
                        fuelOrPlug = "socket:type2_combo",
                        avoidTolls = true,
                        avoidFerries = true,
                        avoidMotorways = false,
                        emissionClass = EmissionClass.Euro4,
                        firstRegistrationYear = 2008,
                        particleFilter = true,
                        registrationCountry = "DE",
                        germanPlate = GermanPlate.Historic,
                        germanAnnex3Exempt = true,
                        germanSticker = GermanSticker.Green,
                        critAirSticker = CritAirSticker.CritAir3,
                        spanishDgtLabel = SpanishDgtLabel.B,
                        registeredZones = setOf(RegisteredCityZone.Brussels, RegisteredCityZone.London),
                    ),
            )
        assertEquals(configured, codec.decode(codec.encode(configured)))

        // Invalid dimensions, unknown kind, and unknown fuel/plug/emission/stickers degrade safely without losing valid fields;
        // legacy "stickers" array decodes into germanSticker + critAirSticker.
        val raw =
            """{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "vehicle": {"kind": "spaceship", "heightMeters": 99.0, "widthMeters": 2.2, "fuelOrPlug": "fuel:rocket", "avoidFerries": true, "emissionClass": "euro_99", "firstRegistrationYear": 1700, "registrationCountry": "123", "germanPlate": "x", "spanishDgtLabel": "z", "registeredZones": ["brussels", "mars"], "stickers": ["de_green", "crit_air_3", "bogus_sticker"]}}"""
        val decoded = codec.decode(raw)
        assertEquals(
            VehicleProfile(
                kind = VehicleKind.Car,
                heightMeters = null,
                widthMeters = 2.2,
                fuelOrPlug = null,
                avoidFerries = true,
                emissionClass = null,
                germanSticker = GermanSticker.Green,
                critAirSticker = CritAirSticker.CritAir3,
                registeredZones = setOf(RegisteredCityZone.Brussels),
            ),
            decoded.vehicle,
        )

        // Schema v3 files upgrade cleanly to v4 with default vehicle.
        val v3 = codec.decode("""{"schemaVersion": 3, "zoomButtons": true}""")
        assertTrue(v3.zoomButtons)
        assertEquals(VehicleProfile.Default, v3.vehicle)
        assertTrue("\"schemaVersion\": $SETTINGS_SCHEMA_VERSION" in codec.encode(v3))

        // A profile saved by today's release (origin/main v4 with legacy "stickers" array and no new fields) reads back unchanged.
        val releaseV4 =
            """{"schemaVersion": 4, "vehicle": {"kind": "car", "fuelOrPlug": "socket:type2_combo", "emissionClass": "euro_6", "stickers": ["de_green", "crit_air_0"]}}"""
        val decodedRelease = codec.decode(releaseV4)
        assertEquals(
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "socket:type2_combo",
                emissionClass = EmissionClass.Euro6,
                germanSticker = GermanSticker.Green,
                critAirSticker = CritAirSticker.CritAir0,
            ),
            decodedRelease.vehicle,
        )
    }
}
