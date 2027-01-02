@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.OverpassCellAnswer
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class OverpassCategoryTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val defaultServers =
        listOf(
            "https://ovp.dresel.systems/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
        )

    @Test
    fun continentRoutingSelectsMatchingDreselEndpointAndDefersOutsideContinents() =
        runTest {
            CountryLanguages.ensureLoaded()
            val berlinBox = overpassCategoryBox(SearchArea(GeoPoint(52.52, 13.405), zoom = 14.0, halfDiagonalMeters = 1_500.0))
            assertEquals(defaultServers, ServerDefaults.overpassServersForBox(defaultServers, berlinBox))

            val expectedByTown =
                listOf(
                    // Measured boundary & split towns
                    "Antalya" to GeoPoint(36.8841, 30.7056) to "https://ovp.dresel.systems/api/interpreter",
                    "Port Moresby" to GeoPoint(-9.4438, 147.1803) to "https://ovp.dresel.systems/api-oc/interpreter",
                    "Guatemala City" to GeoPoint(14.6349, -90.5069) to "https://ovp.dresel.systems/api-ca/interpreter",
                    "Caracas" to GeoPoint(10.4806, -66.9036) to "https://ovp.dresel.systems/api-sa/interpreter",
                    "Qaqortoq" to GeoPoint(60.7189, -46.0353) to "https://ovp.dresel.systems/api-na/interpreter",
                    "Sharm el-Sheikh" to GeoPoint(27.9158, 34.3300) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Cairo" to GeoPoint(30.0444, 31.2357) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Istanbul" to GeoPoint(41.0082, 28.9784) to "https://ovp.dresel.systems/api/interpreter",
                    "Ankara" to GeoPoint(39.9334, 32.8597) to "https://ovp.dresel.systems/api/interpreter",
                    "Van" to GeoPoint(38.5012, 43.3730) to "https://ovp.dresel.systems/api/interpreter",
                    "Nuuk" to GeoPoint(64.1814, -51.6941) to "https://ovp.dresel.systems/api-na/interpreter",
                    "Honolulu" to GeoPoint(21.3069, -157.8583) to "https://ovp.dresel.systems/api-na/interpreter",
                    "Cayenne" to GeoPoint(4.9224, -52.3135) to "https://ovp.dresel.systems/api-sa/interpreter",
                    "Pointe-a-Pitre" to GeoPoint(16.2413, -61.5331) to "https://ovp.dresel.systems/api-ca/interpreter",
                    "Saint-Denis" to GeoPoint(-20.8823, 55.4504) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Paris" to GeoPoint(48.8566, 2.3522) to "https://ovp.dresel.systems/api/interpreter",
                    "Las Palmas" to GeoPoint(28.1235, -15.4363) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Santa Cruz de Tenerife" to GeoPoint(28.4636, -16.2518) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Madrid" to GeoPoint(40.4168, -3.7038) to "https://ovp.dresel.systems/api/interpreter",
                    "Nicosia" to GeoPoint(35.1856, 33.3823) to "https://ovp.dresel.systems/api/interpreter",
                    "Kralendijk" to GeoPoint(12.1500, -68.2667) to "https://ovp.dresel.systems/api-ca/interpreter",
                    "Moscow" to GeoPoint(55.7558, 37.6173) to "https://ovp.dresel.systems/api/interpreter",
                    "Kaliningrad" to GeoPoint(54.7104, 20.4522) to "https://ovp.dresel.systems/api/interpreter",
                    "Penza" to GeoPoint(53.2000, 45.0100) to "https://ovp.dresel.systems/api/interpreter",
                    "Saransk" to GeoPoint(54.1800, 45.1800) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Samara" to GeoPoint(53.2000, 50.1000) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Novosibirsk" to GeoPoint(55.0084, 82.9357) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Vladivostok" to GeoPoint(43.1155, 131.8855) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Provideniya" to GeoPoint(64.4200, -173.2300) to "https://ovp.dresel.systems/api-as/interpreter",
                    // City set across continents
                    "Lucerne" to GeoPoint(47.05, 8.31) to "https://ovp.dresel.systems/api/interpreter",
                    "London" to GeoPoint(51.5072, -0.1276) to "https://ovp.dresel.systems/api/interpreter",
                    "New York" to GeoPoint(40.7128, -74.0060) to "https://ovp.dresel.systems/api-na/interpreter",
                    "Mexico City" to GeoPoint(19.4326, -99.1332) to "https://ovp.dresel.systems/api-na/interpreter",
                    "San José" to GeoPoint(9.9281, -84.0907) to "https://ovp.dresel.systems/api-ca/interpreter",
                    "São Paulo" to GeoPoint(-23.5505, -46.6333) to "https://ovp.dresel.systems/api-sa/interpreter",
                    "Nairobi" to GeoPoint(-1.2864, 36.8172) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Dubai" to GeoPoint(25.2048, 55.2708) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Bangkok" to GeoPoint(13.7563, 100.5018) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Tokyo" to GeoPoint(35.6762, 139.6503) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Sydney" to GeoPoint(-33.8688, 151.2093) to "https://ovp.dresel.systems/api-oc/interpreter",
                    "Baku" to GeoPoint(40.4093, 49.8671) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Kinshasa" to GeoPoint(-4.3276, 15.3136) to "https://ovp.dresel.systems/api-af/interpreter",
                    "Dili" to GeoPoint(-8.5569, 125.5603) to "https://ovp.dresel.systems/api-as/interpreter",
                    "Midway (UM)" to GeoPoint(28.2070, -177.3730) to "https://ovp.dresel.systems/api-na/interpreter",
                    "Wake Island (UM)" to GeoPoint(19.2800, 166.6500) to "https://ovp.dresel.systems/api-oc/interpreter",
                    "Navassa (UM)" to GeoPoint(18.4000, -75.0100) to "https://ovp.dresel.systems/api-ca/interpreter",
                )
            for ((cityAndPoint, expectedFirst) in expectedByTown) {
                val (name, centre) = cityAndPoint
                val box = overpassCategoryBox(SearchArea(centre, zoom = 14.0, halfDiagonalMeters = 1_500.0))
                val ordered = ServerDefaults.overpassServersForBox(defaultServers, box)
                assertEquals(expectedFirst, ordered.first(), "$name ($centre)")
                assertTrue("https://overpass-api.de/api/interpreter" in ordered, "$name ($centre)")
            }

            // Box whose centre is over open sea but a corner touches land uses that corner's continent.
            val seaCentreLisbonCorner = GeoBox(west = -10.5, south = 38.0, east = -9.1, north = 39.0)
            assertNull(CountryLanguages.countryCodeOf(GeoPoint(38.5, -9.8)))
            assertEquals(
                "https://ovp.dresel.systems/api/interpreter",
                ServerDefaults.overpassServersForBox(defaultServers, seaCentreLisbonCorner).first(),
            )

            // Over open sea or Antarctica (no dresel extract), planet servers come first and dresel is deferred.
            assertEquals("AQ", CountryLanguages.countryCodeOf(GeoPoint(-77.85, 166.67)))
            assertEquals("AQ", CountryLanguages.countryCodeOf(GeoPoint(-78.46, 106.84)))
            assertEquals("AQ", CountryLanguages.countryCodeOf(GeoPoint(-89.0, 0.0)))
            for (oceanPoint in listOf(GeoPoint(-77.85, 166.67), GeoPoint(-78.46, 106.84), GeoPoint(0.0, -140.0), GeoPoint(25.0, -40.0))) {
                val box = overpassCategoryBox(SearchArea(oceanPoint, zoom = 14.0, halfDiagonalMeters = 1_500.0))
                val ordered = ServerDefaults.overpassServersForBox(defaultServers, box)
                assertEquals("https://overpass-api.de/api/interpreter", ordered.first(), oceanPoint.toString())
                assertEquals("https://ovp.dresel.systems/api/interpreter", ordered.last(), oceanPoint.toString())
            }

            // Before country polygons finish loading, planet servers come first and dresel is deferred.
            CountryLanguages.clearLoadedForTest()
            try {
                val unloadedBerlin = ServerDefaults.overpassServersForBox(defaultServers, berlinBox)
                assertEquals("https://overpass-api.de/api/interpreter", unloadedBerlin.first())
                assertEquals("https://ovp.dresel.systems/api/interpreter", unloadedBerlin.last())
            } finally {
                CountryLanguages.ensureLoaded()
            }

            // User reordering is respected: a server placed before dresel stays first.
            val reordered =
                listOf(
                    "https://overpass-api.de/api/interpreter",
                    "https://ovp.dresel.systems/api/interpreter",
                )
            val tokyoBox = overpassCategoryBox(SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0))
            assertEquals(
                listOf("https://overpass-api.de/api/interpreter", "https://ovp.dresel.systems/api-as/interpreter"),
                ServerDefaults.overpassServersForBox(reordered, tokyoBox),
            )
        }

    @Test
    fun everyCountryCodeInOverpassTableResolvesItsTownToMeasuredContinent() =
        runTest {
            CountryLanguages.ensureLoaded()
            val towns =
                mapOf(
                    "AD" to Triple("Andorra la Vella", 42.5078, 1.5211),
                    "AE" to Triple("Dubai", 25.0772, 55.3093),
                    "AF" to Triple("Kabul", 34.5281, 69.1723),
                    "AG" to Triple("Saint John’s", 17.1210, -61.8433),
                    "AI" to Triple("The Valley", 18.2170, -63.0578),
                    "AL" to Triple("Tirana", 41.3274, 19.8187),
                    "AM" to Triple("Yerevan", 40.1776, 44.5126),
                    "AO" to Triple("Luanda", -8.8368, 13.2343),
                    "AR" to Triple("Buenos Aires", -34.6131, -58.3772),
                    "AS" to Triple("Pago Pago", -14.2781, -170.7025),
                    "AT" to Triple("Vienna", 48.2085, 16.3721),
                    "AU" to Triple("Sydney", -33.8678, 151.2073),
                    "AW" to Triple("Oranjestad", 12.5240, -70.0270),
                    "AX" to Triple("Mariehamn", 60.0973, 19.9348),
                    "AZ" to Triple("Baku", 40.4093, 49.8671),
                    "BA" to Triple("Sarajevo", 43.8486, 18.3564),
                    "BB" to Triple("Bridgetown", 13.1073, -59.6202),
                    "BD" to Triple("Dhaka", 23.7104, 90.4074),
                    "BE" to Triple("Brussels", 50.8505, 4.3488),
                    "BF" to Triple("Ouagadougou", 12.3657, -1.5339),
                    "BG" to Triple("Sofia", 42.6975, 23.3241),
                    "BH" to Triple("Al Muharraq", 26.2572, 50.6119),
                    "BI" to Triple("Bujumbura", -3.3819, 29.3614),
                    "BJ" to Triple("Cotonou", 6.3654, 2.4183),
                    "BL" to Triple("Gustavia", 17.8950, -62.8510),
                    "BM" to Triple("Pembroke Parish", 32.3002, -64.7920),
                    "BN" to Triple("Bandar Seri Begawan", 4.8903, 114.9401),
                    "BO" to Triple("La Paz", -16.5000, -68.1500),
                    "BR" to Triple("São Paulo", -23.5475, -46.6361),
                    "BS" to Triple("Nassau", 25.0582, -77.3431),
                    "BT" to Triple("Thimphu", 27.4661, 89.6419),
                    "BW" to Triple("Gaborone", -24.6545, 25.9086),
                    "BY" to Triple("Minsk", 53.9002, 27.5665),
                    "BZ" to Triple("Belize City", 17.4995, -88.1976),
                    "CA" to Triple("Toronto", 43.6533, -79.3839),
                    "CD" to Triple("Kinshasa", -4.3276, 15.3136),
                    "CF" to Triple("Bangui", 4.3612, 18.5550),
                    "CG" to Triple("Brazzaville", -4.2661, 15.2832),
                    "CH" to Triple("Zürich", 47.3667, 8.5500),
                    "CI" to Triple("Abidjan", 5.3544, -4.0017),
                    "CK" to Triple("Avarua", -21.2075, -159.7755),
                    "CL" to Triple("Santiago", -33.4569, -70.6483),
                    "CM" to Triple("Douala", 4.0483, 9.7043),
                    "CN" to Triple("Shanghai", 31.2222, 121.4581),
                    "CO" to Triple("Bogotá", 4.6097, -74.0817),
                    "CR" to Triple("San José", 9.9339, -84.0849),
                    "CU" to Triple("Havana", 23.1330, -82.3830),
                    "CV" to Triple("Praia", 14.9315, -23.5125),
                    "CW" to Triple("Willemstad", 12.1225, -68.8864),
                    "CY" to Triple("Nicosia", 35.1728, 33.3540),
                    "CZ" to Triple("Prague", 50.0880, 14.4208),
                    "DE" to Triple("Berlin", 52.5244, 13.4105),
                    "DJ" to Triple("Djibouti", 11.5890, 43.1450),
                    "DK" to Triple("Copenhagen", 55.6759, 12.5655),
                    "DM" to Triple("Roseau", 15.3017, -61.3881),
                    "DO" to Triple("Santo Domingo", 18.4719, -69.8923),
                    "DZ" to Triple("Algiers", 36.7323, 3.0875),
                    "EC" to Triple("Quito", -0.2298, -78.5250),
                    "EE" to Triple("Tallinn", 59.4370, 24.7535),
                    "EG" to Triple("Cairo", 30.0626, 31.2497),
                    "EH" to Triple("Guerguerat (EH)", 21.3500, -16.9500),
                    "ER" to Triple("Asmara", 15.3381, 38.9318),
                    "ES" to Triple("Madrid", 40.4165, -3.7026),
                    "ET" to Triple("Addis Ababa", 9.0250, 38.7469),
                    "FI" to Triple("Helsinki", 60.1695, 24.9354),
                    "FJ" to Triple("Nasinu", -18.0705, 178.5131),
                    "FK" to Triple("Stanley", -51.6938, -57.8570),
                    "FM" to Triple("Weno", 7.4465, 151.8414),
                    "FO" to Triple("Tórshavn", 62.0079, -6.7910),
                    "FR" to Triple("Paris", 48.8534, 2.3488),
                    "GA" to Triple("Libreville", 0.3924, 9.4536),
                    "GB" to Triple("London", 51.5085, -0.1257),
                    "GD" to Triple("Saint George's", 12.0529, -61.7523),
                    "GE" to Triple("Tbilisi", 41.6914, 44.8341),
                    "GG" to Triple("Saint Peter Port", 49.4598, -2.5353),
                    "GH" to Triple("Kumasi", 6.6885, -1.6244),
                    "GI" to Triple("Gibraltar", 36.1408, -5.3536),
                    "GL" to Triple("Nuuk", 64.1835, -51.7216),
                    "GM" to Triple("Serekunda", 13.4383, -16.6781),
                    "GN" to Triple("Conakry", 9.5380, -13.6773),
                    "GQ" to Triple("Bata", 1.8639, 9.7658),
                    "GR" to Triple("Athens", 37.9838, 23.7278),
                    "GS" to Triple("Grytviken", -54.2814, -36.5092),
                    "GT" to Triple("Guatemala City", 14.6407, -90.5133),
                    "GU" to Triple("Dededo Village", 13.5178, 144.8391),
                    "GW" to Triple("Bissau", 11.8636, -15.5977),
                    "GY" to Triple("Georgetown", 6.8045, -58.1553),
                    "HK" to Triple("Hong Kong", 22.2783, 114.1747),
                    "HM" to Triple("Heard Island", -53.1000, 73.5100),
                    "HN" to Triple("Tegucigalpa", 14.0818, -87.2068),
                    "HR" to Triple("Zagreb", 45.8144, 15.9780),
                    "HT" to Triple("Port-au-Prince", 18.5435, -72.3388),
                    "HU" to Triple("Budapest", 47.4984, 19.0404),
                    "ID" to Triple("Jakarta", -6.2146, 106.8451),
                    "IE" to Triple("Dublin", 53.3331, -6.2489),
                    "IL" to Triple("Tel Aviv", 32.0853, 34.7818),
                    "IM" to Triple("Douglas", 54.1500, -4.4833),
                    "IN" to Triple("Mumbai", 19.0728, 72.8826),
                    "IO" to Triple("Downtown", -7.2623, 72.3768),
                    "IQ" to Triple("Baghdad", 33.3406, 44.4009),
                    "IR" to Triple("Tehran", 35.6944, 51.4215),
                    "IS" to Triple("Reykjavík", 64.1355, -21.8954),
                    "IT" to Triple("Rome", 41.8919, 12.5113),
                    "JE" to Triple("Saint Helier", 49.1880, -2.1049),
                    "JM" to Triple("Kingston", 17.9970, -76.7936),
                    "JO" to Triple("Amman", 31.9552, 35.9450),
                    "JP" to Triple("Tokyo", 35.6895, 139.6917),
                    "KE" to Triple("Nairobi", -1.2833, 36.8167),
                    "KG" to Triple("Bishkek", 42.8700, 74.5900),
                    "KH" to Triple("Phnom Penh", 11.5564, 104.9282),
                    "KI" to Triple("Tarawa", 1.3278, 172.9770),
                    "KM" to Triple("Moroni", -11.7022, 43.2551),
                    "KN" to Triple("Basseterre", 17.2955, -62.7250),
                    "KP" to Triple("Pyongyang", 39.0339, 125.7543),
                    "KR" to Triple("Seoul", 37.5660, 126.9784),
                    "KW" to Triple("Al Aḩmadī", 29.0769, 48.0839),
                    "KY" to Triple("George Town", 19.2866, -81.3744),
                    "KZ" to Triple("Almaty", 43.2525, 76.9115),
                    "LA" to Triple("Vientiane", 17.9757, 102.6331),
                    "LB" to Triple("Beirut", 33.8933, 35.5016),
                    "LC" to Triple("Gros Islet", 14.0667, -60.9500),
                    "LI" to Triple("Schaan", 47.1650, 9.5087),
                    "LK" to Triple("Colombo", 6.9355, 79.8487),
                    "LR" to Triple("Monrovia", 6.3005, -10.7969),
                    "LS" to Triple("Maseru", -29.3167, 27.4833),
                    "LT" to Triple("Vilnius", 54.6892, 25.2798),
                    "LU" to Triple("Luxembourg", 49.6098, 6.1327),
                    "LV" to Triple("Riga", 56.9460, 24.1059),
                    "LY" to Triple("Tripoli", 32.8874, 13.1873),
                    "MA" to Triple("Casablanca", 33.5883, -7.6114),
                    "MC" to Triple("Monaco", 43.7372, 7.4215),
                    "MD" to Triple("Chisinau", 47.0090, 28.8594),
                    "ME" to Triple("Podgorica", 42.4412, 19.2631),
                    "MF" to Triple("Grand-Case", 18.1048, -63.0536),
                    "MG" to Triple("Antananarivo", -18.9137, 47.5361),
                    "MH" to Triple("Majuro", 7.0897, 171.3803),
                    "MK" to Triple("Skopje", 41.9965, 21.4314),
                    "ML" to Triple("Bamako", 12.6091, -7.9752),
                    "MM" to Triple("Yangon", 16.8409, 96.1735),
                    "MN" to Triple("Ulan Bator", 47.9077, 106.8832),
                    "MO" to Triple("Macau", 22.2006, 113.5461),
                    "MP" to Triple("Saipan", 15.2123, 145.7545),
                    "MR" to Triple("Nouakchott", 18.0858, -15.9785),
                    "MS" to Triple("Brades", 16.7918, -62.2106),
                    "MT" to Triple("San Pawl il-Baħar", 35.9506, 14.4156),
                    "MU" to Triple("Port Louis", -20.1619, 57.4989),
                    "MV" to Triple("Male", 4.1752, 73.5092),
                    "MW" to Triple("Lilongwe", -13.9669, 33.7873),
                    "MX" to Triple("Mexico City", 19.4285, -99.1277),
                    "MY" to Triple("Kuala Lumpur", 3.1412, 101.6865),
                    "MZ" to Triple("Maputo", -25.9655, 32.5832),
                    "NA" to Triple("Windhoek", -22.5594, 17.0832),
                    "NC" to Triple("Nouméa", -22.2741, 166.4488),
                    "NE" to Triple("Niamey", 13.5137, 2.1098),
                    "NF" to Triple("Kingston", -29.0546, 167.9663),
                    "NG" to Triple("Lagos", 6.4541, 3.3947),
                    "NI" to Triple("Managua", 12.1328, -86.2504),
                    "NL" to Triple("Rotterdam", 51.9225, 4.4792),
                    "NO" to Triple("Oslo", 59.9127, 10.7461),
                    "NP" to Triple("Kathmandu", 27.7017, 85.3206),
                    "NR" to Triple("Arijejen", -0.5254, 166.9125),
                    "NU" to Triple("Alofi", -19.0529, -169.9196),
                    "NZ" to Triple("Auckland", -36.8485, 174.7635),
                    "OM" to Triple("Muscat", 23.5841, 58.4078),
                    "PA" to Triple("Panama City", 8.9936, -79.5197),
                    "PE" to Triple("Lima", -12.0432, -77.0282),
                    "PF" to Triple("Faaa", -17.5593, -149.6035),
                    "PG" to Triple("Port Moresby", -9.4772, 147.1509),
                    "PH" to Triple("Quezon City", 14.6488, 121.0509),
                    "PK" to Triple("Lahore", 31.5580, 74.3507),
                    "PL" to Triple("Warsaw", 52.2298, 21.0118),
                    "PM" to Triple("Saint-Pierre", 46.7791, -56.1773),
                    "PN" to Triple("Henderson Island (PN)", -24.3600, -128.3150),
                    "PR" to Triple("San Juan", 18.4663, -66.1057),
                    "PS" to Triple("East Jerusalem", 31.7834, 35.2339),
                    "PT" to Triple("Lisbon", 38.7251, -9.1498),
                    "PW" to Triple("Koror", 7.3398, 134.4733),
                    "PY" to Triple("Asunción", -25.2865, -57.6470),
                    "QA" to Triple("Doha", 25.2855, 51.5310),
                    "RO" to Triple("Bucharest", 44.4323, 26.1063),
                    "RS" to Triple("Belgrade", 44.8040, 20.4651),
                    "RU" to Triple("Moscow", 55.7520, 37.6178),
                    "RW" to Triple("Kigali", -1.9500, 30.0588),
                    "SA" to Triple("Jeddah", 21.4901, 39.1862),
                    "SB" to Triple("Honiara", -9.4333, 159.9500),
                    "SC" to Triple("Victoria", -4.6200, 55.4550),
                    "SD" to Triple("Khartoum", 15.5518, 32.5324),
                    "SE" to Triple("Stockholm", 59.3294, 18.0687),
                    "SG" to Triple("Singapore", 1.2897, 103.8501),
                    "SH" to Triple("Georgetown", -7.9286, -14.4119),
                    "SI" to Triple("Ljubljana", 46.0511, 14.5051),
                    "SK" to Triple("Bratislava", 48.1482, 17.1067),
                    "SL" to Triple("Freetown", 8.4871, -13.2356),
                    "SM" to Triple("Serravalle", 43.9690, 12.4817),
                    "SN" to Triple("Dakar", 14.6937, -17.4441),
                    "SO" to Triple("Mogadishu", 2.0371, 45.3438),
                    "SR" to Triple("Paramaribo", 5.8664, -55.1668),
                    "SS" to Triple("Juba", 4.8517, 31.5825),
                    "ST" to Triple("São Tomé", 0.3376, 6.7299),
                    "SV" to Triple("San Salvador", 13.6893, -89.1872),
                    "SX" to Triple("Cul de Sac", 18.0485, -63.0651),
                    "SY" to Triple("Aleppo", 36.2012, 37.1612),
                    "SZ" to Triple("Manzini", -26.4988, 31.3800),
                    "TC" to Triple("Providenciales", 21.7825, -72.2521),
                    "TD" to Triple("N'Djamena", 12.1067, 15.0444),
                    "TF" to Triple("Port-aux-Français", -49.3492, 70.2194),
                    "TG" to Triple("Lomé", 6.1287, 1.2215),
                    "TH" to Triple("Bangkok", 13.7540, 100.5014),
                    "TJ" to Triple("Dushanbe", 38.5358, 68.7790),
                    "TL" to Triple("Dili", -8.5569, 125.5603),
                    "TM" to Triple("Ashgabat", 37.9500, 58.3833),
                    "TN" to Triple("Tunis", 36.8190, 10.1658),
                    "TO" to Triple("Nuku‘alofa", -21.1368, -175.2011),
                    "TR" to Triple("Istanbul", 41.0138, 28.9497),
                    "TT" to Triple("Chaguanas", 10.5167, -61.4167),
                    "TV" to Triple("Funafuti", -8.5211, 179.1962),
                    "TW" to Triple("Taipei", 25.0531, 121.5264),
                    "TZ" to Triple("Dar es Salaam", -6.8235, 39.2695),
                    "UA" to Triple("Kyiv", 50.4547, 30.5238),
                    "UG" to Triple("Kampala", 0.3163, 32.5822),
                    "UM" to Triple("Wake Island", 19.2800, 166.6500),
                    "US" to Triple("New York City", 40.7143, -74.0060),
                    "UY" to Triple("Montevideo", -34.9033, -56.1882),
                    "UZ" to Triple("Tashkent", 41.2647, 69.2163),
                    "VA" to Triple("Vatican City", 41.9050, 12.4350),
                    "VC" to Triple("Kingstown", 13.1553, -61.2274),
                    "VE" to Triple("Caracas", 10.4880, -66.8792),
                    "VG" to Triple("Road Town", 18.4269, -64.6208),
                    "VI" to Triple("Saint Croix", 17.7275, -64.7470),
                    "VN" to Triple("Ho Chi Minh City", 10.8230, 106.6296),
                    "VU" to Triple("Port-Vila", -17.7365, 168.3137),
                    "WF" to Triple("Mata-Utu", -13.2816, -176.1745),
                    "WS" to Triple("Apia", -13.8333, -171.7667),
                    "XK" to Triple("Pristina", 42.6727, 21.1669),
                    "YE" to Triple("Sanaa", 15.3545, 44.2065),
                    "ZA" to Triple("Johannesburg", -26.2023, 28.0436),
                    "ZM" to Triple("Lusaka", -15.4067, 28.2871),
                    "ZW" to Triple("Harare", -17.8277, 31.0534),
                )
            assertEquals(ServerDefaults.countryOverpassContinents.keys, towns.keys)
            for ((code, expectedEndpoint) in ServerDefaults.countryOverpassContinents) {
                val (town, lat, lon) = towns.getValue(code)
                val point = GeoPoint(lat, lon)
                assertEquals(code, CountryLanguages.countryCodeOf(point), "$code ($town)")
                val box = GeoBox(lon - 0.002, lat - 0.002, lon + 0.002, lat + 0.002)
                assertEquals(
                    expectedEndpoint,
                    ServerDefaults.overpassServersForBox(defaultServers, box).first(),
                    "$code ($town)",
                )
            }
        }

    @Test
    fun queryFiltersNameOnlyForNamedCategoriesAndAllowsUnnamedForUtilityKinds() {
        val berlin = GeoPoint(52.52, 13.405)
        val box = GeoBox(13.38, 52.50, 13.43, 52.54)
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyQuery = overpassCategoryQuery(pharmacy, box, berlin)
        assertTrue("""nwr["amenity"="pharmacy"][name](around:300,52.52,13.405);out center qt 200;""" in pharmacyQuery, pharmacyQuery)
        assertTrue("""nwr["amenity"="pharmacy"][name](around:1000,52.52,13.405);out center qt 200;""" in pharmacyQuery, pharmacyQuery)
        assertTrue("""nwr["amenity"="pharmacy"][name];out center qt 200;""" in pharmacyQuery, pharmacyQuery)

        val bars = assertNotNull(searchCategoryOf("bars"))
        val barsQuery = overpassCategoryQuery(bars, box, berlin)
        assertTrue("""nwr["amenity"="bar"][name](around:300,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)
        assertTrue("""nwr["amenity"="pub"][name](around:300,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)
        assertTrue("""nwr["amenity"="pub"][name](around:1000,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)

        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmQuery = overpassCategoryQuery(atm, box, berlin)
        assertTrue("""nwr["amenity"="atm"](around:300,52.52,13.405);out center qt 200;""" in atmQuery, atmQuery)
        assertTrue("[name]" !in atmQuery, atmQuery)
    }

    @Test
    fun parsesPharmaciesAndUnnamedAtmsWithBrandAddressAndHours() {
        val berlin = GeoPoint(52.5200, 13.4050)
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyBody =
            listOf(
                "node\t101\t52.5205\t13.4060\tLöwen Apotheke\t\t\tTorstraße\t99\t10119\tBerlin\tMo-Fr 08:00-19:00\tpharmacy",
                "probe\t\t\t\t42\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val pharmacyAnswer = assertNotNull(parseOverpassCategory(pharmacyBody, pharmacy, berlin))
        assertTrue(pharmacyAnswer.mapped)
        val p = pharmacyAnswer.places.single()
        assertEquals("Löwen Apotheke", p.name)
        assertEquals(OsmId(OsmType.Node, 101), p.osm)
        assertEquals("Torstraße 99, 10119 Berlin", p.address)
        assertEquals("Mo-Fr 08:00-19:00", p.openingHours)
        assertEquals("Pharmacy", p.category)

        val tokyo = GeoPoint(35.6762, 139.6503)
        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmBody =
            listOf(
                "node\t201\t35.6765\t139.6505\t\tSeven Bank\t\t\t\t\t\t\tatm",
                "node\t202\t35.6766\t139.6506\t\t\t\t\t\t\t\t24/7\tatm",
                "probe\t\t\t\t12\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val atmAnswer = assertNotNull(parseOverpassCategory(atmBody, atm, tokyo))
        assertEquals(listOf("Seven Bank", "ATM"), atmAnswer.places.map { it.name })
        assertEquals("24/7", atmAnswer.places[1].openingHours)

        // Incomplete response (truncated before "end") is rejected.
        assertNull(parseOverpassCategory("node\t101\t52.5205\t13.4060\tX\t\t\t\t\t\t\t\tpharmacy", pharmacy, berlin))
        // Empty response in an unmapped Europe area lets fetchOverpassCell hand over to the next server.
        val unmapped =
            assertNotNull(
                parseOverpassCategory("probe\t\t\t\t0\t\t\t\t\t\t\t\t\nend\t\t\t\t\t\t\t\t\t\t\t\t", pharmacy, berlin),
            )
        assertEquals(OverpassCellAnswer(emptyList(), mapped = false), unmapped)

        // Secondary preset tag (shop=chemist on "chemist" = [amenity=pharmacy, shop=chemist]) keeps its matched key/value.
        val chemist = assertNotNull(searchCategoryOf("chemist", listOf("en-GB", "en")))
        val chemistBody =
            listOf(
                "node\t301\t51.5080\t-0.1280\tBoots\t\t\t\t\t\t\t\t\tchemist",
                "probe\t\t\t\t10\t\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val chemistParsed = assertNotNull(parseOverpassCategory(chemistBody, chemist, GeoPoint(51.5072, -0.1276)))
        val boots = chemistParsed.places.single()
        assertEquals("shop", boots.key)
        assertEquals("chemist", boots.value)
    }

    @Test
    fun deduplicatesRepeatedElementsSortsNearestFirstAndCapsAt200() {
        val paris = GeoPoint(48.8566, 2.3522)
        val restaurant = assertNotNull(searchCategoryOf("restaurant"))
        val rows = ArrayList<String>()
        // Put 210 far rows first (1.5 km .. 3 km away), then duplicate IDs, then 2 close rows last.
        for (i in 1..210) {
            val lat = paris.lat + 0.015 + i * 0.0001
            rows += "node\t$i\t$lat\t${paris.lon}\tFar $i\t\t\t\t\t\t\t\trestaurant"
        }
        rows += "node\t900\t${paris.lat + 0.0040}\t${paris.lon}\tMid Bistro\t\t\t\t\t\t\t\trestaurant"
        rows += "node\t901\t${paris.lat + 0.0005}\t${paris.lon}\tNearest Café\t\t\t\t\t\t\t\trestaurant"
        // Repeated element across rings must not duplicate or overtake nearer ones.
        rows += "node\t901\t${paris.lat + 0.0005}\t${paris.lon}\tNearest Café\t\t\t\t\t\t\t\trestaurant"
        rows += "node\t1\t${paris.lat + 0.0151}\t${paris.lon}\tFar 1\t\t\t\t\t\t\t\trestaurant"
        rows += "probe\t\t\t\t50\t\t\t\t\t\t\t\t"
        rows += "end\t\t\t\t\t\t\t\t\t\t\t\t"

        val parsed = assertNotNull(parseOverpassCategory(rows.joinToString("\n"), restaurant, paris))
        assertEquals(OverpassCategorySearch.MAX_PLACES, parsed.places.size)
        assertEquals("Nearest Café", parsed.places[0].name)
        assertEquals("Mid Bistro", parsed.places[1].name)
        assertEquals("Far 1", parsed.places[2].name)
        assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 901) })
        assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 1) })
    }

    @Test
    fun searchCachesResultsPerBoxAndTagsForOneHour() =
        runTest {
            var hits = 0
            val body =
                "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy\n" +
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t\n" +
                    "end\t\t\t\t\t\t\t\t\t\t\t\t"
            val engine =
                MockEngine {
                    hits++
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            var now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val search =
                OverpassCategorySearch(HttpClient(engine), ServerFallback(clock, backOffOnFailure = true), { defaultServers }, clock)
            val tokyo = SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))

            val first = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            now += 45.minutes
            val second = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(1, hits)
            assertEquals(first.value, second.value)
            assertEquals("テスト薬局", first.value.single().name)

            now += 20.minutes
            search.search(pharmacy, tokyo)
            assertEquals(2, hits)
        }

    @Test
    fun queryPlacesProbeFirstGroupsTagsByRingAndMarksEachInnerRing() {
        val berlin = GeoPoint(52.52, 13.405)
        val box = GeoBox(13.38, 52.50, 13.43, 52.54)
        val bars = assertNotNull(searchCategoryOf("bars"))
        val query = overpassCategoryQuery(bars, box, berlin)

        val probeIdx = query.indexOf("make probe name=count(ways);out;")
        val bar300Idx = query.indexOf("""nwr["amenity"="bar"][name](around:300,52.52,13.405);out center qt 200;""")
        val pub300Idx = query.indexOf("""nwr["amenity"="pub"][name](around:300,52.52,13.405);out center qt 200;""")
        val ring1Idx = query.indexOf("make ring;out;")
        val bar1000Idx = query.indexOf("""nwr["amenity"="bar"][name](around:1000,52.52,13.405);out center qt 200;""")
        val pub1000Idx = query.indexOf("""nwr["amenity"="pub"][name](around:1000,52.52,13.405);out center qt 200;""")
        val ring2Idx = query.indexOf("make ring;out;", ring1Idx + 1)
        val barBoxIdx = query.indexOf("""nwr["amenity"="bar"][name];out center qt 200;""")
        val pubBoxIdx = query.indexOf("""nwr["amenity"="pub"][name];out center qt 200;""")
        val endIdx = query.indexOf("make end;out;")

        assertTrue(probeIdx in 0 until bar300Idx, query)
        assertTrue(bar300Idx < ring1Idx && pub300Idx in 0 until ring1Idx, query)
        assertTrue(ring1Idx < bar1000Idx && pub1000Idx in (ring1Idx + 1) until ring2Idx, query)
        assertTrue(ring2Idx < barBoxIdx && pubBoxIdx in (ring2Idx + 1) until endIdx, query)
    }

    @Test
    fun keepsCompletedInnerRingsWhenCutOffBeforeEndAndDiscardsUnfinishedTail() {
        val paris = GeoPoint(48.8566, 2.3522)
        val restaurant = assertNotNull(searchCategoryOf("restaurant"))
        val cutBody =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "node\t901\t48.8570\t2.3524\tBistro Ring 1\t\t\t\t\t\t\t\trestaurant",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                "node\t902\t48.8620\t2.3530\tBrasserie Ring 2\t\t\t\t\t\t\t\trestaurant",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                // Ring 3 started emitting and was cut off mid-line before "end".
                "node\t903\t48.8800\t2.3600\tFar Unfinished\t\t\t\t\t\t\t\trestaurant",
                "node\t904\t48.88",
            ).joinToString("\n")

        val parsed = assertNotNull(parseOverpassCategory(cutBody, restaurant, paris))
        assertTrue(parsed.mapped)
        assertEquals(listOf("Bistro Ring 1", "Brasserie Ring 2"), parsed.places.map { it.name })

        // Cut off during the first ring (before any "ring" marker) must be rejected so fallback can try another server.
        val cutInFirstRing =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "node\t901\t48.8570\t2.3524\tBistro Ring 1\t\t\t\t\t\t\t\trestaurant",
            ).joinToString("\n")
        assertNull(parseOverpassCategory(cutInFirstRing, restaurant, paris))

        // Cut off after empty inner rings (no places yet) must also fall back rather than return an empty answer.
        val cutWithEmptyInnerRings =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                "node\t903\t48.8800\t2.3600\tFar Unfinished\t\t\t\t\t\t\t\trestaurant",
            ).joinToString("\n")
        assertNull(parseOverpassCategory(cutWithEmptyInnerRings, restaurant, paris))

        // Multi-tag category deduplicates within a ring and across rings, and discards an unfinished outer ring.
        val bars = assertNotNull(searchCategoryOf("bars"))
        val multiTagCut =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "node\t10\t48.8567\t2.3523\tBar One\t\t\t\t\t\t\t\tbar",
                "node\t10\t48.8567\t2.3523\tBar One\t\t\t\t\t\t\t\tpub",
                "node\t11\t48.8569\t2.3525\tPub One\t\t\t\t\t\t\t\tpub",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                // Ring 2 repeated node/11 and cut off after bar before pub and "ring".
                "node\t11\t48.8569\t2.3525\tPub One\t\t\t\t\t\t\t\tbar",
                "node\t12\t48.8620\t2.3530\tUnfinished Ring 2 Bar\t\t\t\t\t\t\t\tbar",
            ).joinToString("\n")
        val barsParsed = assertNotNull(parseOverpassCategory(multiTagCut, bars, paris))
        assertEquals(listOf("Bar One", "Pub One"), barsParsed.places.map { it.name })
    }

    @Test
    fun cutOffPartialAnswerIsReturnedWithoutCachingAndCutFirstRingFallsBack() =
        runTest {
            val cutPartialBody =
                listOf(
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t",
                    "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy",
                    "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                    "node\t556\t35.6800\t139.6550\tUnfinished Ring 2\t\t\t\t\t\t\t\tpharmacy",
                ).joinToString("\n")
            val fullBody =
                listOf(
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t",
                    "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy",
                    "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                    "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                    "node\t557\t35.6900\t139.6600\t駅薬局\t\t\t\t\t\t\t\tpharmacy",
                    "end\t\t\t\t\t\t\t\t\t\t\t\t",
                ).joinToString("\n")
            var hits = 0
            val engine =
                MockEngine {
                    hits++
                    respond(
                        content = if (hits == 1) cutPartialBody else fullBody,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val search = OverpassCategorySearch(HttpClient(engine), ServerFallback(clock), { defaultServers }, clock)
            val tokyo = SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))

            val partial = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(listOf("テスト薬局"), partial.value.map { it.name })
            assertEquals(1, hits)

            // Partial answer was not cached, so the next search queries Overpass again and caches the complete answer.
            val full = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(listOf("テスト薬局", "駅薬局"), full.value.map { it.name })
            assertEquals(2, hits)

            val cached = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(full.value, cached.value)
            assertEquals(2, hits)

            // Cut off before any completed ring falls back to the next server.
            var fallbackHits = 0
            val cutFirstRing =
                listOf(
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t",
                    "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy",
                ).joinToString("\n")
            val fallbackEngine =
                MockEngine {
                    fallbackHits++
                    respond(
                        content = if (fallbackHits == 1) cutFirstRing else fullBody,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val fallbackSearch =
                OverpassCategorySearch(HttpClient(fallbackEngine), ServerFallback(clock), { defaultServers }, clock)
            val recovered =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    fallbackSearch.search(pharmacy, tokyo),
                )
            assertEquals(listOf("テスト薬局", "駅薬局"), recovered.value.map { it.name })
            assertEquals(2, fallbackHits)

            // Unmapped server (complete=true, mapped=false) followed by partial server (complete=false) must not cache.
            val unmappedBody = "probe\t\t\t\t0\t\t\t\t\t\t\t\t\nend\t\t\t\t\t\t\t\t\t\t\t\t"
            var unmappedPartialHits = 0
            val unmappedThenPartialEngine =
                MockEngine {
                    unmappedPartialHits++
                    respond(
                        content =
                            when (unmappedPartialHits) {
                                1 -> unmappedBody
                                2 -> cutPartialBody
                                else -> fullBody
                            },
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val unmappedThenPartialSearch =
                OverpassCategorySearch(HttpClient(unmappedThenPartialEngine), ServerFallback(clock), { defaultServers }, clock)
            val partialAfterUnmapped =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    unmappedThenPartialSearch.search(pharmacy, tokyo),
                )
            assertEquals(listOf("テスト薬局"), partialAfterUnmapped.value.map { it.name })
            assertEquals(2, unmappedPartialHits)
            val refetchedAfterUnmappedPartial =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    unmappedThenPartialSearch.search(pharmacy, tokyo),
                )
            assertEquals(listOf("テスト薬局", "駅薬局"), refetchedAfterUnmappedPartial.value.map { it.name })
            assertEquals(3, unmappedPartialHits)
        }

    @Test
    fun corridorSearchDoesNotShareCacheWithAreaSearch() =
        runTest {
            var hits = 0
            val engine =
                MockEngine {
                    hits++
                    val name = if (hits == 1) "Area Cafe" else "Corridor Cafe"
                    respond(
                        content =
                            "node\t$hits\t47.3762\t8.5403\t$name\t\t\t\t\t\t\t\tcafe\n" +
                                "probe\t\t\t\t80\t\t\t\t\t\t\t\t\n" +
                                "end\t\t\t\t\t\t\t\t\t\t\t\t",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val clock =
                object : Clock {
                    override fun now() = Instant.fromEpochSeconds(1_700_000_000)
                }
            val search = OverpassCategorySearch(HttpClient(engine), ServerFallback(clock), { defaultServers }, clock)
            val centre = GeoPoint(47.3762, 8.5403)
            val area = SearchArea(centre, zoom = 14.0, halfDiagonalMeters = 1_000.0)
            val box = overpassCategoryBox(area)
            val cafe = assertNotNull(searchCategoryOf("cafe"))

            val areaRes = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(cafe, area))
            val corrPoints = listOf(centre, GeoPoint(47.378, 8.542))
            val narrowRes =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    search.searchCorridor(cafe, listOf(CorridorBand(corrPoints, 300, 100)), box, centre),
                )
            val wideRes =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    search.searchCorridor(cafe, listOf(CorridorBand(corrPoints, 2500, 100)), box, centre),
                )
            val cachedNarrow =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    search.searchCorridor(cafe, listOf(CorridorBand(corrPoints, 300, 100)), box, centre),
                )
            assertEquals(3, hits)
            assertEquals("Area Cafe", areaRes.value.single().name)
            assertEquals("Corridor Cafe", narrowRes.value.single().name)
            assertEquals("Corridor Cafe", wideRes.value.single().name)
            assertEquals(narrowRes.value, cachedNarrow.value)
        }

    @Test
    fun corridorQueryAsksNarrowAndWideBandsInOneRequestAndDeduplicatesAcrossParts() =
        runTest {
            val cafe = assertNotNull(searchCategoryOf("cafe"))
            val p1 = GeoPoint(52.5200, 13.4000)
            val p2 = GeoPoint(52.5400, 13.4200)
            val p3 = GeoPoint(52.5800, 13.4600)
            val bands =
                listOf(
                    CorridorBand(listOf(p1, p2), 300, 100),
                    CorridorBand(listOf(p2, p3), 2500, 60),
                )
            val box = GeoBox(13.38, 52.50, 13.48, 52.60)
            val query = overpassCorridorQuery(cafe, bands, box, p1)
            val narrowIdx = query.indexOf("""nwr["amenity"="cafe"][name](around:300,52.52,13.4,52.54,13.42);out center qt 100;""")
            val ringIdx = query.indexOf("make ring;out;")
            val wideIdx = query.indexOf("""nwr["amenity"="cafe"][name](around:2500,52.54,13.42,52.58,13.46);out center qt 60;""")
            val endIdx = query.indexOf("make end;out;")
            assertTrue(narrowIdx in 0 until ringIdx, query)
            assertTrue(ringIdx < wideIdx && wideIdx < endIdx, query)

            // Duplicate OSM ID returned in both parts is emitted once and >200 unique rows are kept.
            val rows = ArrayList<String>()
            for (i in 1..220) {
                val lat = 52.52 + i * 0.0002
                rows += "node\t$i\t$lat\t13.4000\tCafe $i\t\t\t\t\t\t\t\tcafe"
            }
            rows += "node\t1\t52.5202\t13.4000\tCafe 1\t\t\t\t\t\t\t\tcafe"
            rows += "probe\t\t\t\t40\t\t\t\t\t\t\t\t"
            rows += "end\t\t\t\t\t\t\t\t\t\t\t\t"
            val parsed = assertNotNull(parseOverpassCategory(rows.joinToString("\n"), cafe, p1, maxPlaces = Int.MAX_VALUE))
            assertEquals(220, parsed.places.size)
            assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 1) })
        }

    @Test
    fun searchControllerClearsOverpassErrorCooldownsOnUserSearchWhileKeeping429Limits() =
        runTest {
            var now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now() = now
                }
            val fallback = ServerFallback(clock, backOffOnFailure = true)
            val hits = mutableListOf<String>()
            var failPrimaryWith = HttpStatusCode.BadGateway
            val engine =
                MockEngine { request ->
                    hits += request.url.host
                    when (request.url.host) {
                        "primary.example" -> {
                            when (failPrimaryWith) {
                                HttpStatusCode.OK -> {
                                    respond(
                                        content =
                                            "node\t1\t52.5200\t13.4050\tPrimary Cafe\t\t\t\t\t\t\t\tcafe\n" +
                                                "probe\t\t\t\t80\t\t\t\t\t\t\t\t\n" +
                                                "end\t\t\t\t\t\t\t\t\t\t\t\t",
                                        status = HttpStatusCode.OK,
                                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                                    )
                                }

                                HttpStatusCode.TooManyRequests -> {
                                    respond(
                                        content = "rate limit",
                                        status = HttpStatusCode.TooManyRequests,
                                        headers = headersOf(HttpHeaders.RetryAfter, "60"),
                                    )
                                }

                                else -> {
                                    respondError(failPrimaryWith)
                                }
                            }
                        }

                        else -> {
                            respondError(HttpStatusCode.BadGateway)
                        }
                    }
                }
            val servers = listOf("https://primary.example/api/interpreter", "https://backup.example/api/interpreter")
            val search =
                HttpPlaceSearch(
                    client = HttpClient(engine),
                    photonServers = { emptyList() },
                    pinakesServers = { emptyList() },
                    language = { "en" },
                    clock = clock,
                    overpassServers = { servers },
                    overpassFallback = fallback,
                    io = Dispatchers.Unconfined,
                )
            val recents =
                object : RecentSearchStore {
                    override val entries = kotlinx.coroutines.flow.MutableStateFlow<List<RecentSearch>>(emptyList())

                    override fun add(entry: RecentSearch) {}

                    override fun remove(entry: RecentSearch) {}

                    override fun clear() {}
                }
            val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
            try {
                val controller = SearchController(search, recents, controllerScope, io = Dispatchers.Unconfined)
                val area = SearchArea(GeoPoint(52.52, 13.405), zoom = 14.0, halfDiagonalMeters = 1_500.0)

                suspend fun awaitOverpass(expected: SourceState) {
                    withContext(Dispatchers.Default) {
                        withTimeout(5.seconds) {
                            controller.state.first { it.overpass == expected }
                        }
                    }
                }

                // Another caller (layer / offline area) puts primary.example into a 30 s error cooldown.
                fallback.attempt("https://primary.example/api/interpreter") { throw okio.IOException("timeout") }
                val directSkipped = fallback.attempt("https://primary.example/api/interpreter") { "ok" }
                assertEquals(ServerAttempt.Skipped, directSkipped)

                // Primary recovers; tapping a category tile clears error cooldowns and hits primary immediately.
                failPrimaryWith = HttpStatusCode.OK
                hits.clear()
                controller.searchKind(SearchGridKind("Cafés"), area)
                awaitOverpass(SourceState.Answered)
                assertEquals(listOf("primary.example"), hits)
                assertEquals(
                    listOf("Primary Cafe"),
                    controller.state.value.results
                        .map { it.place.title },
                )

                // An HTTP 429 Retry-After limit is NOT cleared by starting a new search on a fresh area.
                failPrimaryWith = HttpStatusCode.TooManyRequests
                fallback.attempt("https://primary.example/api/interpreter") { throw SearchHttpException(429, 60.seconds) }
                hits.clear()
                val shiftedArea = SearchArea(GeoPoint(52.56, 13.45), zoom = 14.0, halfDiagonalMeters = 1_500.0)
                controller.mapMovedByUser()
                controller.searchThisArea(shiftedArea)
                awaitOverpass(SourceState.Unreachable)
                assertEquals(listOf("backup.example"), hits)
            } finally {
                controllerScope.cancel()
            }
        }

    @Test
    fun serverFallbackSkipsErrorCooldownWhileOfflineOrInOfflineMode() =
        runTest {
            var now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now() = now
                }
            var connected = false
            val fallback = ServerFallback(clock, backOffOnFailure = true, hasNetwork = { connected })
            val server = "https://ovp.example/api/interpreter"

            // Three connection failures while offline do not mark the server as failing.
            repeat(3) {
                assertEquals(ServerAttempt.Failed, fallback.attempt(server) { throw okio.IOException("no signal") })
            }
            connected = true
            val afterReconnect = fallback.attempt(server) { "ok" }
            assertEquals(ServerAttempt.Answered("ok"), afterReconnect)

            // OfflineMode blocking a request also never triggers error cooldown.
            OfflineMode.set(true)
            try {
                assertEquals(
                    ServerAttempt.Failed,
                    fallback.attempt(server) {
                        throw to.pubky.maps.net
                            .OfflineModeException("ovp.example")
                    },
                )
            } finally {
                OfflineMode.set(false)
            }
            assertEquals(ServerAttempt.Answered("ok"), fallback.attempt(server) { "ok" })
        }

    @Test
    fun chargerAndFuelCategoriesFetchAndParseOsmFactsWhileOtherCategoriesStayLean() {
        val berlin = GeoPoint(52.52, 13.405)
        val box = overpassCategoryBox(SearchArea(berlin, zoom = 14.0, halfDiagonalMeters = 1_500.0))

        val cafeQuery = overpassCategoryQuery(searchCategoryOf("cafe")!!, box, berlin)
        assertTrue("\"socket:type2\"" !in cafeQuery)
        assertTrue("\"fuel:diesel\"" !in cafeQuery)

        val charger = assertNotNull(searchCategoryOf("charging"))
        val chargerQuery = overpassCategoryQuery(charger, box, berlin)
        assertTrue("\"socket:type2_combo\"" in chargerQuery)
        assertTrue("\"socket:type2_combo:output\"" in chargerQuery)
        assertTrue("\"fee\"" in chargerQuery)
        val chargerExtras = extraDetailKeysFor(charger)
        val chargerCols =
            chargerExtras.joinToString("\t") { key ->
                when (key) {
                    "fee" -> "yes"
                    "payment:contactless" -> "yes"
                    "socket:type2_combo" -> "2"
                    "socket:type2_combo:output" -> "150 kW"
                    else -> ""
                }
            }
        val chargerCsv =
            "probe\t0\t0\t0\t42\t\t\t\t\t\t\t\t" + "\t".repeat(chargerExtras.size) + "\n" +
                "node\t555\t52.521\t13.406\tFastned\tFastned\tFastned\t\t\t\tBerlin\t24/7\tcharging_station\t$chargerCols\n" +
                "end\t0\t0\t0\t\t\t\t\t\t\t\t\t" + "\t".repeat(chargerExtras.size) + "\n"
        val parsedChargers = assertNotNull(parseOverpassCategory(chargerCsv, charger, berlin)).places
        assertEquals(1, parsedChargers.size)
        assertEquals("charging_station", parsedChargers.single().facts["amenity"])
        assertEquals("150 kW", parsedChargers.single().facts["socket:type2_combo:output"])
        assertEquals("yes", parsedChargers.single().facts["payment:contactless"])

        val fuel = assertNotNull(searchCategoryOf("fuel"))
        val fuelQuery = overpassCategoryQuery(fuel, box, berlin)
        assertTrue("\"fuel:diesel\"" in fuelQuery)
        assertTrue("\"fuel:lpg\"" in fuelQuery)
        assertTrue("\"fuel:adblue\"" in fuelQuery)
        val fuelExtras = extraDetailKeysFor(fuel)
        assertTrue("fuel:octane_87" in fuelExtras)
        assertTrue("fuel:octane_92" in fuelExtras)
        val fuelCols =
            fuelExtras.joinToString("\t") { key ->
                when (key) {
                    "fuel:diesel" -> "yes"
                    "fuel:octane_92" -> "yes"
                    "fuel:octane_87" -> "yes"
                    "fuel:lpg" -> "yes"
                    "fuel:adblue" -> "yes"
                    "payment:dkv" -> "yes"
                    else -> ""
                }
            }
        val fuelCsv =
            "probe\t0\t0\t0\t42\t\t\t\t\t\t\t\t" + "\t".repeat(fuelExtras.size) + "\n" +
                "node\t556\t52.522\t13.407\tShell\tShell\tShell\t\t\t\tBerlin\t\tfuel\t$fuelCols\n" +
                "end\t0\t0\t0\t\t\t\t\t\t\t\t\t" + "\t".repeat(fuelExtras.size) + "\n"
        val parsedFuel = assertNotNull(parseOverpassCategory(fuelCsv, fuel, berlin)).places
        assertEquals(1, parsedFuel.size)
        assertEquals("yes", parsedFuel.single().facts["fuel:lpg"])
        assertEquals("yes", parsedFuel.single().facts["fuel:adblue"])
        assertEquals("yes", parsedFuel.single().facts["fuel:octane_92"])
        assertEquals("yes", parsedFuel.single().facts["fuel:octane_87"])
        assertEquals("yes", parsedFuel.single().facts["payment:dkv"])
        assertEquals(
            listOf("Diesel", "Petrol 92", "Petrol 87", "LPG", "AdBlue"),
            OsmDetails.from(parsedFuel.single().facts)?.fuels,
        )
    }

    @Test
    fun overnightAsksCarParksOnlyWhereMotorhomesMayParkAndLeavesOutClosedOrRefusedPlaces() {
        val annecy = GeoPoint(45.899, 6.129)
        val box = overpassCategoryBox(SearchArea(annecy, zoom = 13.0, halfDiagonalMeters = 3_000.0))
        val overnight = assertNotNull(searchCategoryOf("overnight"))

        val query = overpassCategoryQuery(overnight, box, annecy)
        assertTrue(
            "nwr[\"amenity\"=\"parking\"][\"motorhome\"~\"^(designated|yes)$\",i]" +
                "[\"access\"!~\"^(customers|no|private)$\",i][\"overnight\"!~\"^(no)$\",i][\"camping\"!~\"^(no)$\",i](around:" in query,
            query,
        )
        assertTrue(
            "nwr[\"tourism\"=\"camp_site\"][\"access\"!~\"^(no|private)$\",i]" +
                "[\"motorhome\"!~\"^(no)$\",i][\"caravans\"!~\"^(no)$\",i][\"caravan\"!~\"^(no)$\",i](around:" in query,
            query,
        )
        assertTrue("nwr[\"tourism\"=\"caravan_site\"](around:" in query, query)
        val corridor =
            overpassCorridorQuery(overnight, listOf(CorridorBand(listOf(annecy, GeoPoint(45.95, 6.2)), 2_500, 60)), box, annecy)
        assertTrue(
            "nwr[\"amenity\"=\"parking\"][\"motorhome\"~\"^(designated|yes)$\",i]" +
                "[\"access\"!~\"^(customers|no|private)$\",i][\"overnight\"!~\"^(no)$\",i][\"camping\"!~\"^(no)$\",i](around:2500," in
                corridor,
            corridor,
        )

        // Other categories ask as before.
        assertTrue("!~" !in overpassCategoryQuery(assertNotNull(searchCategoryOf("parking")), box, annecy))

        // Special characters in tag rule values are escaped for Overpass regexes.
        val special =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "charging_station")),
                kind = PlaceKind.Fuel,
                tagFacts = mapOf(OsmTag(" Amenity ", "Charging_Station") to TagFacts(required = mapOf("socket:type2" to setOf("yes+1")))),
            )
        assertTrue("[\"socket:type2\"~\"^(yes\\\\+1)$\",i]" in overpassCategoryQuery(special, box, annecy))

        val extras = extraDetailKeysFor(overnight)
        assertTrue(listOf("motorhome", "caravans", "caravan", "access", "overnight", "camping").all { it in extras })

        fun row(
            id: Long,
            name: String,
            tourism: String,
            amenity: String,
            facts: Map<String, String>,
        ): String =
            "node\t$id\t45.9\t6.13\t$name\t\t\t\t\t\t\t\t$tourism\t$amenity\t" +
                extras.joinToString("\t") { facts[it].orEmpty() }
        val empty = "\t".repeat(extras.size + 1)
        val csv =
            listOf(
                "probe\t0\t0\t0\t42\t\t\t\t\t\t\t\t$empty",
                row(1, "Aire du Lac", "caravan_site", "", mapOf("fee" to "yes")),
                row(2, "Camping Plage", "camp_site", "", emptyMap()),
                row(3, "Tents Only", "camp_site", "", mapOf("caravans" to "no")),
                row(4, "No Vans Camping", "camp_site", "", mapOf("motorhome" to "No")),
                row(5, "Parking du Port", "", "parking", mapOf("motorhome" to "yes")),
                row(6, "Parking Gare", "", "parking", emptyMap()),
                row(7, "P+R Sud", "", "parking", mapOf("motorhome" to "no")),
                row(8, "Camping Privé", "camp_site", "", mapOf("access" to "private")),
                row(9, "Camping Fermé", "camp_site", "", mapOf("access" to "no")),
                row(10, "Camping Sans Caravane", "camp_site", "", mapOf("caravan" to "no")),
                row(11, "Parking Privé", "", "parking", mapOf("motorhome" to "yes", "access" to "private")),
                row(12, "Parking Clients", "", "parking", mapOf("motorhome" to "yes", "access" to "customers")),
                row(13, "Parking Jour", "", "parking", mapOf("motorhome" to "yes", "overnight" to "no")),
                row(14, "Parking Sans Camping", "", "parking", mapOf("motorhome" to "yes", "camping" to "no")),
                "end\t0\t0\t0\t\t\t\t\t\t\t\t\t$empty",
            ).joinToString("\n")
        val parsed = assertNotNull(parseOverpassCategory(csv, overnight, annecy)).places
        assertEquals(setOf("Aire du Lac", "Camping Plage", "Parking du Port"), parsed.map { it.name }.toSet())
        assertEquals("yes", parsed.single { it.name == "Parking du Port" }.facts["motorhome"])
    }

    @Test
    fun parseOverpassCategorySplitsSemicolonTagCellsAndPreservesFullTagValue() {
        val annecy = GeoPoint(45.899, 6.129)
        val overnight = OVERNIGHT_CATEGORY
        val extras = extraDetailKeysFor(overnight)

        fun row(
            id: Long,
            name: String,
            tourism: String,
            amenity: String,
            facts: Map<String, String>,
        ): String =
            "node\t$id\t45.9\t6.13\t$name\t\t\t\t\t\t\t\t$tourism\t$amenity\t" +
                extras.joinToString("\t") { facts[it].orEmpty() }
        val empty = "\t".repeat(extras.size + 1)
        val csv =
            listOf(
                "probe\t0\t0\t0\t42\t\t\t\t\t\t\t\t$empty",
                row(1, "Mixte Refused Camp", "camp_site;caravan_site", "", mapOf("caravans" to "no")),
                row(2, "Mixte Open Aire", "caravan_site;camp_site", "", mapOf("fee" to "no")),
                row(3, "Parking Dump Only", "", "parking;sanitary_dump_station", emptyMap()),
                row(4, "Parking Dump Vans", "", "parking;sanitary_dump_station", mapOf("motorhome" to "yes")),
                "end\t0\t0\t0\t\t\t\t\t\t\t\t\t$empty",
            ).joinToString("\n")
        val parsed = assertNotNull(parseOverpassCategory(csv, overnight, annecy)).places
        assertEquals(setOf("Mixte Open Aire", "Parking Dump Vans"), parsed.map { it.name }.toSet())

        val mixte = parsed.single { it.name == "Mixte Open Aire" }
        assertEquals("caravan_site;camp_site", mixte.value)
        assertEquals("caravan_site;camp_site", mixte.facts["tourism"])
        assertEquals("Caravan site", mixte.category)
        val dump = parsed.single { it.name == "Parking Dump Vans" }
        assertEquals("parking;sanitary_dump_station", dump.value)
        assertEquals("parking;sanitary_dump_station", dump.facts["amenity"])
    }

    @Test
    fun overpassCategoryQueryEmitsAllRulesWhenTagFactsKeysDifferByCaseOrWhitespace() {
        val berlin = GeoPoint(52.5200, 13.4050)
        val box = GeoBox(13.390, 52.510, 13.420, 52.530)
        val merged =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "parking"), OsmTag(" Amenity ", "Parking")),
                kind = PlaceKind.Parking,
                requiredFacts = mapOf(" Access " to setOf(" YES ")),
                tagFacts =
                    mapOf(
                        OsmTag("amenity", "parking") to TagFacts(required = mapOf(" Motorhome " to setOf(" Yes "))),
                        OsmTag(" Amenity ", "Parking") to TagFacts(refused = mapOf(" Fee " to setOf(" YES "))),
                    ),
            )
        val query = overpassCategoryQuery(merged, box, berlin)
        assertTrue("[\"access\"=\"yes\"]" in query, query)
        assertTrue("[\"motorhome\"~\"^(yes)$\",i]" in query, query)
        assertTrue("[\"fee\"!~\"^(yes)$\",i]" in query, query)
        assertEquals(3, query.split("nwr[\"amenity\"=\"parking\"]").size - 1, query)
        assertTrue(listOf("park_ride", "motorhome", "fee").all { it in extraDetailKeysFor(merged) })

        val multiTag =
            SearchCategory(
                tags = listOf(OsmTag(" Tourism ", "Camp_Site"), OsmTag(" Amenity ", "Parking"), OsmTag("amenity", "parking")),
                kind = PlaceKind.CaravanSite,
                tagFacts =
                    mapOf(
                        OsmTag("amenity", "parking") to TagFacts(required = mapOf(" Motorhome " to setOf(" Yes "))),
                        OsmTag(" Amenity ", "Parking") to TagFacts(refused = mapOf(" Fee " to setOf(" YES "))),
                    ),
            )
        val extras = extraDetailKeysFor(multiTag)
        val emptyCols = "\t".repeat(extras.size + 1)
        val csv =
            listOf(
                "probe\t0\t0\t0\t42\t\t\t\t\t\t\t\t$emptyCols",
                "node\t1\t52.52\t13.40\tFree Camper Park\t\t\t\t\t\t\t\t\tparking\t" +
                    extras.joinToString("\t") { if (it == "motorhome") "yes" else "" },
                "node\t2\t52.521\t13.401\tPaid Camper Park\t\t\t\t\t\t\t\t\tparking\t" +
                    extras.joinToString("\t") {
                        when (it) {
                            "motorhome" -> "yes"
                            "fee" -> "yes"
                            else -> ""
                        }
                    },
                "end\t0\t0\t0\t\t\t\t\t\t\t\t\t$emptyCols",
            ).joinToString("\n")
        val parsed = assertNotNull(parseOverpassCategory(csv, multiTag, berlin)).places
        assertEquals(listOf("Free Camper Park"), parsed.map { it.name })
        assertEquals("amenity", parsed.single().key)
    }

    @Test
    fun blankRuleValuesNeverReachOverpassAndMatchOfflineResults() =
        runTest {
            val berlin = GeoPoint(52.5200, 13.4050)
            val box = GeoBox(13.390, 52.510, 13.420, 52.530)
            val area = SearchArea(berlin, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = box)

            val categoryWithBlanks =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "parking")),
                    kind = PlaceKind.Parking,
                    requiredFacts = mapOf(" Access " to setOf(" YES ", " ")),
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to
                                TagFacts(
                                    required = mapOf(" Motorhome " to setOf(" Yes ", " ")),
                                    refused = mapOf(" Fee " to setOf(" YES ", " "), " Lit " to setOf(" ")),
                                ),
                        ),
                )
            val query = overpassCategoryQuery(categoryWithBlanks, box, berlin)
            val corridor = overpassCorridorQuery(categoryWithBlanks, listOf(CorridorBand(listOf(berlin), 500, 20)), box, berlin)
            for (built in listOf(query, corridor)) {
                assertTrue("[\"access\"=\"yes\"]" in built, built)
                assertTrue("[\"motorhome\"~\"^(yes)$\",i]" in built, built)
                assertTrue("[\"fee\"!~\"^(yes)$\",i]" in built, built)
                assertTrue("(|" !in built && "|)" !in built && "\"\"" !in built, built)
                assertTrue("[\"lit\"" !in built, built)
            }

            // Same places evaluated online (parseOverpassCategory) and offline (searchCategoryByRules)
            val extras = extraDetailKeysFor(categoryWithBlanks)
            val probeRow = (listOf("probe", "0", "0", "0", "42") + List(7 + 1 + extras.size) { "" }).joinToString("\t")
            val endRow = (listOf("end", "0", "0", "0") + List(8 + 1 + extras.size) { "" }).joinToString("\t")

            fun csvRow(
                id: Long,
                name: String,
                facts: Map<String, String>,
            ): String =
                (
                    listOf("node", "$id", "52.520$id", "13.405$id", name) +
                        List(7) { "" } +
                        listOf("parking") +
                        extras.map { facts[it].orEmpty() }
                ).joinToString("\t")

            val candidateFacts =
                listOf(
                    Triple(1L, "Admitted Camper Park", mapOf("access" to "yes", "motorhome" to "yes")),
                    Triple(2L, "Paid Camper Park", mapOf("access" to "yes", "motorhome" to "yes", "fee" to "yes")),
                    Triple(3L, "No Access Park", mapOf("motorhome" to "yes")),
                    Triple(4L, "Mixed No Park", mapOf("access" to "yes", "motorhome" to "yes;no")),
                )
            val csv =
                (
                    listOf(probeRow) +
                        candidateFacts.map { (id, name, facts) -> csvRow(id, name, facts) } +
                        endRow
                ).joinToString("\n")
            val onlineNames = assertNotNull(parseOverpassCategory(csv, categoryWithBlanks, berlin)).places.map { it.name }

            val fakeOffline =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> =
                        candidateFacts
                            .map { (id, name, facts) ->
                                OfflinePlace(
                                    name = name,
                                    osm = OsmId(OsmType.Node, id),
                                    key = "amenity",
                                    value = "parking",
                                    category = "Parking",
                                    point = GeoPoint(52.520 + id * 0.0001, 13.405),
                                    facts = facts,
                                )
                            }.filter { it.facts.matchesRequiredFacts(requiredFacts) }
                }
            val offlineNames =
                fakeOffline
                    .searchCategoryByRules(categoryWithBlanks, area)
                    .orEmpty()
                    .filter { categoryWithBlanks.admits(it.key, it.value, it.facts) }
                    .map { it.name }
            assertEquals(listOf("Admitted Camper Park"), onlineNames)
            assertEquals(offlineNames, onlineNames)

            // Non-empty required rule containing only blanks is unsatisfiable both online and offline.
            val impossibleRequired =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "fuel")),
                    kind = PlaceKind.Fuel,
                    requiredFacts = mapOf("fuel:lpg" to setOf(" ")),
                )
            val impossibleQuery = overpassCategoryQuery(impossibleRequired, box, berlin)
            assertTrue("nwr[" !in impossibleQuery, impossibleQuery)
            assertTrue("[\"fuel:lpg\"" !in impossibleQuery, impossibleQuery)
            assertEquals(emptyList(), fakeOffline.searchCategoryByRules(impossibleRequired, area))

            val partialImpossibleTagRule =
                SearchCategory(
                    tags = listOf(OsmTag("tourism", "caravan_site"), OsmTag("amenity", "parking")),
                    kind = PlaceKind.CaravanSite,
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to TagFacts(required = mapOf("motorhome" to setOf(" "))),
                        ),
                )
            val partialQuery = overpassCategoryQuery(partialImpossibleTagRule, box, berlin)
            assertTrue("nwr[\"tourism\"=\"caravan_site\"]" in partialQuery, partialQuery)
            assertTrue("nwr[\"amenity\"=\"parking\"]" !in partialQuery, partialQuery)
            assertTrue("[\"motorhome\"" !in partialQuery, partialQuery)
        }
}
