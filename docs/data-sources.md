# Data sources and attribution

The app uses only public sources that need no key. Each one is credited where its data shows.

## Sources

- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under the
  Open Database Licence.
- Map tiles and styles: [OpenFreeMap](https://openfreemap.org) (styles Liberty and Dark, built on
  [OpenMapTiles](https://www.openmaptiles.org/)), with [VersaTiles](https://versatiles.org) (Colorful
  and Colorful Dark) as the fallback.
- Search: [Photon](https://photon.komoot.io) by komoot (OpenStreetMap data), Pinakes, and Overpass (for
  kind-of-place searches; offline language boundaries and preset names from
  [Natural Earth](https://www.naturalearthdata.com) public domain, Unicode CLDR, and
  [@openstreetmap/id-tagging-schema](https://github.com/openstreetmap/id-tagging-schema) under ISC).
- Additional offline places: [Overture Maps Foundation](https://docs.overturemaps.org/attribution/)
  (CDLA-Permissive-2.0), including [Foursquare OS Places](https://opensource.foursquare.com/places-notice-txt/)
  (Apache-2.0; Copyright 2024 Foursquare Labs, Inc.) and [AllThePlaces](https://alltheplaces.xyz/)
  (CC0-1.0), kept in a separate file per region and credited in Settings → Map data, on Overture
  place pages and in Map data while Overture results are shown.
- Place details of offline areas: Overpass (OpenStreetMap data). Offline place time zones:
  [timezone-boundary-builder](https://github.com/evansiroky/timezone-boundary-builder) (ODbL,
  OpenStreetMap-derived). Offline Swiss canton boundaries for car park vehicle-sleeping rules:
  [swisstopo swissBOUNDARIES3D](https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices)
  (Open Government Data, `place/ch-cantons.tsv.gz`, built by `scripts/place/build-swiss-cantons.py`),
  with each covered country or Swiss canton rule citing its linked source and check date:
  [TCS Switzerland](https://www.tcs.ch/de/camping-reisen/camping-insider/ratgeber/reisevorbereitung/wild-campen-in-der-schweiz.php),
  [TCS Europe](https://www.tcs.ch/de/camping-reisen/camping-insider/ratgeber/reisevorbereitung/wild-campen-in-europa.php),
  [Codice della Strada Art. 185](https://www.normattiva.it/uri-res/N2Ls?urn:nir:stato:decreto.legislativo:1992-04-30;285~art185),
  [Código da Estrada Art. 50-A](https://www.pgdlisboa.pt/leis/lei_mostra_articulado.php?nid=349&tabela=leis),
  [Naturvårdsverket](https://www.naturvardsverket.se/en/topics/the-right-of-public-access/activities-and-places/camper-roof-top-tent-or-caravans)
  and [MLIT](https://www.mlit.go.jp/road/soudan/soudan_03_04.html).
- Routes: [Valhalla](https://github.com/valhalla/valhalla) on [FOSSGIS](https://www.fossgis.de)' public
  server (OpenStreetMap data), credited under each route.
- Low emission zones (checked offline on the phone for car routes): Germany
  [Umweltbundesamt](https://gis.uba.de/website/umweltzonen/index.php) (active/repealed zones and
  diesel/petrol passage bans, including Stuttgart's inner zone), France
  [transport.data.gouv.fr / BNZFE](https://www.data.gouv.fr/datasets/base-nationale-consolidee-des-zones-a-faibles-emissions/)
  (ODbL), Netherlands [NDW Open Data](https://opendata.ndw.nu) (`emissiezones.xml.gz`, CC0 1.0),
  Spain [Atlas ZBE](https://atlaszbe.es) (ODbL 1.0, aggregating
  [DGT](https://nap.dgt.es) CC BY 4.0, [MITECO](https://www.miteco.gob.es) and municipal
  ordinances), UK [London Datastore](https://data.london.gov.uk/dataset/london-wide-ultra-low-emission-zone-2023)
  (Open Government Licence v2, Greater London ULEZ boundary), and
  [OpenStreetMap](https://www.openstreetmap.org/copyright) (ODbL), with officially exempt
  through-roads (Berlin `A 100`, Bordeaux `A 630`, Saint-Étienne `M 201`/`N 88`/`A 47`/`A 72`,
  Grand Paris `A 86`, London LEZ and ULEZ `M25`) cut out from checked-in corridor shapes backed by
  verbatim official quotes (`scripts/lez/excluded-motorway-cuts.tsv`, carrying optional SHA-256
  source-shape digests written by `scripts/lez/build-lez.py --write-cuts` so weekly builds warn on
  source geometry drift alongside per-country/reference `osm:*` ID coverage checks).
- Fixed enforcement cameras (`routing/cameras.tsv.gz` and simplified country rule borders
  `routing/camera-borders.tsv.gz`, built by `scripts/cameras/build-cameras.py`): worldwide speed,
  red-light and average-speed cameras and OpenStreetMap `admin_level=2` country boundaries
  (`CH`, `LI`, `FR`, `DE`) built offline from
  [OpenStreetMap](https://www.openstreetmap.org/copyright) (ODbL 1.0) via University of Freiburg's
  [QLever OSM Planet](https://qlever.dev/api/osm-planet) SPARQL endpoint (`highway=speed_camera`
  and `type=enforcement` relations). The dataset header records its snapshot date (`YYYY-MM-DD`);
  it is renewed by running `scripts/cameras/build-cameras.py` outside CI and committing the
  updated file (`androidApp/src/main/assets/routing/cameras.tsv.gz`) as a normal change, while
  `.github/workflows/cameras-data.yml` validates the builder and committed dataset via
  `scripts/cameras/cameras-check.py`.
- Public transport routes: [Transitous](https://transitous.org) (MOTIS 2, worldwide), credited under
  each trip list (`https://transitous.org/sources/`) and in Map data, with Swiss 1st/2nd class
  occupancy and platform enrichment from [opentransportdata.swiss](https://opentransportdata.swiss)
  via Opendata.ch's [Transport API](https://transport.opendata.ch).
- Departures: Opendata.ch's [Transport API](https://transport.opendata.ch) from the Swiss national
  timetable on [opentransportdata.swiss](https://opentransportdata.swiss) inside the Swiss box,
  and [Transitous](https://transitous.org) ([sources](https://transitous.org/sources/)) via its
  public MOTIS 2 API worldwide and as fallback, each credited under a stop's departures when it answers.
- Street-level photos: Panoramax (CC BY-SA 4.0, Etalab 2.0), credited under each photo.
- The Layers panel's tiles, each credited in Map data while drawn: elevation for Terrain from
  [Mapterhorn](https://mapterhorn.com/attribution), then
  [AWS Terrain Tiles](https://registry.opendata.aws/terrain-tiles/) (Mapzen and its
  [sources](https://github.com/tilezen/joerd/blob/master/docs/attribution.md)); Satellite imagery from
  [swisstopo](https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices) (OGD),
  [IGN France](https://cartes.gouv.fr/cgu) (Licence Ouverte 2.0), [basemap.at](https://basemap.at)
  (CC BY 4.0), [PDOK](https://www.pdok.nl) (CC BY 4.0), [PNOA Spain](https://www.ign.es)
  (CC BY 4.0 scne.es), [Digitaal Vlaanderen](https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/gebruiksrecht-en-privacyverklaring-geografische-webdiensten),
  [Geoportal Berlin](https://www.govdata.de/dl-de/zero-2-0) (dl-de-zero-2.0),
  [Geobasis NRW](https://www.bezreg-koeln.nrw.de/geobasis-nrw) (dl-de-zero-2.0),
  [Bayerische Vermessungsverwaltung](https://geodatenonline.bayern.de) (CC BY 4.0),
  [LGV Hamburg](https://www.hamburg.de/bsw/landesbetrieb-geoinformation-und-vermessung) (dl-de/by-2-0),
  [Landesamt GeoInformation Bremen](https://www.geo.bremen.de) (CC BY 4.0),
  [LGL-BW](https://www.lgl-bw.de/impressum) (dl-de/by-2-0),
  [HVBG Hessen](https://hvbg.hessen.de) (dl-de/zero-2-0),
  [LGLN Niedersachsen](https://ni-lgln-opengeodata.hub.arcgis.com/) (CC BY 4.0),
  [LVermGeo SH](https://www.schleswig-holstein.de/lvermgeo) (CC BY 4.0),
  [LGB Brandenburg](https://geobasis-bb.de) (dl-de/by-2-0),
  [GeoSN Sachsen](https://www.geosn.sachsen.de) (dl-de/by-2-0),
  [LVermGeo LSA](https://www.lvermgeo.sachsen-anhalt.de) (dl-de/by-2-0),
  [LAiV Mecklenburg-Vorpommern](https://www.laiv-mv.de/) (CC BY 4.0),
  [LVermGeo Rheinland-Pfalz](https://www.lvermgeo.rlp.de/) (dl-de/by-2-0),
  [LVGL Saarland](https://www.saarland.de/lvgl) (dl-de/by-2-0),
  [TLBG Thüringen](https://tlbg.thueringen.de) (CC BY 4.0),
  [Regione del Veneto](https://idt2.regione.veneto.it/) (IODL 2.0),
  [Autonome Provinz Bozen](https://geoservices.buergernetz.bz.it/geokatalog) (CC BY 4.0),
  [Regione Lombardia](https://www.geoportale.regione.lombardia.it/) (CC BY 4.0),
  [Maanmittauslaitos](https://www.maanmittauslaitos.fi/en) (CC BY 4.0),
  [Stockholms stad](https://dataportalen.stockholm.se/) (CC0),
  [Göteborgs Stad](https://catalog.goteborg.se/catalog/6/datasets/892) (CC0),
  [GUGiK Geoportal](https://www.geoportal.gov.pl),
  [Geospatial Information Authority of Japan (GSI)](https://maps.gsi.go.jp/development/ichiran.html),
  [ACT Government / Aerometrex](https://www.actmapi.act.gov.au/home),
  [NSW Spatial Services](https://www.spatial.nsw.gov.au) (CC BY 4.0),
  [State of Queensland](https://www.data.qld.gov.au/dataset/queensland-imagery-latest-state-program-public-basemap-service) (CC BY 4.0),
  [City of Melbourne](https://data.melbourne.vic.gov.au/explore/dataset/2020-aerial-imagery-true-ortho/information/) (CC BY 4.0),
  [State of Tasmania (LISTmap)](https://www.thelist.tas.gov.au/),
  [City of Toronto](https://open.toronto.ca/open-data-license/) (OGL),
  [Prefeitura de São Paulo / GeoSampa](https://geosampa.prefeitura.sp.gov.br/) (CC BY-SA 4.0),
  [Prefeitura do Rio de Janeiro / IPP](https://www.rio.rj.gov.br/web/ipp),
  [IPPUC Curitiba](https://geocuritiba.ippuc.org.br/),
  [USGS The National Map](https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer)
  (public domain), and [Sentinel-2 cloudless 2016](https://s2maps.eu) by EOX IT Services (CC BY 4.0,
  modified Copernicus Sentinel data 2016 and 2017); passenger Transit vectors from regional
  `.transit.pmtiles` packs and `z14+` Overpass fallback outside them (OpenStreetMap data), or custom
  user-configured raster tiles such as
  [OpenRailwayMap](https://www.openrailwaymap.org) (CC BY-SA 2.0, OpenStreetMap data); Cycling and
  Hiking from
  [Waymarked Trails](https://waymarkedtrails.org) (OpenStreetMap data).
- Pubky data: Pinakes (place cards with their own credits) and Nexus (Tags, Posts, counts).
- Place introductions and travel guides: [Wikipedia](https://www.wikipedia.org) and
  [Wikivoyage](https://www.wikivoyage.org) (CC BY-SA 4.0), fetched in the phone's language when a
  place page opens and credited in the **About** and **Travel guide** sections.
- Open reviews: [Mangrove](https://mangrove.reviews) (CC BY 4.0, or CC BY-SA 4.0 / 3.0 where
  specified per review), read-only when a place page opens and credited in **Reviews from Mangrove**
  and at the bottom of the page.
- External place lookups (**Look it up on**): Booking.com, Tripadvisor and Google Maps open in your
  browser or installed app only when tapped (exact links from Pinakes, OpenStreetMap or your own
  typed `facts` posts when known, or a search by name and town), with no data fetched from them and
  no affiliate codes.
- Foraging forecast: [Open-Meteo](https://open-meteo.com/en/terms) (CC BY 4.0), 14-day rain and
  temperature per 0.1° grid cell while Nature is open or pinned to the map, credited in Map data and on the
  forecast sheet.
- Fuel prices: whole-country open official feeds built into gzipped JSON per country (`fr`, `es`,
  `it`, `at`, `pt`, `si`, `hr`, `dk`, `lu`, `be`, `is`, `au`, `mx`, `tw`) and credited on each station's place page:
  France [data.economie.gouv.fr / Prix des carburants](https://www.prix-carburants.gouv.fr/)
  (Etalab Licence Ouverte 2.0), Spain
  [Ministerio para la Transición Ecológica / Geoportal Gasolineras](https://geoportalgasolineras.es/),
  Italy [MIMIT Osservaprezzi Carburanti](https://carburanti.mise.gov.it/) (IODL 2.0), Austria
  [E-Control Spritpreisrechner](https://www.e-control.at/), Portugal
  [DGEG Preços dos Combustíveis](https://precoscombustiveis.dgeg.gov.pt/), Slovenia
  [goriva.si / Ministry of the Economy](https://goriva.si/), Croatia
  [mzoe-gor.hr](https://mzoe-gor.hr/), Denmark
  [OK](https://mobility-prices.ok.dk/api/v1/fuel-prices),
  [Shell](https://shellpumpepriser.geoapp.me/v1/prices) and
  [Q8/F24](https://beta.q8.dk/Station/GetStationPrices?page=1&pageSize=2000) under
  [BEK 1351/2025](https://www.retsinformation.dk/eli/lta/2025/1351), Luxembourg
  [STATEC Prix maxima des carburants](https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/)
  (CC0 1.0, legal maximum prices), Belgium
  [Statbel / FPS Economy](https://statbel.fgov.be/en/themes/energy/official-rate-petroleum-products)
  (CC0, legal maximum prices), Iceland [Gasvaktin](https://gasvaktin.is/) (MIT), Western
  Australia [FuelWatch](https://www.fuelwatch.wa.gov.au/) (attribution with link required),
  Mexico [Comisión Reguladora de Energía](https://www.gob.mx/cre) (Libre Uso MX open data), and
  Taiwan [CPC Corporation, Taiwan](https://www.cpc.com.tw/) (official retail list prices).
- Live EV charger status (Netherlands): [NDW Open Data](https://opendata.ndw.nu) (CC0 1.0),
  credited on the live availability section and in the place page's Map data credit.
- Icons: [Material icons](https://github.com/google/material-design-icons) (Apache-2.0).

## Where credits show

- The map always shows the credits of the style it draws.
- Settings → Map data lists every source of the map and of search.
- A route's credits (the routing server and "Report a map error") are in the map's Map data panel while it shows.
- A credit's "©" stays on the line of the name it goes with when a line wraps.

The server defaults, with each server's credit, are in
`shared/src/commonMain/kotlin/to/pubky/maps/config/ServerDefaults.kt`.
