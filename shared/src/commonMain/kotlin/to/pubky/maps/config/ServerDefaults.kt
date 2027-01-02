package to.pubky.maps.config

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.search.CountryLanguages

/** The servers the app starts with. Every default server address lives here. */
object ServerDefaults {
    /**
     * The credit for OpenStreetMap data (ODbL). Settings always list it, and a map style the user adds
     * carries it, since nearly every web map style draws OSM data.
     */
    val openStreetMap =
        AttributionLink("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")
    private val openFreeMap = AttributionLink("OpenFreeMap", "https://openfreemap.org")
    private val openMapTiles = AttributionLink("© OpenMapTiles", "https://www.openmaptiles.org/")
    private val versaTiles = AttributionLink("VersaTiles", "https://versatiles.org")

    private val openFreeMapCredits = listOf(openFreeMap, openMapTiles, openStreetMap)
    private val versaTilesCredits = listOf(versaTiles, openStreetMap)

    /** The credits of the downloaded regions' map: OpenMapTiles tiles of OpenStreetMap data, the world map cut by VersaTiles. */
    val regionsAttribution = listOf(openMapTiles, openStreetMap, versaTiles)

    /**
     * Credits for Overture Maps places (`<region>.overture.db`): Overture Maps Foundation
     * (CDLA-Permissive-2.0), Foursquare OS Places (Apache-2.0, including its NOTICE.txt) and
     * AllThePlaces (CC0-1.0).
     */
    val overtureAttribution =
        listOf(
            AttributionLink("Overture Maps Foundation (CDLA-Permissive-2.0)", "https://docs.overturemaps.org/attribution/"),
            AttributionLink(
                "Foursquare OS Places (Apache-2.0; Copyright 2024 Foursquare Labs, Inc.)",
                "https://opensource.foursquare.com/places-notice-txt/",
            ),
            AttributionLink("AllThePlaces (CC0-1.0)", "https://alltheplaces.xyz/"),
        )

    /** Search results come from Photon's OpenStreetMap index (komoot's public server by default). */
    val photon = AttributionLink("Search: Photon by komoot", "https://photon.komoot.io")

    /** Routes from FOSSGIS' Valhalla server; its terms ask for a way to report errors in OSM's data. */
    val fossgisRouting =
        AttributionLink("Routing: Valhalla by FOSSGIS", "https://www.fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen")

    // The Layers panel's tiles. Each credit shows in Map data while its layer is drawn.
    private val terrainTiles =
        AttributionLink(
            "Terrain Tiles (Mapzen, AWS)",
            "https://github.com/tilezen/joerd/blob/master/docs/attribution.md",
            chipLabel = "Terrain Tiles",
        )
    private val mapterhorn = AttributionLink("© Mapterhorn", "https://mapterhorn.com/attribution")
    private val swisstopo =
        AttributionLink(
            "© swisstopo",
            "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices",
        )
    private val ignFrance = AttributionLink("© IGN", "https://cartes.gouv.fr/cgu")
    private val basemapAt = AttributionLink("© basemap.at", "https://basemap.at")
    private val pdok = AttributionLink("© PDOK / Beeldmateriaal", "https://www.pdok.nl")
    private val pnoa = AttributionLink("© IGN España (PNOA)", "https://www.ign.es")
    private val berlinAerial =
        AttributionLink(
            "© Geoportal Berlin",
            "https://www.govdata.de/dl-de/zero-2-0",
            chipLabel = "© Berlin",
        )
    private val nrwAerial = AttributionLink("© Geobasis NRW", "https://www.bezreg-koeln.nrw.de/geobasis-nrw")
    private val bavariaAerial =
        AttributionLink(
            "© Bayerische Vermessungsverwaltung (CC BY 4.0)",
            "https://geodatenonline.bayern.de",
            chipLabel = "© Bayern",
        )
    private val hamburgAerial =
        AttributionLink(
            "© LGV Hamburg (dl-de/by-2-0)",
            "https://www.hamburg.de/bsw/landesbetrieb-geoinformation-und-vermessung",
            chipLabel = "© LGV Hamburg",
        )
    private val bremenAerial =
        AttributionLink(
            "© Landesamt GeoInformation Bremen (CC BY 4.0)",
            "https://www.geo.bremen.de",
            chipLabel = "© Bremen",
        )
    private val bwAerial =
        AttributionLink(
            "© LGL-BW (dl-de/by-2-0)",
            "https://www.lgl-bw.de/impressum",
            chipLabel = "© LGL-BW",
        )
    private val hesseAerial =
        AttributionLink(
            "© HVBG Hessen (dl-de/zero-2-0)",
            "https://hvbg.hessen.de",
            chipLabel = "© HVBG",
        )
    private val lowerSaxonyAerial =
        AttributionLink(
            "© GeoBasis-DE/LGLN (CC BY 4.0)",
            "https://ni-lgln-opengeodata.hub.arcgis.com/",
            chipLabel = "© LGLN",
        )
    private val shAerial =
        AttributionLink(
            "© GeoBasis-DE/LVermGeo SH (CC BY 4.0)",
            "https://www.schleswig-holstein.de/lvermgeo",
            chipLabel = "© LVermGeo SH",
        )
    private val brandenburgAerial =
        AttributionLink(
            "© GeoBasis-DE/LGB (dl-de/by-2-0)",
            "https://geobasis-bb.de",
            chipLabel = "© LGB",
        )
    private val saxonyAerial =
        AttributionLink(
            "© GeoSN (dl-de/by-2-0)",
            "https://www.geosn.sachsen.de",
            chipLabel = "© GeoSN",
        )
    private val saxonyAnhaltAerial =
        AttributionLink(
            "© GeoBasis-DE/LVermGeo LSA (dl-de/by-2-0)",
            "https://www.lvermgeo.sachsen-anhalt.de",
            chipLabel = "© LVermGeo LSA",
        )
    private val mvAerial =
        AttributionLink(
            "© GeoBasis-DE/M-V (CC BY 4.0)",
            "https://www.laiv-mv.de/",
            chipLabel = "© GeoBasis-DE/M-V",
        )
    private val rlpAerial =
        AttributionLink(
            "© GeoBasis-DE/LVermGeoRP (dl-de/by-2-0)",
            "https://www.lvermgeo.rlp.de/",
            chipLabel = "© LVermGeoRP",
        )
    private val saarlandAerial =
        AttributionLink(
            "© LVGL Saarland (dl-de/by-2-0)",
            "https://www.saarland.de/lvgl",
            chipLabel = "© LVGL",
        )
    private val thuringiaAerial =
        AttributionLink(
            "© GDI-Th / TLBG (CC BY 4.0)",
            "https://tlbg.thueringen.de",
            chipLabel = "© TLBG",
        )
    private val venetoAerial =
        AttributionLink(
            "© Regione del Veneto (IODL 2.0)",
            "https://idt2.regione.veneto.it/",
            chipLabel = "© Veneto",
        )
    private val southTyrolAerial =
        AttributionLink(
            "© Autonome Provinz Bozen (CC BY 4.0)",
            "https://geoservices.buergernetz.bz.it/geokatalog",
            chipLabel = "© Bozen",
        )
    private val lombardyAerial =
        AttributionLink(
            "© Regione Lombardia (CC BY 4.0)",
            "https://www.geoportale.regione.lombardia.it/",
            chipLabel = "© Lombardia",
        )
    private val finlandAerial =
        AttributionLink(
            "© Maanmittauslaitos (CC BY 4.0)",
            "https://www.maanmittauslaitos.fi/en",
            chipLabel = "© MML Finland",
        )
    private val stockholmAerial =
        AttributionLink(
            "© Stockholms stad (CC0)",
            "https://dataportalen.stockholm.se/",
            chipLabel = "© Stockholm",
        )
    private val gothenburgAerial =
        AttributionLink(
            "© Göteborgs Stad (CC0)",
            "https://catalog.goteborg.se/catalog/6/datasets/892",
            chipLabel = "© Göteborg",
        )
    private val actAerial =
        AttributionLink(
            "© ACT Government / Aerometrex",
            "https://www.actmapi.act.gov.au/home",
            chipLabel = "© ACTmapi",
        )
    private val qldAerial =
        AttributionLink(
            "© State of Queensland (CC BY 4.0)",
            "https://www.data.qld.gov.au/dataset/queensland-imagery-latest-state-program-public-basemap-service",
            chipLabel = "© Queensland",
        )
    private val melbourneAerial =
        AttributionLink(
            "© City of Melbourne (CC BY 4.0)",
            "https://data.melbourne.vic.gov.au/explore/dataset/2020-aerial-imagery-true-ortho/information/",
            chipLabel = "© Melbourne",
        )
    private val tasmaniaAerial =
        AttributionLink(
            "© State of Tasmania (LISTmap)",
            "https://www.thelist.tas.gov.au/",
            chipLabel = "© LIST Tasmania",
        )
    private val torontoAerial =
        AttributionLink(
            "© City of Toronto (OGL)",
            "https://open.toronto.ca/open-data-license/",
            chipLabel = "© Toronto",
        )
    private val saoPauloAerial =
        AttributionLink(
            "© Prefeitura de São Paulo / GeoSampa (CC BY-SA 4.0)",
            "https://geosampa.prefeitura.sp.gov.br/",
            chipLabel = "© GeoSampa",
        )
    private val rioAerial =
        AttributionLink(
            "© Prefeitura do Rio de Janeiro (IPP)",
            "https://www.rio.rj.gov.br/web/ipp",
            chipLabel = "© Rio IPP",
        )
    private val curitibaAerial =
        AttributionLink(
            "© IPPUC Curitiba",
            "https://geocuritiba.ippuc.org.br/",
            chipLabel = "© IPPUC",
        )
    private val flandersAerial =
        AttributionLink(
            "© Digitaal Vlaanderen",
            "https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/" +
                "gebruiksrecht-en-privacyverklaring-geografische-webdiensten",
            chipLabel = "© Vlaanderen",
        )
    private val polandAerial =
        AttributionLink(
            "© GUGiK (Geoportal.gov.pl)",
            "https://www.geoportal.gov.pl",
            chipLabel = "© GUGiK",
        )
    private val japanGsi =
        AttributionLink(
            "Geospatial Information Authority of Japan (GSI)",
            "https://maps.gsi.go.jp/development/ichiran.html",
            chipLabel = "GSI Japan",
        )
    private val nswAerial =
        AttributionLink(
            "© NSW Spatial Services (CC BY 4.0)",
            "https://www.spatial.nsw.gov.au",
            chipLabel = "© NSW",
        )
    private val usgs =
        AttributionLink(
            "USGS The National Map",
            "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer",
            chipLabel = "USGS",
        )
    private val sentinel2 =
        AttributionLink(
            "Sentinel-2 cloudless 2016 by EOX (modified Copernicus Sentinel data 2016 & 2017)",
            "https://s2maps.eu",
            chipLabel = "Sentinel-2 by EOX",
        )
    private val openRailwayMap =
        AttributionLink("OpenRailwayMap", "https://www.openrailwaymap.org", chipLabel = "OpenRailwayMap")
    private val waymarkedTrails =
        AttributionLink("Waymarked Trails", "https://waymarkedtrails.org", chipLabel = "Waymarked Trails")
    private val btcMap = AttributionLink("BTC Map", "https://btcmap.org", chipLabel = "BTC Map")
    private val openMeteo =
        AttributionLink("Open-Meteo (CC BY 4.0)", "https://open-meteo.com/en/terms", chipLabel = "Open-Meteo")
    private val fuelPriceSources =
        listOf(
            AttributionLink("Prix des carburants (data.economie.gouv.fr)", "https://www.prix-carburants.gouv.fr/"),
            AttributionLink("Ministerio para la Transición Ecológica", "https://geoportalgasolineras.es/"),
            AttributionLink("MIMIT Osservaprezzi Carburanti", "https://carburanti.mise.gov.it/"),
            AttributionLink("E-Control Spritpreisrechner", "https://www.e-control.at/spritpreisrechner"),
            AttributionLink("DGEG Preços dos Combustíveis", "https://precoscombustiveis.dgeg.gov.pt/"),
            AttributionLink("goriva.si", "https://goriva.si/"),
            AttributionLink("Min2Go (mzoe-gor.hr)", "https://mzoe-gor.hr/"),
            AttributionLink("OK, Shell & Q8/F24 (BEK 1351/2025)", "https://www.retsinformation.dk/eli/lta/2025/1351"),
            AttributionLink(
                "STATEC Prix maxima des carburants",
                "https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/",
            ),
            AttributionLink(
                "Statbel / FPS Economy (CC0)",
                "https://statbel.fgov.be/en/themes/energy/official-rate-petroleum-products",
            ),
            AttributionLink("Gasvaktin", "https://gasvaktin.is/"),
            AttributionLink("FuelWatch", "https://www.fuelwatch.wa.gov.au/"),
            AttributionLink("Comisión Reguladora de Energía", "https://www.gob.mx/cre"),
            AttributionLink("CPC Corporation, Taiwan", "https://www.cpc.com.tw/"),
        )
    val ndwChargers =
        AttributionLink("NDW Open Data (CC0 1.0)", "https://opendata.ndw.nu", chipLabel = "NDW Open Data")

    /** Public source repository URL (also sent in Transitous' contact User-Agent). */
    const val APP_SOURCE_URL = "https://github.com/gillohner/pubky-maps"

    /** Swiss national timetable credit required by opentransportdata.swiss. */
    val opendataChTimetable =
        AttributionLink("Timetable: opentransportdata.swiss", "https://opentransportdata.swiss/en/terms-of-use/")

    /** Transitous source attribution required by Transitous' API policy. */
    val transitous = AttributionLink("Timetable: Transitous sources", "https://transitous.org/sources/")

    /** Where users report a wrong road or a missing path in OpenStreetMap. */
    val fixTheMap = AttributionLink("Report a map error", "https://www.openstreetmap.org/fixthemap")

    const val SWISSTOPO_URL =
        "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissimage/default/current/3857/{z}/{x}/{y}.jpeg"
    const val IGN_FRANCE_URL =
        "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS&STYLE=normal&FORMAT=image/jpeg&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}"
    const val BASEMAP_AT_URL =
        "https://mapsneu.wien.gv.at/basemap/bmaporthofoto30cm/normal/google3857/{z}/{y}/{x}.jpeg"
    const val PDOK_NL_URL =
        "https://service.pdok.nl/hwh/luchtfotorgb/wmts/v1_0/Actueel_orthoHR/EPSG:3857/{z}/{x}/{y}.jpeg"
    const val PNOA_SPAIN_URL =
        "https://www.ign.es/wmts/pnoa-ma?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=OI.OrthoimageCoverage&STYLE=default&FORMAT=image/jpeg&TILEMATRIXSET=GoogleMapsCompatible&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}"
    const val BERLIN_URL =
        "https://gdi.berlin.de/services/wms/truedop_2024?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&" +
            "LAYERS=truedop_2024&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&" +
            "FORMAT=image/png&TRANSPARENT=TRUE"
    const val NRW_URL =
        "https://www.wms.nrw.de/geobasis/wms_nw_dop?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&" +
            "LAYERS=nw_dop_rgb&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&" +
            "FORMAT=image/png&TRANSPARENT=TRUE"
    const val BAVARIA_URL =
        "https://geoservices.bayern.de/od/wms/dop/v1/dop20?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&" +
            "LAYERS=by_dop20c&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&" +
            "FORMAT=image/vnd.jpeg-png&TRANSPARENT=TRUE"
    const val HAMBURG_URL =
        "https://geodienste.hamburg.de/wms_dop_zeitreihe_unbelaubt?LAYERS=dop_zeitreihe_unbelaubt&" +
            "STYLES=&FORMAT=image/png&TRANSPARENT=TRUE&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&" +
            "BBOX={bbox-epsg-3857}&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val BREMEN_URL =
        "https://geodienste.bremen.de/wms_dop_lb?LAYERS=dop10_2025_HB&STYLES=&CRS=EPSG:3857&" +
            "BBOX={bbox-epsg-3857}&FORMAT=image/png&WIDTH=256&HEIGHT=256&TRANSPARENT=TRUE&" +
            "VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val BADEN_WUERTTEMBERG_URL =
        "https://owsproxy.lgl-bw.de/owsproxy/ows/WMS_LGL-BW_ATKIS_DOP_20_C?FORMAT=image/png&" +
            "TRANSPARENT=TRUE&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap&LAYERS=IMAGES_DOP_20_RGB&" +
            "STYLES=&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}"
    const val HESSE_URL =
        "https://www.gds-srv.hessen.de/cgi-bin/lika-services/ogc-free-images.ows?LAYERS=he_dop20_rgb&" +
            "STYLES=default&FORMAT=image/png&TRANSPARENT=TRUE&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&" +
            "BBOX={bbox-epsg-3857}&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val LOWER_SAXONY_URL =
        "https://opendata.lgln.niedersachsen.de/doorman/noauth/dop_wms?FORMAT=image/png&" +
            "TRANSPARENT=TRUE&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap&LAYERS=ni_dop20&STYLES=&" +
            "CRS=EPSG:3857&WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}"
    const val SCHLESWIG_HOLSTEIN_URL =
        "https://dienste.gdi-sh.de/WMS_SH_DOP20col_OpenGBD?LAYERS=sh_dop20_rgb&STYLES=&" +
            "CRS=EPSG:3857&BBOX={bbox-epsg-3857}&FORMAT=image/png&WIDTH=256&HEIGHT=256&" +
            "TRANSPARENT=TRUE&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val BRANDENBURG_URL =
        "https://isk.geobasis-bb.de/mapproxy/dop20c/service/wms?FORMAT=image/png&TRANSPARENT=TRUE&" +
            "VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap&LAYERS=bebb_dop20c&STYLES=&CRS=EPSG:3857&" +
            "WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}"
    const val SAXONY_URL =
        "https://geodienste.sachsen.de/wms_geosn_dop-rgb/guest?LAYERS=sn_dop_020&STYLES=&" +
            "FORMAT=image/png&TRANSPARENT=TRUE&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&" +
            "BBOX={bbox-epsg-3857}&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val SAXONY_ANHALT_URL =
        "https://www.geodatenportal.sachsen-anhalt.de/wss/service/ST_LVermGeo_DOP_WMS_OpenData/guest?" +
            "FORMAT=image/png&TRANSPARENT=TRUE&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap&" +
            "LAYERS=lsa_lvermgeo_dop20_2&STYLES=&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}"
    const val MECKLENBURG_URL =
        "https://www.geodaten-mv.de/dienste/adv_dop?LAYERS=mv_dop&STYLES=&CRS=EPSG:3857&" +
            "BBOX={bbox-epsg-3857}&FORMAT=image/png&WIDTH=256&HEIGHT=256&TRANSPARENT=TRUE&" +
            "VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val RLP_URL =
        "https://geo4.service24.rlp.de/wms/rp_dop20.fcgi?LAYERS=rp_dop20&STYLES=&CRS=EPSG:3857&" +
            "BBOX={bbox-epsg-3857}&FORMAT=image/png&WIDTH=256&HEIGHT=256&TRANSPARENT=TRUE&" +
            "VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val SAARLAND_URL =
        "https://geoportal.saarland.de/freewms/truedop?LAYERS=sl_dop20_rgb&STYLES=&CRS=EPSG:3857&" +
            "BBOX={bbox-epsg-3857}&FORMAT=image/png&WIDTH=256&HEIGHT=256&TRANSPARENT=TRUE&" +
            "VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val THURINGIA_URL =
        "https://www.geoproxy.geoportal-th.de/geoproxy/services/DOP?LAYERS=th_dop&STYLES=&" +
            "CRS=EPSG:3857&BBOX={bbox-epsg-3857}&FORMAT=image/png&WIDTH=256&HEIGHT=256&" +
            "TRANSPARENT=TRUE&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val VENETO_URL =
        "https://idt2-geoserver.regione.veneto.it/geoserver/ows?LAYERS=rv:ortofoto_agea_2024&STYLES=&" +
            "CRS=EPSG:3857&BBOX={bbox-epsg-3857}&FORMAT=image/png&TRANSPARENT=TRUE&WIDTH=256&HEIGHT=256&" +
            "VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val SOUTH_TYROL_URL =
        "https://geoservices.buergernetz.bz.it/mapproxy/p_bz-Orthoimagery/wms?LAYERS=Aerial-2023-RGB&" +
            "STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&FORMAT=image/png&TRANSPARENT=TRUE&" +
            "WIDTH=256&HEIGHT=256&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val LOMBARDY_URL =
        "https://www.cartografia.servizirl.it/arcgis2/rest/services/BaseMap/Ortofoto2021/ImageServer/exportImage?" +
            "f=image&format=png32&transparent=true&bbox={bbox-epsg-3857}&bboxSR=3857&imageSR=3857&size=256,256"
    const val FINLAND_MML_URL =
        "https://jounin-kartat.kapsi.fi/wmts/ortokuva/{z}/{x}/{y}.png"
    const val STOCKHOLM_URL =
        "https://openmap.stockholm.se/bios/wms/app/baggis/web/WMS_STHLM_ORTOFOTO_2018?" +
            "FORMAT=image/png&TRANSPARENT=TRUE&VERSION=1.1.1&SERVICE=WMS&REQUEST=GetMap&" +
            "LAYERS=p_1003070&STYLES=&SRS=EPSG:3857&WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}"
    const val GOTHENBURG_URL =
        "https://opengeodata.goteborg.se/services/ortofoto/wms/v1?LAYERS=orto&STYLES=raster&" +
            "FORMAT=image/png&TRANSPARENT=TRUE&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&" +
            "BBOX={bbox-epsg-3857}&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val ACT_URL =
        "https://act-imagery.openstreetmap.org/layer/act_aerial_imagery_202605/{z}/{x}/{y}.jpeg"
    const val QUEENSLAND_URL =
        "https://spatial-img.information.qld.gov.au/arcgis/rest/services/Basemaps/LatestStateProgram_AllUsers/" +
            "ImageServer/WMTS/tile/1.0.0/Basemaps_LatestStateProgram_AllUsers/default/GoogleMapsCompatible/{z}/{y}/{x}"
    const val MELBOURNE_URL =
        "https://au-vic-melbourne-imagery.openstreetmap.org/layer/melbourne-2020/{z}/{x}/{y}.webp"
    const val TASMANIA_URL =
        "https://services.thelist.tas.gov.au/arcgis/rest/services/Basemaps/Orthophoto/MapServer/tile/{z}/{y}/{x}"
    const val TORONTO_URL =
        "https://gis.toronto.ca/arcgis/rest/services/basemap/cot_ortho/MapServer/tile/{z}/{y}/{x}"
    const val SAO_PAULO_URL =
        "https://raster.geosampa.prefeitura.sp.gov.br/geoserver/geoportal/wms?LAYERS=MOSAICO_ORTO_RGB_10CM_20CM&" +
            "STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&FORMAT=image/png&TRANSPARENT=TRUE&" +
            "WIDTH=256&HEIGHT=256&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap"
    const val RIO_URL =
        "https://pgeo3.rio.rj.gov.br/arcgis/services/Imagens/Mosaico_2024/ImageServer/WMSServer?" +
            "FORMAT=image/png&TRANSPARENT=TRUE&VERSION=1.3.0&SERVICE=WMS&REQUEST=GetMap&" +
            "LAYERS=Mosaico_2024&STYLES=&CRS=EPSG:3857&WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}"
    const val CURITIBA_URL =
        "https://geocuritiba.ippuc.org.br/server/rest/services/Hosted/Ortofotos2019/MapServer/tile/{z}/{y}/{x}"
    const val FLANDERS_URL =
        "https://geo.api.vlaanderen.be/OMWRGBMRVL/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&" +
            "LAYER=omwrgbmrvl&STYLE=&FORMAT=image/png&TILEMATRIXSET=GoogleMapsVL&TILEMATRIX={z}&" +
            "TILEROW={y}&TILECOL={x}"
    const val POLAND_URL =
        "https://mapy.geoportal.gov.pl/wss/service/PZGIK/ORTO/WMTS/StandardResolution?SERVICE=WMTS&" +
            "REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTOFOTOMAPA&STYLE=default&FORMAT=image/jpeg&" +
            "TILEMATRIXSET=EPSG:3857&TILEMATRIX=EPSG:3857:{z}&TILEROW={y}&TILECOL={x}"
    const val JAPAN_GSI_URL =
        "https://cyberjapandata.gsi.go.jp/xyz/seamlessphoto/{z}/{x}/{y}.jpg"
    const val NSW_URL =
        "https://maps.six.nsw.gov.au/arcgis/rest/services/public/NSW_Imagery/MapServer/tile/{z}/{y}/{x}"
    const val USGS_URL =
        "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}"
    const val SENTINEL2_URL =
        "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/{z}/{y}/{x}.jpg"

    const val WIKIPEDIA_DEFAULT_URL = "https://wikipedia.org"
    const val WIKIVOYAGE_DEFAULT_URL = "https://wikivoyage.org"
    const val WIKIDATA_COMPANION_URL = "https://www.wikidata.org"
    const val MANGROVE_DEFAULT_URL = "https://api.mangrove.reviews"
    const val MANGROVE_WEB_URL = "https://mangrove.reviews"
    const val CC_BY_4_URL = "https://creativecommons.org/licenses/by/4.0/"
    const val CC_BY_SA_4_URL = "https://creativecommons.org/licenses/by-sa/4.0/"
    const val CC_BY_SA_3_URL = "https://creativecommons.org/licenses/by-sa/3.0/"

    /**
     * Public OAuth 2 client IDs for OpenStreetMap's own API servers (PKCE, no client secret; each ID
     * works only on its server).
     */
    const val OSM_LIVE_CLIENT_ID = "RekpK3d1Th9I494tRPyKZKbXcgsDNaMZTbHHaxAwfjg"
    const val OSM_DEV_CLIENT_ID = "VqpR6kQpEWdqhCzsNwhK9Q4fJdLl1BZBgu94LIBq-DM"
    const val OSM_DEV_SERVER_URL = "https://master.apis.dev.openstreetmap.org"

    /** Built-in OAuth 2 client ID for [serverUrl] when it is an official OpenStreetMap API server. */
    fun defaultOsmOAuthClientId(serverUrl: String): String? =
        when (ServerUrl.hostOf(serverUrl)) {
            "api.openstreetmap.org", "www.openstreetmap.org" -> OSM_LIVE_CLIENT_ID
            "master.apis.dev.openstreetmap.org", "api06.dev.openstreetmap.org" -> OSM_DEV_CLIENT_ID
            else -> null
        }

    /**
     * Base URL holding OpenStreetMap's OAuth 2 endpoints (`/oauth2/authorize`, `/oauth2/token`,
     * `/oauth2/revoke`) for [apiServerUrl]: `api.openstreetmap.org` redirects `/oauth2/` requests to
     * `www.openstreetmap.org`, which would turn POST requests into GETs if followed as a 301.
     */
    fun osmOAuthBaseUrl(apiServerUrl: String): String {
        val trimmed = apiServerUrl.trimEnd('/')
        return if (ServerUrl.hostOf(trimmed) == "api.openstreetmap.org") {
            "https://www.openstreetmap.org"
        } else {
            trimmed
        }
    }

    val lists =
        ServerLists(
            mapOf(
                Service.MapStyleLight to
                    listOf(
                        ServerEntry(
                            name = "OpenFreeMap Liberty",
                            url = "https://tiles.openfreemap.org/styles/liberty",
                            attribution = openFreeMapCredits,
                        ),
                        ServerEntry(
                            name = "VersaTiles Colorful",
                            url = "https://tiles.versatiles.org/assets/styles/colorful/style.json",
                            attribution = versaTilesCredits,
                        ),
                    ),
                Service.MapStyleDark to
                    listOf(
                        ServerEntry(
                            name = "OpenFreeMap Dark",
                            url = "https://tiles.openfreemap.org/styles/dark",
                            attribution = openFreeMapCredits,
                        ),
                        ServerEntry(
                            name = "VersaTiles Colorful Dark",
                            url = "https://tiles.versatiles.org/assets/styles/colorful-dark/style.json",
                            attribution = versaTilesCredits,
                        ),
                    ),
                // The signed list of region packs, a file of the pipeline's latest published release
                // (github.com/gillohner/pubky-maps-regions). Any mirror can serve it and the packs
                // beside it: the app checks the signature and each file's SHA-256, not the server.
                Service.Regions to
                    listOf(
                        ServerEntry(
                            "Pubky Maps regions (GitHub)",
                            "https://github.com/gillohner/pubky-maps-regions/releases/latest/download/regions.json",
                        ),
                    ),
                Service.Photon to listOf(ServerEntry("Photon by Komoot", "https://photon.komoot.io", listOf(photon, openStreetMap))),
                Service.Pinakes to
                    listOf(ServerEntry("Pinakes (development)", "https://8092--main--pinakes--gil.coder.riginode.xyz")),
                // Wikipedia introductions in the phone's language (else English), fetched when a
                // place page opens. Off in Offline mode except cached introductions.
                Service.Wikipedia to listOf(ServerEntry("Wikipedia", WIKIPEDIA_DEFAULT_URL)),
                // Wikivoyage travel guides for towns, districts and sights in the phone's language
                // (else English), fetched when a place page opens. Off in Offline mode except cached guides.
                Service.Wikivoyage to listOf(ServerEntry("Wikivoyage", WIKIVOYAGE_DEFAULT_URL)),
                // Open place reviews (CC BY 4.0 / CC BY-SA per review), read-only on place pages.
                Service.Mangrove to listOf(ServerEntry("Mangrove", MANGROVE_DEFAULT_URL)),
                Service.Nexus to
                    listOf(ServerEntry("Nexus (development)", "https://8080--main--pubky-staging--gil.coder.riginode.xyz")),
                // Public Overpass instances that need no key. dresel.systems serves separate databases
                // per Geofabrik continent extract (/api/, /api-na/, /api-ca/, /api-sa/, /api-af/,
                // /api-as/, /api-oc/); [overpassServersForBox] chooses the matching continent
                // endpoint for each query box, falling back to global FOSSGIS and private.coffee.
                Service.Overpass to
                    listOf(
                        ServerEntry("Overpass (dresel.systems)", DRESEL_EUROPE_OVERPASS_URL),
                        ServerEntry("Overpass (FOSSGIS)", "https://overpass-api.de/api/interpreter"),
                        ServerEntry("Overpass (private.coffee)", "https://overpass.private.coffee/api/interpreter"),
                    ),
                // Live EV charger availability: NDW Netherlands whole-country GeoJSON (CC0 1.0, keyless,
                // ~4.3 MB gzipped, updated every minute). Downloaded whole and cached so no phone
                // coordinates leave the device.
                Service.ChargerStatus to
                    listOf(
                        ServerEntry(
                            name = "NDW Netherlands",
                            url = "https://opendata.ndw.nu/charging_point_locations.geojson.gz",
                            attribution = listOf(ndwChargers),
                        ),
                    ),
                // FOSSGIS' public Valhalla, the one keyless routing server for apps: at most one request
                // a second, an app User-Agent, OSM credits with a link to report map errors, and not
                // hard-coded (fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen). It learns the
                // start and end of every route the user asks for.
                Service.Valhalla to
                    listOf(ServerEntry("Valhalla (FOSSGIS)", "https://valhalla1.openstreetmap.de", listOf(fossgisRouting, openStreetMap))),
                // Public transport directions: Transitous (MOTIS 2, keyless, worldwide). Asked once
                // per search (never while typing or panning), cached, with contact User-Agent and
                // visible sources attribution per Transitous' API policy.
                Service.PublicTransport to
                    listOf(ServerEntry("Transitous (MOTIS)", "https://api.transitous.org", listOf(transitous, openStreetMap))),
                // The OpenStreetMap API, for notes about map problems: it takes a note without an
                // account (shown as anonymous) or with an OAuth 2 token under the user's account,
                // asks apps for a User-Agent of their own and modest use
                // (operations.osmfoundation.org/policies/api). There is one OSM database, so no
                // fallback holds the same notes; the list lets a user point the app elsewhere.
                Service.OsmApi to listOf(ServerEntry("OpenStreetMap", "https://api.openstreetmap.org", oauthClientId = OSM_LIVE_CLIENT_ID)),
                // Street-level photos: Panoramax is a federation of keyless open instances (photos under
                // CC BY-SA 4.0 or Etalab 2.0, credited on the page). Its federation index searches every
                // instance; the two largest instances answer for their own photos when it is down.
                Service.Panoramax to
                    listOf(
                        ServerEntry("Panoramax (all instances)", "https://api.panoramax.xyz"),
                        ServerEntry("Panoramax OpenStreetMap France", "https://panoramax.openstreetmap.fr"),
                        ServerEntry("Panoramax IGN", "https://panoramax.ign.fr"),
                    ),
                // The Terrain map type: elevation as Terrarium tiles, which MapLibre shades into hills.
                // Mapterhorn serves 512 px WebP tiles (zoom 12 worldwide, up to zoom 17 in some
                // countries; sharper at 256 dp on 2x+ phones); AWS' Terrain Tiles (256 px PNG to
                // zoom 15 worldwide, Registry of Open Data) act as fallback.
                Service.Terrain to
                    listOf(
                        ServerEntry(
                            "Mapterhorn",
                            "https://tiles.mapterhorn.com/{z}/{x}/{y}.webp",
                            listOf(mapterhorn),
                            tile = RasterTileSpec(imageSizePx = 512, minZoom = 0, maxZoom = 17),
                        ),
                        ServerEntry(
                            "Terrain Tiles (AWS Open Data)",
                            "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png",
                            listOf(terrainTiles),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = 15),
                        ),
                    ),
                // The Satellite map type: national aerial orthophotos inside their countries and zoom
                // ranges (IGN France and basemap.at draw over swisstopo so their blank border tiles
                // let swisstopo through while sharp French/Austrian photos cover swisstopo's blurry
                // out-of-country mosaic), over EOX's Sentinel-2 cloudless mosaic of 2016 (CC BY 4.0)
                // for the world, low zooms and any tile that falls through.
                Service.Satellite to
                    listOf(
                        ServerEntry(
                            "IGN France",
                            IGN_FRANCE_URL,
                            listOf(ignFrance),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Metropolitan France + Corsica stepped along Belgium/Channel/Pyrenees/Alps/German/Swiss
                                    // borders (central strip first so regionalProbeTile lands inland; including Mulhouse,
                                    // Strasbourg, Lauterbourg, Forbach, Creutzwald, Stiring-Wendel, Petite-Rosselle, Seltz,
                                    // Rhinau, Saint-Lary-Soulan, Osseja, Prats-de-Mollo, Annecy and Chamonix; excluding
                                    // Brighton, Brussels, Luxembourg, Saarbruecken, Freiburg, Turin, Aosta, Andorra,
                                    // Puigcerda, Pamplona and Irun).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 1.78, south = 42.44, east = 3.70, north = 51.10),
                                            GeoBox(west = -5.20, south = 43.36, east = -1.78, north = 50.12),
                                            GeoBox(west = -1.78, south = 42.85, east = 0.50, north = 50.12),
                                            GeoBox(west = 0.50, south = 42.75, east = 1.40, north = 50.12),
                                            GeoBox(west = 1.40, south = 42.62, east = 1.78, north = 51.10),
                                            GeoBox(west = 3.70, south = 42.95, east = 5.95, north = 50.32),
                                            GeoBox(west = 5.95, south = 49.20, east = 6.55, north = 49.50),
                                            GeoBox(west = 6.55, south = 49.20, east = 6.72, north = 49.26),
                                            GeoBox(west = 6.85, south = 49.20, east = 6.94, north = 49.225),
                                            GeoBox(west = 5.95, south = 48.90, east = 8.24, north = 49.20),
                                            GeoBox(west = 5.95, south = 48.35, east = 8.05, north = 48.90),
                                            GeoBox(west = 8.05, south = 48.82, east = 8.13, north = 48.90),
                                            GeoBox(west = 5.95, south = 47.45, east = 7.62, north = 48.35),
                                            GeoBox(west = 7.62, south = 48.28, east = 7.72, north = 48.35),
                                            GeoBox(west = 5.95, south = 44.30, east = 7.12, north = 47.45),
                                            GeoBox(west = 5.95, south = 42.95, east = 7.65, north = 44.30),
                                            GeoBox(west = 0.28, south = 42.78, east = 0.36, north = 42.85),
                                            GeoBox(west = 1.935, south = 42.40, east = 2.02, north = 42.44),
                                            GeoBox(west = 2.42, south = 42.36, east = 2.66, north = 42.44),
                                            GeoBox(west = 8.50, south = 41.30, east = 9.60, north = 43.05),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Flanders (Belgium)",
                            FLANDERS_URL,
                            listOf(flandersAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Flemish Region and Brussels-Capital Region with a border strip so all regional
                                    // border towns sit inside (transparent outside Flanders; excluding Lille,
                                    // Eindhoven and Liege).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 2.52, south = 50.68, east = 5.95, north = 51.38),
                                            GeoBox(west = 4.15, south = 51.38, east = 5.20, north = 51.52),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Geoportal Berlin",
                            BERLIN_URL,
                            listOf(berlinAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Berlin city bounds (including Heiligensee and Konradshoehe; transparent
                                    // outside Berlin; excluding Potsdam and Oranienburg). Sits above Brandenburg.
                                    boxes =
                                        listOf(
                                            GeoBox(west = 13.08, south = 52.33, east = 13.77, north = 52.68),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Hamburg (LGV)",
                            HAMBURG_URL,
                            listOf(hamburgAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Hamburg (including Neuwerk; transparent outside; excluding Luebeck and Bremen).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 9.72, south = 53.39, east = 10.33, north = 53.74),
                                            GeoBox(west = 8.48, south = 53.91, east = 8.53, north = 53.94),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Bremen",
                            BREMEN_URL,
                            listOf(bremenAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Bremen city and Bremerhaven (transparent outside; sits above Lower Saxony).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 8.48, south = 53.01, east = 9.00, north = 53.23),
                                            GeoBox(west = 8.52, south = 53.49, east = 8.66, north = 53.61),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Geobasis NRW",
                            NRW_URL,
                            listOf(nrwAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // North Rhine-Westphalia with a border strip so every NRW town (including
                                    // Selfkant/Gangelt/Heinsberg/Herzogenrath/Blankenheim/Lotte) stays inside
                                    // (transparent outside NRW; excluding Frankfurt, Amsterdam and Brussels).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 5.85, south = 50.30, east = 9.48, north = 52.15),
                                            GeoBox(west = 6.85, south = 52.15, east = 9.48, north = 52.55),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Bavaria (BVV)",
                            BAVARIA_URL,
                            listOf(bavariaAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Bavaria with a border strip so every Bavarian town (including Kahl am Main,
                                    // Bad Brueckenau, Neu-Ulm, Memmingen, Oberstdorf, Lindau, Freilassing and
                                    // Passau) stays inside (transparent outside Bavaria; excluding Stuttgart,
                                    // Konstanz, Frankfurt, Zurich and Vienna).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 9.58, south = 47.25, east = 13.86, north = 50.58),
                                            GeoBox(west = 8.95, south = 49.50, east = 9.65, north = 50.30),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Baden-Württemberg (LGL)",
                            BADEN_WUERTTEMBERG_URL,
                            listOf(bwAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Baden-Wuerttemberg stepped along the High Rhine and Lake Constance to keep
                                    // Basel, Romanshorn and Bregenz outside while covering Weil am Rhein, Freiburg,
                                    // Loerrach, Konstanz, Langenargen, Kressbronn, Stuttgart, Karlsruhe and Mannheim.
                                    boxes =
                                        listOf(
                                            GeoBox(west = 7.51, south = 47.60, east = 9.85, north = 49.79),
                                            GeoBox(west = 7.60, south = 47.58, east = 7.66, north = 47.60),
                                            GeoBox(west = 7.66, south = 47.53, east = 8.55, north = 47.60),
                                            GeoBox(west = 9.50, south = 47.58, east = 9.65, north = 47.60),
                                            GeoBox(west = 9.85, south = 47.62, east = 10.50, north = 49.79),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Hesse (HVBG)",
                            HESSE_URL,
                            listOf(hesseAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = 16,
                                    maxZoom = 19,
                                    // Hesse (DOP20 serves from tile zoom 16; transparent below z16 and outside Hesse).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 7.77, south = 49.39, east = 10.25, north = 51.66),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Lower Saxony (LGLN)",
                            LOWER_SAXONY_URL,
                            listOf(lowerSaxonyAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Lower Saxony stepped along the state borders (keeps Goettingen, Hannover,
                                    // Osnabrueck, Oldenburg, Emden and Lueneburg inside while excluding Essen,
                                    // Dortmund, Bielefeld, Muenster, Kassel and Luebeck).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 9.50, south = 51.29, east = 10.70, north = 51.75),
                                            GeoBox(west = 9.15, south = 51.75, east = 10.70, north = 52.00),
                                            GeoBox(west = 7.85, south = 52.00, east = 11.10, north = 52.25),
                                            GeoBox(west = 6.70, south = 52.25, east = 11.10, north = 52.75),
                                            GeoBox(west = 7.15, south = 52.75, east = 11.61, north = 53.30),
                                            GeoBox(west = 7.00, south = 53.30, east = 10.85, north = 53.52),
                                            GeoBox(west = 6.65, south = 53.52, east = 9.80, north = 53.90),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Schleswig-Holstein",
                            SCHLESWIG_HOLSTEIN_URL,
                            listOf(shAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Schleswig-Holstein stepped along the Danish border and Fehmarn Belt (keeps
                                    // Flensburg, Suederluegum, Neukirchen, Sylt, Fehmarn and Helgoland inside
                                    // while keeping Toender, Soenderborg, Aabenraa and Lolland outside).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 8.28, south = 53.36, east = 10.05, north = 54.85),
                                            GeoBox(west = 10.05, south = 53.36, east = 11.32, north = 54.55),
                                            GeoBox(west = 8.28, south = 54.85, east = 9.48, north = 54.89),
                                            GeoBox(west = 8.28, south = 54.89, east = 8.70, north = 55.06),
                                            GeoBox(west = 7.85, south = 54.16, east = 7.93, north = 54.21),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Brandenburg (LGB)",
                            BRANDENBURG_URL,
                            listOf(brandenburgAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Brandenburg stepped along the state borders (excludes Magdeburg and Halle).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 13.15, south = 51.35, east = 14.77, north = 51.75),
                                            GeoBox(west = 12.90, south = 51.75, east = 14.77, north = 52.00),
                                            GeoBox(west = 12.22, south = 52.00, east = 14.77, north = 52.75),
                                            GeoBox(west = 11.88, south = 52.75, east = 14.77, north = 53.00),
                                            GeoBox(west = 11.26, south = 53.00, east = 14.50, north = 53.30),
                                            GeoBox(west = 13.75, south = 53.30, east = 14.30, north = 53.57),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Saxony (GeoSN)",
                            SAXONY_URL,
                            listOf(saxonyAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Saxony stepped along the Czech border (keeps Plauen, Chemnitz, Dresden,
                                    // Bad Schandau and Zittau inside; keeps Karlovy Vary and Usti outside).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 11.86, south = 50.16, east = 12.60, north = 51.69),
                                            GeoBox(west = 12.60, south = 50.40, east = 13.70, north = 51.69),
                                            GeoBox(west = 13.70, south = 50.70, east = 15.05, north = 51.69),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Saxony-Anhalt",
                            SAXONY_ANHALT_URL,
                            listOf(saxonyAnhaltAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Saxony-Anhalt stepped along the state borders (excludes Berlin, Potsdam,
                                    // Leipzig, Erfurt, Weimar and Wolfsburg).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 11.50, south = 50.93, east = 12.35, north = 51.25),
                                            GeoBox(west = 10.90, south = 51.25, east = 12.25, north = 51.50),
                                            GeoBox(west = 10.56, south = 51.50, east = 13.15, north = 52.00),
                                            GeoBox(west = 10.90, south = 52.00, east = 12.25, north = 52.50),
                                            GeoBox(west = 11.00, south = 52.50, east = 12.18, north = 53.04),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Mecklenburg-Vorpommern",
                            MECKLENBURG_URL,
                            listOf(mvAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    boxes =
                                        listOf(
                                            GeoBox(west = 10.58, south = 53.10, east = 14.43, north = 54.70),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Rhineland-Palatinate",
                            RLP_URL,
                            listOf(rlpAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Rhineland-Palatinate stepped along the state borders (excludes Cologne,
                                    // Bonn, Siegen, Karlsruhe and Wiesbaden).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 8.10, south = 48.96, east = 8.40, north = 49.02),
                                            GeoBox(west = 7.25, south = 49.02, east = 8.51, north = 49.50),
                                            GeoBox(west = 6.11, south = 49.50, east = 8.45, north = 50.25),
                                            GeoBox(west = 6.45, south = 50.25, east = 8.20, north = 50.52),
                                            GeoBox(west = 6.88, south = 50.52, east = 8.15, north = 50.61),
                                            GeoBox(west = 7.20, south = 50.61, east = 8.20, north = 50.75),
                                            GeoBox(west = 7.58, south = 50.75, east = 8.00, north = 50.94),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Saarland (LVGL)",
                            SAARLAND_URL,
                            listOf(saarlandAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    boxes =
                                        listOf(
                                            GeoBox(west = 6.35, south = 49.10, east = 7.43, north = 49.65),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Thuringia (TLBG)",
                            THURINGIA_URL,
                            listOf(thuringiaAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Thuringia stepped along the state borders (excludes Leipzig, Halle,
                                    // Zwickau, Plauen, Hof, Coburg and Goettingen).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 10.42, south = 50.20, east = 11.92, north = 50.50),
                                            GeoBox(west = 9.88, south = 50.50, east = 12.32, north = 50.75),
                                            GeoBox(west = 9.88, south = 50.75, east = 12.65, north = 51.05),
                                            GeoBox(west = 10.10, south = 51.05, east = 12.55, north = 51.25),
                                            GeoBox(west = 9.90, south = 51.25, east = 11.50, north = 51.50),
                                            GeoBox(west = 10.35, south = 51.50, east = 10.90, north = 51.65),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "basemap.at",
                            BASEMAP_AT_URL,
                            listOf(basemapAt),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // West Austria (Vorarlberg/Tyrol, excluding Munich/Rosenheim/Bolzano), Central Austria/Carinthia,
                                    // and Styria/East Austria (excluding Maribor and Bratislava while keeping Spielfeld, Kittsee,
                                    // Berg and Hainburg).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 9.52, south = 46.85, east = 12.75, north = 47.72),
                                            GeoBox(west = 12.15, south = 46.37, east = 14.95, north = 49.02),
                                            GeoBox(west = 14.95, south = 46.64, east = 17.00, north = 49.02),
                                            GeoBox(west = 14.95, south = 46.64, east = 17.16, north = 48.104),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "swisstopo SWISSIMAGE",
                            SWISSTOPO_URL,
                            listOf(swisstopo),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    boxes = listOf(GeoBox(west = 5.95, south = 45.81, east = 10.50, north = 47.81)),
                                ),
                        ),
                        ServerEntry(
                            "PDOK Netherlands",
                            PDOK_NL_URL,
                            listOf(pdok),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Netherlands stepped along the Belgian and German borders (excluding Brussels, Antwerp,
                                    // Ghent, Assenede, Kleve and Aachen while keeping Sas van Gent, Venlo, Nijmegen, Vaals and Kerkrade).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 3.35, south = 51.84, east = 7.23, north = 53.56),
                                            GeoBox(west = 3.35, south = 51.65, east = 6.00, north = 51.84),
                                            GeoBox(west = 3.35, south = 51.25, east = 6.24, north = 51.65),
                                            GeoBox(west = 3.76, south = 51.20, east = 4.02, north = 51.25),
                                            GeoBox(west = 5.55, south = 50.83, east = 6.12, north = 51.25),
                                            GeoBox(west = 5.55, south = 50.75, east = 6.04, north = 50.83),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "PNOA Spain",
                            PNOA_SPAIN_URL,
                            listOf(pnoa),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Mainland Spain stepped along Portugal, the Pyrenees and Gibraltar/Tarifa (including
                                    // Aviles, Bera, Llivia, Olivenza, Valencia de Alcantara, La Codosera, Alcantara and
                                    // Rosal de la Frontera; excluding Braganca, Chaves, Lisbon, Porto, Portalegre, Elvas,
                                    // Mourao, Amareleja, Faro, Andorra, French border towns, Tangier, Algiers and Mostaganem), plus
                                    // Balearics, Ceuta, Melilla and Canary Islands.
                                    boxes =
                                        listOf(
                                            GeoBox(west = -9.35, south = 41.88, east = -6.55, north = 43.82),
                                            GeoBox(west = -6.55, south = 40.80, east = -1.75, north = 43.70),
                                            GeoBox(west = -6.80, south = 40.80, east = -6.55, north = 41.25),
                                            GeoBox(west = -6.85, south = 39.50, east = -1.75, north = 40.80),
                                            GeoBox(west = -6.95, south = 40.15, east = -6.85, north = 40.27),
                                            GeoBox(west = -6.95, south = 39.68, east = -6.85, north = 39.90),
                                            GeoBox(west = -7.05, south = 37.80, east = -1.75, north = 39.50),
                                            GeoBox(west = -7.28, south = 39.15, east = -7.05, north = 39.46),
                                            GeoBox(west = -7.30, south = 38.45, east = -7.05, north = 38.78),
                                            GeoBox(west = -7.22, south = 38.22, east = -7.05, north = 38.45),
                                            GeoBox(west = -7.26, south = 37.92, east = -7.05, north = 38.00),
                                            GeoBox(west = -7.45, south = 35.98, east = -1.75, north = 37.80),
                                            GeoBox(west = -1.75, south = 37.30, east = 3.35, north = 42.45),
                                            GeoBox(west = -1.75, south = 42.45, east = 1.35, north = 42.86),
                                            GeoBox(west = -1.78, south = 42.86, east = -1.45, north = 43.31),
                                            GeoBox(west = 1.93, south = 42.44, east = 2.02, north = 42.49),
                                            GeoBox(west = 1.15, south = 38.60, east = 4.40, north = 40.15),
                                            GeoBox(west = -5.38, south = 35.87, east = -5.27, north = 35.92),
                                            GeoBox(west = -3.00, south = 35.25, east = -2.90, north = 35.33),
                                            GeoBox(west = -18.20, south = 27.60, east = -13.30, north = 29.50),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Poland (GUGiK ORTO)",
                            POLAND_URL,
                            listOf(polandAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Poland with a border strip so every Polish town (including Jelenia Gora,
                                    // Bogatynia, Kolobrzeg, Braniewo, Bartoszyce, Terespol and Hrubieszow) stays
                                    // inside (black borders stripped to transparent; excluding Berlin, Dresden
                                    // and Kaliningrad).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 14.10, south = 49.00, east = 24.16, north = 54.45),
                                            GeoBox(west = 16.00, south = 54.45, east = 19.20, north = 54.86),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Veneto (AGEA 2024)",
                            VENETO_URL,
                            listOf(venetoAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = 14,
                                    maxZoom = 20,
                                    // Veneto (Venice, Verona, Padua, Belluno; solid black outside Veneto
                                    // stripped to transparent; 2024 imagery from zoom 14).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 10.62, south = 44.78, east = 13.10, north = 46.68),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "South Tyrol",
                            SOUTH_TYROL_URL,
                            listOf(southTyrolAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Autonomous Province of Bolzano (Bolzano, Merano, Brixen; transparent
                                    // outside South Tyrol).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 10.37, south = 46.21, east = 12.50, north = 47.10),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Lombardy",
                            LOMBARDY_URL,
                            listOf(lombardyAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Lombardy (Milan, Bergamo, Brescia, Como; transparent outside Lombardy
                                    // via png32); two boxes, so a start in Lucerne does not ask it for Ticino.
                                    boxes =
                                        listOf(
                                            GeoBox(west = 8.49, south = 44.67, east = 11.43, north = 46.25),
                                            GeoBox(west = 9.20, south = 46.25, east = 11.43, north = 46.64),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Finland (MML)",
                            FINLAND_MML_URL,
                            listOf(finlandAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 18,
                                    // Finland including Aland and Lapland (excludes Tallinn, Murmansk and Tromso;
                                    // solid white border wedges stripped to transparent).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 19.45, south = 59.75, east = 31.60, north = 65.50),
                                            GeoBox(west = 20.55, south = 65.50, east = 30.10, north = 70.10),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Stockholm",
                            STOCKHOLM_URL,
                            listOf(stockholmAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Stockholm municipality (solid white border wedges stripped to transparent).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 17.76, south = 59.23, east = 18.20, north = 59.44),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Gothenburg",
                            GOTHENBURG_URL,
                            listOf(gothenburgAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    boxes =
                                        listOf(
                                            GeoBox(west = 11.69, south = 57.55, east = 12.24, north = 57.87),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Japan (GSI)",
                            JAPAN_GSI_URL,
                            listOf(japanGsi),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 18,
                                    // Japan archipelago (Honshu + Shikoku, Tohoku + Hokkaido, Kyushu + Yakushima/
                                    // Tanegashima, Okinawa + Sakishima, plus Amami, Goto and Tsushima boxes;
                                    // excluding Busan, Seoul, Shanghai, Taipei, Vladivostok and Sakhalin).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 130.80, south = 32.68, east = 141.60, north = 38.55),
                                            GeoBox(west = 139.35, south = 38.50, east = 145.85, north = 45.55),
                                            GeoBox(west = 129.40, south = 30.15, east = 132.10, north = 34.05),
                                            GeoBox(west = 122.90, south = 24.00, east = 128.50, north = 27.00),
                                            GeoBox(west = 128.35, south = 26.95, east = 130.10, north = 28.58),
                                            GeoBox(west = 128.60, south = 32.55, east = 129.25, north = 33.30),
                                            GeoBox(west = 129.15, south = 34.05, east = 129.55, north = 34.75),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "ACT (Canberra)",
                            ACT_URL,
                            listOf(actAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Australian Capital Territory (black border tiles stripped so New South
                                    // Wales shows seamlessly around the border).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 148.74, south = -35.93, east = 149.42, north = -35.12),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "New South Wales",
                            NSW_URL,
                            listOf(nswAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // New South Wales and Australian Capital Territory in stepped boxes along
                                    // the border (NSW's server returns opaque upscaled tiles outside the state
                                    // rather than transparent ones; includes Moama, Barooga, Barham, Gol Gol,
                                    // Corowa, Albury, Deniliquin, Kosciuszko, Broken Hill and Tweed Heads while
                                    // excluding Shepparton, Wangaratta, Kerang, Brisbane, Gold Coast and Melbourne).
                                    // Sits above Queensland so Tweed Heads keeps NSW's sharp imagery.
                                    boxes =
                                        listOf(
                                            GeoBox(west = 141.00, south = -34.22, east = 153.70, north = -28.15),
                                            GeoBox(west = 142.35, south = -34.70, east = 153.70, north = -34.22),
                                            GeoBox(west = 144.05, south = -35.90, east = 150.90, north = -34.70),
                                            GeoBox(west = 144.65, south = -36.12, east = 145.00, north = -35.90),
                                            GeoBox(west = 145.60, south = -36.12, east = 150.40, north = -35.90),
                                            GeoBox(west = 148.10, south = -37.55, east = 150.20, north = -36.12),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Queensland",
                            QUEENSLAND_URL,
                            listOf(qldAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Queensland stepped along the NSW border (includes Brisbane, Gold Coast,
                                    // Coolangatta, Currumbin Valley, Warwick, Cairns, Townsville and Goondiwindi;
                                    // excludes Byron Bay and Lismore, where NSW sits above Queensland anyway).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 137.99, south = -28.18, east = 153.65, north = -9.50),
                                            GeoBox(west = 140.99, south = -29.05, east = 152.35, north = -28.18),
                                            GeoBox(west = 153.20, south = -28.24, east = 153.65, north = -28.18),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Melbourne",
                            MELBOURNE_URL,
                            listOf(melbourneAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // City of Melbourne (solid white border wedges stripped to transparent).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 144.90, south = -37.85, east = 144.99, north = -37.77),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Tasmania (LISTmap)",
                            TASMANIA_URL,
                            listOf(tasmaniaAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    boxes =
                                        listOf(
                                            GeoBox(west = 143.80, south = -43.70, east = 148.50, north = -39.55),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Toronto",
                            TORONTO_URL,
                            listOf(torontoAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    boxes =
                                        listOf(
                                            GeoBox(west = -79.64, south = 43.58, east = -79.11, north = 43.86),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "São Paulo (GeoSampa)",
                            SAO_PAULO_URL,
                            listOf(saoPauloAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Sao Paulo municipality (solid white outside city stripped to transparent).
                                    boxes =
                                        listOf(
                                            GeoBox(west = -46.83, south = -24.01, east = -46.36, north = -23.35),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Rio de Janeiro",
                            RIO_URL,
                            listOf(rioAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Rio de Janeiro municipality (solid white outside city stripped to transparent).
                                    boxes =
                                        listOf(
                                            GeoBox(west = -43.80, south = -23.09, east = -43.09, north = -22.74),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Curitiba (IPPUC)",
                            CURITIBA_URL,
                            listOf(curitibaAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    boxes =
                                        listOf(
                                            GeoBox(west = -49.40, south = -25.65, east = -49.18, north = -25.34),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "USGS The National Map",
                            USGS_URL,
                            listOf(usgs),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 16,
                                    // CONUS stepped along both the Canadian border (including Houghton and Oswego; excluding
                                    // Toronto, Ottawa, Montreal and Vancouver) and the Mexican border (including San Diego,
                                    // El Paso, Big Bend, Laredo and Brownsville; excluding Ensenada, Hermosillo, Chihuahua
                                    // and Monterrey), plus Alaska split at -141 to keep Whitehorse/Yukon outside, Hawaii,
                                    // and Puerto Rico / USVI.
                                    boxes =
                                        listOf(
                                            GeoBox(west = -125.0, south = 32.47, east = -114.5, north = 49.00),
                                            GeoBox(west = -114.5, south = 31.30, east = -106.7, north = 49.00),
                                            GeoBox(west = -106.7, south = 31.25, east = -105.0, north = 49.00),
                                            GeoBox(west = -105.0, south = 28.95, east = -101.5, north = 49.00),
                                            GeoBox(west = -101.5, south = 28.20, east = -99.9, north = 49.00),
                                            GeoBox(west = -99.9, south = 27.35, east = -99.3, north = 49.00),
                                            GeoBox(west = -99.3, south = 26.35, east = -98.8, north = 49.00),
                                            GeoBox(west = -98.8, south = 25.80, east = -95.2, north = 49.00),
                                            GeoBox(west = -95.2, south = 28.80, east = -89.5, north = 49.00),
                                            GeoBox(west = -89.5, south = 24.40, east = -82.4, north = 46.85),
                                            GeoBox(west = -89.50, south = 46.85, east = -87.60, north = 47.50),
                                            GeoBox(west = -82.4, south = 24.40, east = -76.2, north = 43.35),
                                            GeoBox(west = -76.75, south = 43.35, east = -76.20, north = 43.65),
                                            GeoBox(west = -76.2, south = 35.00, east = -70.5, north = 45.01),
                                            GeoBox(west = -70.5, south = 41.20, east = -66.9, north = 47.46),
                                            GeoBox(west = -179.9, south = 51.00, east = -141.0, north = 71.50),
                                            GeoBox(west = -141.0, south = 54.50, east = -129.9, north = 60.30),
                                            GeoBox(west = -160.6, south = 18.80, east = -154.7, north = 22.40),
                                            GeoBox(west = -67.4, south = 17.60, east = -64.5, north = 18.60),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Sentinel-2 cloudless 2016 (EOX)",
                            SENTINEL2_URL,
                            listOf(sentinel2),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = SENTINEL_MAX_ZOOM),
                        ),
                    ),
                // The Layers panel's overlays, keyless volunteer tile servers drawing OpenStreetMap data:
                // OpenRailwayMap serves 512 px tiles to z19 (capped at 256 dp on all screens so labels stay
                // readable and crisp); Waymarked Trails serves 256 px tiles to z18 whose baked guidepost labels
                // become unreadable (~2.7 dp) at 128 dp, so minTileSizeDp = 256 preserves legibility until vectors.
                Service.Transit to
                    listOf(
                        ServerEntry(
                            "OpenRailwayMap",
                            "https://tiles.openrailwaymap.org/standard/{z}/{x}/{y}.png",
                            listOf(openRailwayMap, openStreetMap),
                            tile = RasterTileSpec(imageSizePx = 512, minZoom = 0, maxZoom = 19, minTileSizeDp = 256, maxTileSizeDp = 256),
                        ),
                    ),
                Service.Cycling to
                    listOf(
                        ServerEntry(
                            "Waymarked Trails cycling",
                            "https://tile.waymarkedtrails.org/cycling/{z}/{x}/{y}.png",
                            listOf(waymarkedTrails, openStreetMap),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = 18, minTileSizeDp = 256),
                        ),
                    ),
                Service.Hiking to
                    listOf(
                        ServerEntry(
                            "Waymarked Trails hiking",
                            "https://tile.waymarkedtrails.org/hiking/{z}/{x}/{y}.png",
                            listOf(waymarkedTrails, openStreetMap),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = 18, minTileSizeDp = 256),
                        ),
                    ),
                // The Bitcoin layer: BTC Map's places API, keyless, the OpenStreetMap elements tagged as
                // taking bitcoin (ODbL, as the map). Asked for its whole set once and then for what
                // changed since, when a day old: never for an area, so it never learns where the
                // user looks. No other server serves the same API; the list lets a user add a mirror.
                Service.BtcMap to listOf(ServerEntry("BTC Map", "https://api.btcmap.org", listOf(btcMap, openStreetMap))),
                // The Foraging layer: Open-Meteo's keyless forecast API (CC BY 4.0). Asked per 0.1°
                // grid cell centroid (~11 km) for the past 14 days of rain and temperature, never the
                // exact view or user point.
                Service.OpenMeteo to listOf(ServerEntry("Open-Meteo", "https://api.open-meteo.com", listOf(openMeteo))),
                // Official fuel prices: compact per-country files built on a schedule from keyless
                // public feeds (FR, ES, IT, AT, PT, SI, HR, DK, LU, BE, IS, AU/WA, MX, TW). The phone
                // downloads only the country file(s) needed and never sends its position.
                Service.FuelPrices to
                    listOf(
                        ServerEntry(
                            "Pubky Maps fuel prices (GitHub)",
                            "https://github.com/gillohner/pubky-maps/releases/download/fuel-prices",
                            fuelPriceSources,
                        ),
                    ),
                // Departures from public transport stops: Opendata.ch's Transport API first inside the
                // Swiss box (real-time data from opentransportdata.swiss), and Transitous (MOTIS 2,
                // keyless, worldwide) outside Switzerland and as fallback inside the box. Transitous
                // asks for an open-source non-commercial client, a User-Agent with app name, version and
                // contact URL, a visible link to transitous.org/sources/, and light use (asked only
                // while a stop page is open, at most once a minute, cached).
                Service.Departures to
                    listOf(
                        ServerEntry(
                            name = "Transport API (Opendata.ch)",
                            url = "https://transport.opendata.ch",
                            attribution = listOf(opendataChTimetable),
                            departuresApi = DeparturesApi.TransportApi,
                        ),
                        ServerEntry(
                            name = "Transitous (MOTIS)",
                            url = "https://api.transitous.org",
                            attribution = listOf(transitous),
                            departuresApi = DeparturesApi.Motis,
                        ),
                    ),
                // The Pubky SDK's default relays (pkarr::DEFAULT_RELAYS).
                Service.PkarrRelay to
                    listOf(
                        ServerEntry("Pubky Pkarr relay", "https://pkarr.pubky.app"),
                        ServerEntry("Pubky Pkarr relay (pubky.org)", "https://pkarr.pubky.org"),
                    ),
                // The Pubky SDK's default sign-in relay (DEFAULT_HTTP_RELAY_INBOX).
                Service.AuthRelay to listOf(ServerEntry("Pubky HTTP relay", "https://httprelay.pubky.app/inbox")),
                // Pubky Passport's production page (pubky/pubky-passport); its staging page,
                // passport.staging.pubky.app, keeps other identities, so it is not a fallback.
                Service.Passport to listOf(ServerEntry("Pubky Passport", "https://passport.pubky.app")),
                // A Nexus fork that also indexes typed posts (experimental; their kind, author and place,
                // never what they say), beside the development Nexus on the same staging homeserver.
                Service.ExperimentalNexus to
                    listOf(
                        ServerEntry(
                            "Nexus (typed posts, experimental)",
                            "https://18480--main--music-node--gil.coder.riginode.xyz",
                        ),
                    ),
            ),
        )

    // The signed update feeds are release assets on GitHub (scripts/release/update-feed.py). Any
    // mirror can serve the same files: the app checks the signature, not the server.
    private const val RELEASES = "https://github.com/gillohner/pubky-maps/releases"

    val updateFeeds =
        UpdateFeedServers(
            edge = listOf("$RELEASES/download/edge/update-edge.json"),
            stable = listOf("$RELEASES/latest/download/update.json"),
            dev = listOf("$RELEASES/download/dev/update-dev.json"),
        )

    val config = ServerConfig(updateFeeds = updateFeeds)

    private const val DRESEL_EUROPE_OVERPASS_URL = "https://ovp.dresel.systems/api/interpreter"
    private const val DRESEL_NORTH_AMERICA_OVERPASS_URL = "https://ovp.dresel.systems/api-na/interpreter"
    private const val DRESEL_CENTRAL_AMERICA_OVERPASS_URL = "https://ovp.dresel.systems/api-ca/interpreter"
    private const val DRESEL_SOUTH_AMERICA_OVERPASS_URL = "https://ovp.dresel.systems/api-sa/interpreter"
    private const val DRESEL_AFRICA_OVERPASS_URL = "https://ovp.dresel.systems/api-af/interpreter"
    private const val DRESEL_ASIA_OVERPASS_URL = "https://ovp.dresel.systems/api-as/interpreter"
    private const val DRESEL_OCEANIA_OVERPASS_URL = "https://ovp.dresel.systems/api-oc/interpreter"

    /**
     * ISO 3166-1 alpha-2 country code to Geofabrik continent extract served by `ovp.dresel.systems`,
     * measured live against each endpoint for every country polygon in `countries.tsv.gz` (`AQ`
     * has no extract on `ovp.dresel.systems`, so it is deferred). Multi-continent codes (`RU`,
     * `FR`, `ES`, `NL`, `UM`) split by coordinates in [overpassContinentUrlsFor].
     */
    internal val countryOverpassContinents: Map<String, String> =
        mapOf(
            "AD" to DRESEL_EUROPE_OVERPASS_URL,
            "AL" to DRESEL_EUROPE_OVERPASS_URL,
            "AT" to DRESEL_EUROPE_OVERPASS_URL,
            "AX" to DRESEL_EUROPE_OVERPASS_URL,
            "BA" to DRESEL_EUROPE_OVERPASS_URL,
            "BE" to DRESEL_EUROPE_OVERPASS_URL,
            "BG" to DRESEL_EUROPE_OVERPASS_URL,
            "BY" to DRESEL_EUROPE_OVERPASS_URL,
            "CH" to DRESEL_EUROPE_OVERPASS_URL,
            "CY" to DRESEL_EUROPE_OVERPASS_URL,
            "CZ" to DRESEL_EUROPE_OVERPASS_URL,
            "DE" to DRESEL_EUROPE_OVERPASS_URL,
            "DK" to DRESEL_EUROPE_OVERPASS_URL,
            "EE" to DRESEL_EUROPE_OVERPASS_URL,
            "ES" to DRESEL_EUROPE_OVERPASS_URL,
            "FI" to DRESEL_EUROPE_OVERPASS_URL,
            "FO" to DRESEL_EUROPE_OVERPASS_URL,
            "FR" to DRESEL_EUROPE_OVERPASS_URL,
            "GB" to DRESEL_EUROPE_OVERPASS_URL,
            "GG" to DRESEL_EUROPE_OVERPASS_URL,
            "GI" to DRESEL_EUROPE_OVERPASS_URL,
            "GR" to DRESEL_EUROPE_OVERPASS_URL,
            "HR" to DRESEL_EUROPE_OVERPASS_URL,
            "HU" to DRESEL_EUROPE_OVERPASS_URL,
            "IE" to DRESEL_EUROPE_OVERPASS_URL,
            "IM" to DRESEL_EUROPE_OVERPASS_URL,
            "IS" to DRESEL_EUROPE_OVERPASS_URL,
            "IT" to DRESEL_EUROPE_OVERPASS_URL,
            "JE" to DRESEL_EUROPE_OVERPASS_URL,
            "LI" to DRESEL_EUROPE_OVERPASS_URL,
            "LT" to DRESEL_EUROPE_OVERPASS_URL,
            "LU" to DRESEL_EUROPE_OVERPASS_URL,
            "LV" to DRESEL_EUROPE_OVERPASS_URL,
            "MC" to DRESEL_EUROPE_OVERPASS_URL,
            "MD" to DRESEL_EUROPE_OVERPASS_URL,
            "ME" to DRESEL_EUROPE_OVERPASS_URL,
            "MK" to DRESEL_EUROPE_OVERPASS_URL,
            "MT" to DRESEL_EUROPE_OVERPASS_URL,
            "NL" to DRESEL_EUROPE_OVERPASS_URL,
            "NO" to DRESEL_EUROPE_OVERPASS_URL,
            "PL" to DRESEL_EUROPE_OVERPASS_URL,
            "PT" to DRESEL_EUROPE_OVERPASS_URL,
            "RO" to DRESEL_EUROPE_OVERPASS_URL,
            "RS" to DRESEL_EUROPE_OVERPASS_URL,
            "RU" to DRESEL_EUROPE_OVERPASS_URL,
            "SE" to DRESEL_EUROPE_OVERPASS_URL,
            "SI" to DRESEL_EUROPE_OVERPASS_URL,
            "SK" to DRESEL_EUROPE_OVERPASS_URL,
            "SM" to DRESEL_EUROPE_OVERPASS_URL,
            "TR" to DRESEL_EUROPE_OVERPASS_URL,
            "UA" to DRESEL_EUROPE_OVERPASS_URL,
            "VA" to DRESEL_EUROPE_OVERPASS_URL,
            "XK" to DRESEL_EUROPE_OVERPASS_URL,
            "BM" to DRESEL_NORTH_AMERICA_OVERPASS_URL,
            "CA" to DRESEL_NORTH_AMERICA_OVERPASS_URL,
            "GL" to DRESEL_NORTH_AMERICA_OVERPASS_URL,
            "MX" to DRESEL_NORTH_AMERICA_OVERPASS_URL,
            "PM" to DRESEL_NORTH_AMERICA_OVERPASS_URL,
            "US" to DRESEL_NORTH_AMERICA_OVERPASS_URL,
            "AG" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "AI" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "AW" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "BB" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "BL" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "BS" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "BZ" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "CR" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "CU" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "CW" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "DM" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "DO" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "GD" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "GT" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "HN" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "HT" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "JM" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "KN" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "KY" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "LC" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "MF" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "MS" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "NI" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "PA" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "PR" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "SV" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "SX" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "TC" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "TT" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "VC" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "VG" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "VI" to DRESEL_CENTRAL_AMERICA_OVERPASS_URL,
            "AR" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "BO" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "BR" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "CL" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "CO" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "EC" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "FK" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "GS" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "GY" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "PE" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "PY" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "SR" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "UY" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "VE" to DRESEL_SOUTH_AMERICA_OVERPASS_URL,
            "AO" to DRESEL_AFRICA_OVERPASS_URL,
            "BF" to DRESEL_AFRICA_OVERPASS_URL,
            "BI" to DRESEL_AFRICA_OVERPASS_URL,
            "BJ" to DRESEL_AFRICA_OVERPASS_URL,
            "BW" to DRESEL_AFRICA_OVERPASS_URL,
            "CD" to DRESEL_AFRICA_OVERPASS_URL,
            "CF" to DRESEL_AFRICA_OVERPASS_URL,
            "CG" to DRESEL_AFRICA_OVERPASS_URL,
            "CI" to DRESEL_AFRICA_OVERPASS_URL,
            "CM" to DRESEL_AFRICA_OVERPASS_URL,
            "CV" to DRESEL_AFRICA_OVERPASS_URL,
            "DJ" to DRESEL_AFRICA_OVERPASS_URL,
            "DZ" to DRESEL_AFRICA_OVERPASS_URL,
            "EG" to DRESEL_AFRICA_OVERPASS_URL,
            "EH" to DRESEL_AFRICA_OVERPASS_URL,
            "ER" to DRESEL_AFRICA_OVERPASS_URL,
            "ET" to DRESEL_AFRICA_OVERPASS_URL,
            "GA" to DRESEL_AFRICA_OVERPASS_URL,
            "GH" to DRESEL_AFRICA_OVERPASS_URL,
            "GM" to DRESEL_AFRICA_OVERPASS_URL,
            "GN" to DRESEL_AFRICA_OVERPASS_URL,
            "GQ" to DRESEL_AFRICA_OVERPASS_URL,
            "GW" to DRESEL_AFRICA_OVERPASS_URL,
            "KE" to DRESEL_AFRICA_OVERPASS_URL,
            "KM" to DRESEL_AFRICA_OVERPASS_URL,
            "LR" to DRESEL_AFRICA_OVERPASS_URL,
            "LS" to DRESEL_AFRICA_OVERPASS_URL,
            "LY" to DRESEL_AFRICA_OVERPASS_URL,
            "MA" to DRESEL_AFRICA_OVERPASS_URL,
            "MG" to DRESEL_AFRICA_OVERPASS_URL,
            "ML" to DRESEL_AFRICA_OVERPASS_URL,
            "MR" to DRESEL_AFRICA_OVERPASS_URL,
            "MU" to DRESEL_AFRICA_OVERPASS_URL,
            "MW" to DRESEL_AFRICA_OVERPASS_URL,
            "MZ" to DRESEL_AFRICA_OVERPASS_URL,
            "NA" to DRESEL_AFRICA_OVERPASS_URL,
            "NE" to DRESEL_AFRICA_OVERPASS_URL,
            "NG" to DRESEL_AFRICA_OVERPASS_URL,
            "RW" to DRESEL_AFRICA_OVERPASS_URL,
            "SC" to DRESEL_AFRICA_OVERPASS_URL,
            "SD" to DRESEL_AFRICA_OVERPASS_URL,
            "SH" to DRESEL_AFRICA_OVERPASS_URL,
            "SL" to DRESEL_AFRICA_OVERPASS_URL,
            "SN" to DRESEL_AFRICA_OVERPASS_URL,
            "SO" to DRESEL_AFRICA_OVERPASS_URL,
            "SS" to DRESEL_AFRICA_OVERPASS_URL,
            "ST" to DRESEL_AFRICA_OVERPASS_URL,
            "SZ" to DRESEL_AFRICA_OVERPASS_URL,
            "TD" to DRESEL_AFRICA_OVERPASS_URL,
            "TG" to DRESEL_AFRICA_OVERPASS_URL,
            "TN" to DRESEL_AFRICA_OVERPASS_URL,
            "TZ" to DRESEL_AFRICA_OVERPASS_URL,
            "UG" to DRESEL_AFRICA_OVERPASS_URL,
            "ZA" to DRESEL_AFRICA_OVERPASS_URL,
            "ZM" to DRESEL_AFRICA_OVERPASS_URL,
            "ZW" to DRESEL_AFRICA_OVERPASS_URL,
            "AE" to DRESEL_ASIA_OVERPASS_URL,
            "AF" to DRESEL_ASIA_OVERPASS_URL,
            "AM" to DRESEL_ASIA_OVERPASS_URL,
            "AZ" to DRESEL_ASIA_OVERPASS_URL,
            "BD" to DRESEL_ASIA_OVERPASS_URL,
            "BH" to DRESEL_ASIA_OVERPASS_URL,
            "BN" to DRESEL_ASIA_OVERPASS_URL,
            "BT" to DRESEL_ASIA_OVERPASS_URL,
            "CN" to DRESEL_ASIA_OVERPASS_URL,
            "GE" to DRESEL_ASIA_OVERPASS_URL,
            "HK" to DRESEL_ASIA_OVERPASS_URL,
            "ID" to DRESEL_ASIA_OVERPASS_URL,
            "IL" to DRESEL_ASIA_OVERPASS_URL,
            "IN" to DRESEL_ASIA_OVERPASS_URL,
            "IO" to DRESEL_ASIA_OVERPASS_URL,
            "IQ" to DRESEL_ASIA_OVERPASS_URL,
            "IR" to DRESEL_ASIA_OVERPASS_URL,
            "JO" to DRESEL_ASIA_OVERPASS_URL,
            "JP" to DRESEL_ASIA_OVERPASS_URL,
            "KG" to DRESEL_ASIA_OVERPASS_URL,
            "KH" to DRESEL_ASIA_OVERPASS_URL,
            "KP" to DRESEL_ASIA_OVERPASS_URL,
            "KR" to DRESEL_ASIA_OVERPASS_URL,
            "KW" to DRESEL_ASIA_OVERPASS_URL,
            "KZ" to DRESEL_ASIA_OVERPASS_URL,
            "LA" to DRESEL_ASIA_OVERPASS_URL,
            "LB" to DRESEL_ASIA_OVERPASS_URL,
            "LK" to DRESEL_ASIA_OVERPASS_URL,
            "MM" to DRESEL_ASIA_OVERPASS_URL,
            "MN" to DRESEL_ASIA_OVERPASS_URL,
            "MO" to DRESEL_ASIA_OVERPASS_URL,
            "MV" to DRESEL_ASIA_OVERPASS_URL,
            "MY" to DRESEL_ASIA_OVERPASS_URL,
            "NP" to DRESEL_ASIA_OVERPASS_URL,
            "OM" to DRESEL_ASIA_OVERPASS_URL,
            "PH" to DRESEL_ASIA_OVERPASS_URL,
            "PK" to DRESEL_ASIA_OVERPASS_URL,
            "PS" to DRESEL_ASIA_OVERPASS_URL,
            "QA" to DRESEL_ASIA_OVERPASS_URL,
            "SA" to DRESEL_ASIA_OVERPASS_URL,
            "SG" to DRESEL_ASIA_OVERPASS_URL,
            "SY" to DRESEL_ASIA_OVERPASS_URL,
            "TH" to DRESEL_ASIA_OVERPASS_URL,
            "TJ" to DRESEL_ASIA_OVERPASS_URL,
            "TL" to DRESEL_ASIA_OVERPASS_URL,
            "TM" to DRESEL_ASIA_OVERPASS_URL,
            "TW" to DRESEL_ASIA_OVERPASS_URL,
            "UZ" to DRESEL_ASIA_OVERPASS_URL,
            "VN" to DRESEL_ASIA_OVERPASS_URL,
            "YE" to DRESEL_ASIA_OVERPASS_URL,
            "AS" to DRESEL_OCEANIA_OVERPASS_URL,
            "AU" to DRESEL_OCEANIA_OVERPASS_URL,
            "CK" to DRESEL_OCEANIA_OVERPASS_URL,
            "FJ" to DRESEL_OCEANIA_OVERPASS_URL,
            "FM" to DRESEL_OCEANIA_OVERPASS_URL,
            "GU" to DRESEL_OCEANIA_OVERPASS_URL,
            "HM" to DRESEL_OCEANIA_OVERPASS_URL,
            "KI" to DRESEL_OCEANIA_OVERPASS_URL,
            "MH" to DRESEL_OCEANIA_OVERPASS_URL,
            "MP" to DRESEL_OCEANIA_OVERPASS_URL,
            "NC" to DRESEL_OCEANIA_OVERPASS_URL,
            "NF" to DRESEL_OCEANIA_OVERPASS_URL,
            "NR" to DRESEL_OCEANIA_OVERPASS_URL,
            "NU" to DRESEL_OCEANIA_OVERPASS_URL,
            "NZ" to DRESEL_OCEANIA_OVERPASS_URL,
            "PF" to DRESEL_OCEANIA_OVERPASS_URL,
            "PG" to DRESEL_OCEANIA_OVERPASS_URL,
            "PN" to DRESEL_OCEANIA_OVERPASS_URL,
            "PW" to DRESEL_OCEANIA_OVERPASS_URL,
            "SB" to DRESEL_OCEANIA_OVERPASS_URL,
            "TF" to DRESEL_OCEANIA_OVERPASS_URL,
            "TO" to DRESEL_OCEANIA_OVERPASS_URL,
            "TV" to DRESEL_OCEANIA_OVERPASS_URL,
            "UM" to DRESEL_OCEANIA_OVERPASS_URL,
            "VU" to DRESEL_OCEANIA_OVERPASS_URL,
            "WF" to DRESEL_OCEANIA_OVERPASS_URL,
            "WS" to DRESEL_OCEANIA_OVERPASS_URL,
        )

    private fun overpassContinentUrlsFor(point: GeoPoint): List<String> {
        val code = CountryLanguages.countryCodeIfLoaded(point) ?: return emptyList()
        return when (code) {
            "RU" -> {
                // Geofabrik splits Russia roughly along 45.1E (Volga/Ural eastward and Chukotka < 0E in Asia, 39E..45.1E overlapping).
                when {
                    point.lon < 0.0 -> listOf(DRESEL_ASIA_OVERPASS_URL)
                    point.lon < 39.0 -> listOf(DRESEL_EUROPE_OVERPASS_URL)
                    point.lon < 45.1 -> listOf(DRESEL_EUROPE_OVERPASS_URL, DRESEL_ASIA_OVERPASS_URL)
                    point.lon < 46.5 -> listOf(DRESEL_ASIA_OVERPASS_URL, DRESEL_EUROPE_OVERPASS_URL)
                    else -> listOf(DRESEL_ASIA_OVERPASS_URL)
                }
            }

            "FR" -> {
                when {
                    point.lon < -20.0 && point.lat < 10.0 -> listOf(DRESEL_SOUTH_AMERICA_OVERPASS_URL)
                    point.lon < -20.0 -> listOf(DRESEL_CENTRAL_AMERICA_OVERPASS_URL)
                    point.lon > 20.0 && point.lat < 0.0 -> listOf(DRESEL_AFRICA_OVERPASS_URL)
                    else -> listOf(DRESEL_EUROPE_OVERPASS_URL)
                }
            }

            "ES" -> {
                if (point.lat < 33.0 && point.lon < -10.0) {
                    listOf(DRESEL_AFRICA_OVERPASS_URL)
                } else {
                    listOf(DRESEL_EUROPE_OVERPASS_URL)
                }
            }

            "NL" -> {
                if (point.lat < 30.0) {
                    listOf(DRESEL_CENTRAL_AMERICA_OVERPASS_URL)
                } else {
                    listOf(DRESEL_EUROPE_OVERPASS_URL)
                }
            }

            "UM" -> {
                when {
                    point.lon in -100.0..0.0 -> listOf(DRESEL_CENTRAL_AMERICA_OVERPASS_URL)
                    point.lat > 20.0 && point.lon < 0.0 -> listOf(DRESEL_NORTH_AMERICA_OVERPASS_URL)
                    else -> listOf(DRESEL_OCEANIA_OVERPASS_URL)
                }
            }

            else -> {
                countryOverpassContinents[code]?.let(::listOf).orEmpty()
            }
        }
    }

    /**
     * Resolves Overpass continent endpoints for [box] in [servers]'s order. When [servers] holds the
     * built-in dresel.systems entry (`https://ovp.dresel.systems/api/interpreter`), replaces it in
     * place with the matching Geofabrik continent endpoint(s) for [box]'s centre and corners
     * (centre first, via [CountryLanguages.countryCodeIfLoaded]); over open sea or before the
     * country polygons are loaded, defers it behind global servers.
     */
    fun overpassServersForBox(
        servers: List<String>,
        box: GeoBox,
    ): List<String> {
        val centreLat = ((box.south + box.north) / 2.0).coerceIn(-90.0, 90.0)
        val centreLon = ((box.west + box.east) / 2.0).coerceIn(-180.0, 180.0)
        val south = box.south.coerceIn(-90.0, 90.0)
        val north = box.north.coerceIn(-90.0, 90.0)
        val west = box.west.coerceIn(-180.0, 180.0)
        val east = box.east.coerceIn(-180.0, 180.0)
        val samples =
            listOf(
                GeoPoint(centreLat, centreLon),
                GeoPoint(south, west),
                GeoPoint(south, east),
                GeoPoint(north, west),
                GeoPoint(north, east),
            )
        val continentMatches = samples.flatMap(::overpassContinentUrlsFor).distinct()
        val resolved = ArrayList<String>(servers.size + 1)
        val deferred = ArrayList<String>(1)
        for (server in servers) {
            if (server.trimEnd('/').equals(DRESEL_EUROPE_OVERPASS_URL, ignoreCase = true)) {
                if (continentMatches.isNotEmpty()) {
                    resolved += continentMatches
                } else {
                    deferred += server
                }
            } else {
                resolved += server
            }
        }
        if (deferred.isNotEmpty()) resolved += deferred
        return resolved.distinct()
    }
}
