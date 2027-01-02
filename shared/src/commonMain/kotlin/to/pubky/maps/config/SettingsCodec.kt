package to.pubky.maps.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The settings file's format version. Raise it, and add a migration, whenever a stored field changes meaning. */
const val SETTINGS_SCHEMA_VERSION = 4

/**
 * Default migrations applied on read when opening older settings files.
 *
 * v1 -> v2: renames the old global `followLocalRules` key to `mushroomPickingBans` so an old `off`
 * choice stays off for mushroom picking only and never disables future local-rule switches.
 * v2 -> v3: carries a saved `trail_conditions` choice over into `hiking` after trail conditions
 * merged into the Hiking layer.
 * v3 -> v4: adds optional `vehicle` settings (omitted when default).
 */
internal val DEFAULT_SETTINGS_MIGRATIONS: Map<Int, SettingsMigration> =
    mapOf(
        1 to
            SettingsMigration { document ->
                val legacy = document["followLocalRules"]
                val cleaned = document - "followLocalRules"
                if (legacy != null && "mushroomPickingBans" !in cleaned) {
                    JsonObject(cleaned + ("mushroomPickingBans" to legacy))
                } else {
                    JsonObject(cleaned)
                }
            },
        2 to
            SettingsMigration { document ->
                val details = document["mapDetails"] as? JsonObject ?: return@SettingsMigration document
                if ("trail_conditions" !in details) return@SettingsMigration document
                val legacy = details["trail_conditions"]
                val cleaned = details - "trail_conditions"
                val wasOn = (legacy as? JsonPrimitive)?.let { it.isString.not() && it.content == "true" } == true
                val hikingOn = (cleaned["hiking"] as? JsonPrimitive)?.let { it.isString.not() && it.content == "true" } == true
                val nextDetails =
                    if (wasOn && !hikingOn) {
                        JsonObject(cleaned + ("hiking" to JsonPrimitive(true)))
                    } else {
                        JsonObject(cleaned)
                    }
                if (nextDetails.isEmpty()) {
                    JsonObject(document - "mapDetails")
                } else {
                    JsonObject(document + ("mapDetails" to nextDetails))
                }
            },
        3 to SettingsMigration { it },
    )

/** Turns a settings file written by an older version into the shape of the next version. */
fun interface SettingsMigration {
    fun migrate(document: JsonObject): JsonObject
}

/** Thrown for a settings file that cannot be read at all; the store then starts again from the defaults. */
class UnreadableSettingsException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Reads and writes [AppSettings] as a JSON document with a schema version.
 *
 * Reading is lenient so that no app version loses the user's settings: a file from an older version
 * goes through [migrations] one version at a time ([migrations] maps a version to the step that
 * lifts it to the next one); a file from a newer version is read as far as this version understands
 * it; a server list, storage kind or app this version does not know is left out, a bad address or
 * credit link is dropped, and a storage choice the kind does not offer becomes the kind's most private
 * choice (never its default, which may be less private than what the user chose).
 */
class SettingsCodec(
    private val schemaVersion: Int = SETTINGS_SCHEMA_VERSION,
    private val migrations: Map<Int, SettingsMigration> = DEFAULT_SETTINGS_MIGRATIONS,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
            prettyPrint = true
        }

    fun encode(settings: AppSettings): String = json.encodeToString(StoredSettings.serializer(), settings.toStored(schemaVersion))

    fun decode(text: String): AppSettings {
        try {
            var document = json.parseToJsonElement(text).jsonObject
            // A file without a version is read as the first version.
            var version = document[VERSION_KEY]?.jsonPrimitive?.intOrNull ?: 1
            while (version < schemaVersion) {
                val step = migrations[version] ?: throw UnreadableSettingsException("No migration from settings version $version")
                document = JsonObject(step.migrate(document) + (VERSION_KEY to JsonPrimitive(version + 1)))
                version++
            }
            return json.decodeFromJsonElement(StoredSettings.serializer(), document).toSettings()
        } catch (e: UnreadableSettingsException) {
            throw e
        } catch (e: SerializationException) {
            throw UnreadableSettingsException("The settings file is not valid", e)
        } catch (e: Exception) {
            // A migration step that fails on an unexpected file must not stop the app from starting.
            throw UnreadableSettingsException("The settings file could not be read", e)
        }
    }

    private companion object {
        const val VERSION_KEY = "schemaVersion"
    }
}

@Serializable
private data class StoredLink(
    val label: String,
    val url: String,
    val chipLabel: String? = null,
)

@Serializable
private data class StoredServer(
    val name: String = "",
    val url: String,
    val attribution: List<StoredLink> = emptyList(),
    val kind: String? = null,
    val clientId: String? = null,
)

@Serializable
private data class StoredVehicle(
    val kind: String? = null,
    val heightMeters: Double? = null,
    val widthMeters: Double? = null,
    val lengthMeters: Double? = null,
    val weightTonnes: Double? = null,
    val fuelOrPlug: String? = null,
    val avoidTolls: Boolean? = null,
    val avoidFerries: Boolean? = null,
    val avoidMotorways: Boolean? = null,
    val emissionClass: String? = null,
    val firstRegistrationYear: Int? = null,
    val particleFilter: Boolean? = null,
    val registrationCountry: String? = null,
    val germanPlate: String? = null,
    val germanAnnex3Exempt: Boolean? = null,
    val germanSticker: String? = null,
    val critAirSticker: String? = null,
    val spanishDgtLabel: String? = null,
    val registeredZones: List<String> = emptyList(),
    /** Legacy v4 sticker array (`"de_green"`, `"crit_air_0"`..`"crit_air_5"`), read for backwards compatibility. */
    val stickers: List<String> = emptyList(),
) {
    fun toVehicle(): VehicleProfile {
        val decodedGermanSticker =
            germanSticker?.let(GermanSticker::fromKey)
                ?: if ("de_green" in stickers) GermanSticker.Green else null
        val decodedCritAir =
            critAirSticker?.let(CritAirSticker::fromKey)
                ?: stickers.firstNotNullOfOrNull(CritAirSticker::fromKey)
        return VehicleProfile(
            kind = kind?.let(VehicleKind::fromKey) ?: VehicleKind.Car,
            heightMeters = heightMeters,
            widthMeters = widthMeters,
            lengthMeters = lengthMeters,
            weightTonnes = weightTonnes,
            fuelOrPlug = fuelOrPlug,
            avoidTolls = avoidTolls ?: false,
            avoidFerries = avoidFerries ?: false,
            avoidMotorways = avoidMotorways ?: false,
            emissionClass = emissionClass?.let(EmissionClass::fromKey),
            firstRegistrationYear = firstRegistrationYear,
            particleFilter = particleFilter ?: false,
            registrationCountry = registrationCountry,
            germanPlate = germanPlate?.let(GermanPlate::fromKey),
            germanAnnex3Exempt = germanAnnex3Exempt ?: false,
            germanSticker = decodedGermanSticker,
            critAirSticker = decodedCritAir,
            spanishDgtLabel = spanishDgtLabel?.let(SpanishDgtLabel::fromKey),
            registeredZones = registeredZones.mapNotNull(RegisteredCityZone::fromKey).toSet(),
        ).sanitized()
    }
}

private fun VehicleProfile.toStored(): StoredVehicle =
    StoredVehicle(
        kind = kind.takeUnless { it == VehicleKind.Car }?.key,
        heightMeters = heightMeters,
        widthMeters = widthMeters,
        lengthMeters = lengthMeters,
        weightTonnes = weightTonnes,
        fuelOrPlug = fuelOrPlug,
        avoidTolls = if (avoidTolls) true else null,
        avoidFerries = if (avoidFerries) true else null,
        avoidMotorways = if (avoidMotorways) true else null,
        emissionClass = emissionClass?.key,
        firstRegistrationYear = firstRegistrationYear,
        particleFilter = if (particleFilter) true else null,
        registrationCountry = registrationCountry,
        germanPlate = germanPlate?.key,
        germanAnnex3Exempt = if (germanAnnex3Exempt) true else null,
        germanSticker = germanSticker?.key,
        critAirSticker = critAirSticker?.key,
        spanishDgtLabel = spanishDgtLabel?.key,
        registeredZones = RegisteredCityZone.entries.filter { it in registeredZones }.map { it.key },
    )

/** The file format. Maps are keyed by the stable keys of [Service], [DataKind] and [OpenInApp]. */
@Serializable
private data class StoredSettings(
    val schemaVersion: Int = 1,
    val servers: Map<String, List<StoredServer>> = emptyMap(),
    val storage: Map<String, String> = emptyMap(),
    val openIn: Map<String, Boolean> = emptyMap(),
    val lookUp: Map<String, Boolean> = emptyMap(),
    /** Written only when off, so the default (on) can change for users who never touched it. */
    val mushroomPickingBans: Boolean? = null,
    /** Written only when off, as [mushroomPickingBans]. */
    val cameraRulesByCountry: Boolean? = null,
    /** Written only when off, as [mushroomPickingBans]. */
    val cameraWarnings: Boolean? = null,
    /** Written only when off, as [mushroomPickingBans]. */
    val voiceGuidance: Boolean? = null,
    /** Written only when on (its default is off), as [mushroomPickingBans]. */
    val streetPhotosLayer: Boolean? = null,
    /** A [ThemeChoice] key, written only when not [ThemeChoice.System]; a key this version does not know reads as it. */
    val theme: String? = null,
    /** A [DistanceChoice] key, written only when not [DistanceChoice.Automatic]; an unknown key reads as it. */
    val distance: String? = null,
    /** Vehicle profile for car routing and fuel/plug search, written only when not default. */
    val vehicle: StoredVehicle? = null,
    /** Written only when on (its default is off), as [streetPhotosLayer]. */
    val typedPosts: Boolean? = null,
    /** Written only when off, as [mushroomPickingBans]. */
    val regionsWifiOnly: Boolean? = null,
    /** Written only when on (its default is off), as [streetPhotosLayer]. */
    val regionsOnRemovable: Boolean? = null,
    /** Written only when on (its default is off), as [streetPhotosLayer]. */
    val zoomButtons: Boolean? = null,
    val offlineMode: Boolean? = null,
    /** A [MapType] key, written only when not [MapType.Default]; a key this version does not know reads as it. */
    val mapType: String? = null,
    /** The Layers panel's details switched away from their default, by [MapDetail] key; unknown keys are dropped. */
    val mapDetails: Map<String, Boolean> = emptyMap(),
    /** Written only when off, as [mushroomPickingBans]. */
    val guidanceOnLockScreen: Boolean? = null,
    /** Written only when on (its default is off), as [streetPhotosLayer]. */
    val hazardSpeedCameras: Boolean? = null,
    /** Written only when on (its default is off), as [streetPhotosLayer]. */
    val hazardPolice: Boolean? = null,
)

private fun AppSettings.toStored(schemaVersion: Int) =
    StoredSettings(
        schemaVersion = schemaVersion,
        servers =
            serverOverrides
                .mapKeys { it.key.key }
                .mapValues { (_, list) ->
                    list.map { entry ->
                        StoredServer(
                            entry.name,
                            entry.url,
                            entry.attribution.map { StoredLink(it.label, it.url, it.chipLabel) },
                            entry.departuresApi?.key,
                            entry.oauthClientId,
                        )
                    }
                },
        storage = storageChoices.entries.associate { it.key.key to it.value.key },
        openIn = openInChoices.mapKeys { it.key.key },
        lookUp = lookUpChoices.mapKeys { it.key.key },
        mushroomPickingBans = if (mushroomPickingBans) null else false,
        cameraRulesByCountry = if (cameraRulesByCountry) null else false,
        cameraWarnings = if (cameraWarnings) null else false,
        voiceGuidance = if (voiceGuidance) null else false,
        streetPhotosLayer = if (streetPhotosLayer) true else null,
        theme = theme.takeUnless { it == ThemeChoice.System }?.key,
        distance = distance.takeUnless { it == DistanceChoice.Automatic }?.key,
        vehicle = vehicle.takeUnless { it.isDefault }?.toStored(),
        typedPosts = if (typedPosts) true else null,
        regionsWifiOnly = if (regionsWifiOnly) null else false,
        regionsOnRemovable = if (regionsOnRemovable) true else null,
        zoomButtons = if (zoomButtons) true else null,
        offlineMode = if (offlineMode) true else null,
        mapType = mapType.takeUnless { it == MapType.Default }?.key,
        mapDetails = mapDetails.mapKeys { it.key.key },
        guidanceOnLockScreen = if (guidanceOnLockScreen) null else false,
        hazardSpeedCameras = if (hazardSpeedCameras) true else null,
        hazardPolice = if (hazardPolice) true else null,
    )

private fun StoredSettings.toSettings(): AppSettings {
    val serverOverrides =
        servers.entries
            .mapNotNull { (key, stored) ->
                val service = Service.fromKey(key) ?: return@mapNotNull null
                val defaults = ServerDefaults.lists[service]
                val list =
                    stored
                        .mapNotNull { server ->
                            val url = ServerUrl.parse(server.url) as? ServerUrl.Valid ?: return@mapNotNull null
                            val builtIn = defaults.firstOrNull { it.url == url.url }
                            val departuresApi =
                                if (service == Service.Departures) {
                                    server.kind?.let(DeparturesApi::fromKey)
                                        ?: builtIn?.departuresApi
                                        ?: DeparturesApi.TransportApi
                                } else {
                                    null
                                }
                            val oauthClientId =
                                if (service == Service.OsmApi) {
                                    server.clientId?.trim()?.ifEmpty { null }
                                        ?: builtIn?.oauthClientId
                                        ?: ServerDefaults.defaultOsmOAuthClientId(url.url)
                                } else {
                                    null
                                }
                            ServerEntry(
                                name = server.name.ifBlank { url.host },
                                url = url.url,
                                attribution =
                                    server.attribution
                                        .filter { ServerUrl.parse(it.url) is ServerUrl.Valid }
                                        .map { link ->
                                            val chipLabel =
                                                link.chipLabel
                                                    ?: builtIn?.attribution?.firstOrNull { it.url == link.url }?.chipLabel
                                            AttributionLink(link.label, link.url, chipLabel)
                                        },
                                tile = builtIn?.tile,
                                departuresApi = departuresApi,
                                oauthClientId = oauthClientId,
                            )
                        }.distinctBy { it.url }
                if (list.isEmpty() || list == defaults) null else service to list
            }.toMap()
    val storageChoices =
        storage.entries
            .mapNotNull { (key, value) ->
                val kind = DataKind.fromKey(key) ?: return@mapNotNull null
                val choice = StorageChoice.fromKey(value)?.takeIf { it in kind.choices } ?: kind.mostPrivate
                kind to choice
            }.toMap()
    val openInChoices = openIn.entries.mapNotNull { (key, on) -> OpenInApp.fromKey(key)?.let { it to on } }.toMap()
    val lookUpChoices = lookUp.entries.mapNotNull { (key, on) -> LookUpSite.fromKey(key)?.let { it to on } }.toMap()
    return AppSettings(
        serverOverrides,
        storageChoices,
        openInChoices,
        lookUpChoices,
        mushroomPickingBans ?: true,
        cameraRulesByCountry ?: true,
        cameraWarnings ?: true,
        voiceGuidance ?: true,
        streetPhotosLayer ?: false,
        theme?.let { ThemeChoice.fromKey(it) } ?: ThemeChoice.System,
        distance?.let { DistanceChoice.fromKey(it) } ?: DistanceChoice.Automatic,
        vehicle?.toVehicle() ?: VehicleProfile.Default,
        typedPosts ?: false,
        regionsWifiOnly ?: true,
        regionsOnRemovable ?: false,
        zoomButtons ?: false,
        offlineMode ?: false,
        mapType?.let { MapType.fromKey(it) } ?: MapType.Default,
        buildMap {
            for ((key, on) in mapDetails) {
                val detail = MapDetail.fromKey(key) ?: continue
                if (detail != MapDetail.StreetPhotos && on != detail.onByDefault) {
                    put(detail, on)
                }
            }
            if (mapDetails["trail_conditions"] == true) {
                put(MapDetail.Hiking, true)
            }
        },
        guidanceOnLockScreen ?: true,
        hazardSpeedCameras ?: false,
        hazardPolice ?: false,
    )
}
