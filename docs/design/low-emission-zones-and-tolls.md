# Low emission zones and tolls by vehicle

Status: Built (`Slices A–C`, optional **Emission zones** map layer, and Valhalla `alternates` detour check); see [Directions](../features/directions.md) and [Map](../features/map.md).

Today [Settings → My vehicle](../features/settings-and-servers.md) lets drivers pick Car, Motorhome or Van, enter height, width, length and weight, pick a fuel or EV plug, and toggle **Avoid tolls**, **Avoid ferries** and **Avoid motorways**. Car routes send `costing_options.auto` (`height`, `width`, `length`, `weight`, `use_tolls`, `use_ferry`, `use_highways`) to Valhalla, while Valhalla's own toll flags (`summary.has_toll`, `maneuvers[].toll`), heavy-vehicle (`> 3.5 t`) toll rules, urban congestion charges, and low emission zones (LEZs) are not surfaced anywhere on the route sheet or map.

This spike measured OpenStreetMap data, live Valhalla routing (`valhalla1.openstreetmap.de`), and official keyless open datasets across Europe and non-European cities to decide what Pubky Maps can warn or calculate reliably, privately, and without API keys.

## 1. Low emission zones (LEZs)

### OpenStreetMap coverage (`boundary=low_emission_zone`)

Queried live via Taginfo and Overpass (`way["boundary"="low_emission_zone"]` + `relation["boundary"="low_emission_zone"]`):

- **Total elements:** `544` in Taginfo (`408` ways, `128` relations, `8` nodes); Overpass returned `537` ways/relations (`10.31 MiB` / `10,555.1 KiB` raw JSON, `1,701.6 KiB` gzipped), which collapse to **`212` unique zones** (`129` relations + `83` standalone ways) once relation outer-member ways are grouped.
- **Compacted size:** Simplifying all `212` zone geometries worldwide to `0.0005°` (~50 m) yields **`1,385.7 KiB` raw / `346.1 KiB` gzipped** — small enough to bundle or ship in a single tiny file.
- **Tag completeness across the `212` zones:** `184` have a `name`/`short_name`, `105` carry `:conditional` or `access:note`, `66` contain an `euro` or `green_sticker` token, `27` carry `opening_hours`, and `82` carry an official `website`/`url`.

Rough distribution across Europe and global cities (measured 2026-12-27):

| Region / City | OSM `low_emission_zone` count | Live examples & gaps |
| --- | ---: | --- |
| Spain | `55` | Madrid (3 zones incl. ZBE / Distrito Centro), Barcelona (7 zones, `Mo-Fr 07:00-20:00`) |
| Germany | `45` | Berlin (`green_sticker_germany`), Munich, Stuttgart (`fuel=diesel AND emissions<euro_5`), Leipzig; includes ~`10` repealed zones compared to UBA's `35` active list |
| France | `30` | Paris & Grand Paris (`name` only, no `conditional` tags), Lyon, Lille; Geneva border shows Annemasse Agglo (`200011773-ZFE-001`, `crit'air>=5`) |
| Netherlands | `24` | Amsterdam, Rotterdam, Maastricht, Eindhoven (`fuel=diesel AND emissions<euro_4/6`, zero-emission goods tags) |
| United Kingdom | `15` | London LEZ (`weight>3.5`, `emissions<euro_4`), Hackney/Islington ZEZ, Birmingham CAZ (`£8/day` car), Bristol, Sheffield, Dundee. Greater London ULEZ is only partially mapped (5 Redbridge boundary ways); the app takes its boundary from London Datastore |
| Italy | `9` | Milan `Area B` (`Mo-Fr 07:30-19:30; PH off`, no emission rules in OSM) and `Area C`, Rome `Fascia Verde`, Modena |
| Poland | `4` | Warsaw (`diesel<euro_4; petrol<euro_2`), Kraków, Szczecin, Katowice |
| Belgium | `3` | Brussels (`diesel<euro_6`, `petrol<euro_3`, electric/hydrogen exempt), Antwerp, Ghent |
| Switzerland | `0` named | Geneva `Stick'AIR` activates only during air-pollution peaks (no permanent boundary) |
| Non-European zones | `14` (`Bangkok` `2`, others) | `2` Bangkok, `3` Hong Kong franchised bus LEZs, `3` China, `2` Iran, `1` Bolivia, `1` Indonesia, `1` Kazakhstan, `1` US radio-quiet zone (`way/607449488`). Tokyo, New York, São Paulo, Nairobi, Dubai and Sydney have `0` entries in OSM |

### Official keyless open datasets checked live

| Source | Endpoint / format | Licence | Measured size & freshness | Notes |
| --- | --- | --- | --- | --- |
| **France** (`transport.data.gouv.fr` / `data.gouv.fr`) | `Base nationale consolidée des Zones à Faibles Émissions` (`aires.geojson` + `zfe_ids.csv`) | `odc-odbl` | `34` zones across `25` EPCIs; `1,637.1 KiB` raw / `630.9 KiB` gz; updated `2026-12-17` | `25/34` zones give structured `vp_critair`, `vul_critair`, `pl_critair` and `horaires`; fills OSM's missing Paris/Bordeaux/Toulouse Crit'Air thresholds |
| **Netherlands** (`opendata.ndw.nu`) | `emissiezones.xml.gz` (DATEX II v3 `ControlledZoneTablePublication`) | `CC0 1.0` | `139.4 KiB` gz / `749.9 KiB` raw; updated `2026-12-25` | Authoritative national milieuzone & zero-emission zones; returns `HTTP 429` on repeated fast fetches (must be cached/scheduled, never polled per route) |
| **UK** (`ckan.publishing.service.gov.uk`) | Clean Air Zone boundaries (ArcGIS / GeoJSON) | UK OGL | Per-city GeoJSONs (Sheffield, Bradford, etc.) | London Datastore publishes the London-wide ULEZ boundary (`LondonWideUltraLowEmissionZone.geojson`, EPSG:27700, UK OGL v2), which the app bundles; TfL Road Status API covers road corridors, not ULEZ polygons |
| **Italy (Milan)** (`dati.comune.milano.it`) | `disciplina_aree.geojson` | `CC BY` | `799.8 KiB` (`217` AP/ZTL geometries) | Covers pedestrian/ZTL areas; Area B and Area C boundaries are already clean in OSM |
| **Germany (UBA)** (`gis.uba.de`) | `website/umweltzonen/index.php` | Public agency table | `35` active, `23` repealed (`aufgehoben`) | HTML table gives authoritative active/repealed status and sticker rules; unauthenticated ArcGIS REST discovery returned `404` |
| **Spain** (`datos.gob.es`) | National catalog search | — | `HTTP 900 Maintenance` on 2026-12-27 | OSM already holds `55` Spanish ZBE polygons |

### Valhalla behaviour on LEZs

Measured live on `valhalla1.openstreetmap.de`:
- `DE Berlin -> Umweltzone center` (`14.2 km`, `35.9 min`): `has_toll = false`, zero warnings, routes directly into the Umweltzone.
- `UK London outer -> City` (crossing both ULEZ and London Congestion Charge, `14.2 km`, `40.5 min`): `has_toll = false`, zero warnings even with `use_tolls = 0.0`.

Valhalla does not read `boundary=low_emission_zone` or `type=toll` boundary relations (`London Congestion Charge` `relation/3045928`, `£15.00 GBP/day`).

Measured `2026-12-30` on `valhalla1.openstreetmap.de` for LEZ detours:
- `exclude_polygons` around `Umweltzone München` (`~33 km` circumference) failed with HTTP 400 `error_code: 167` (`"Exceeded maximum circumference for exclude_polygons: 10000 meters"`), ruling out city-sized `exclude_polygons` on the public server (Berlin `~45 km`, Stuttgart `~79 km`).
- Asking `alternates: 2` in the same `/route` request returned an outer-ring bypass avoiding `Umweltzone München` completely on `Garching -> Unterhaching` (`alt=0`: `25.8 km, 24.6 min` through the zone vs `alt=1`: `40.6 km, 28.8 min` via A99), while `Berlin Charlottenburg -> Adlershof` (`1` route), `Brussels E->W` (`1` route), `Grand Paris` (`3/3` routes inside A86 zone), `Stuttgart NW->SE` (`3/3`), `Madrid W->E` (`3/3`), and `Milan NW->SE` (`3/3`) had no non-crossing alternative. Checking the already-returned `alternates` locally picks clear bypasses with zero extra network requests; when no returned alternative clears a crossed blocked zone whose endpoints lie outside, up to four `type: "through"` requests round the zone (at `1.25×` box half-size, nearest side first, 1 req/s) search for a detour, auto-selecting within `1.5×` travel time and offering longer detours or destination-inside Park & Ride outside the zone.

---

## 2. Tolls by vehicle class

### What Valhalla returns today vs what the app reads

`Valhalla.kt` currently decodes `trip.summary.time`, `trip.summary.length` and `maneuvers[]`, ignoring `trip.summary.has_toll` and `maneuvers[].toll` that FOSSGIS Valhalla already returns on every `/route` response.

Live `/route` tests across 20 European and non-European corridors (`2026-12-27`, `costing="auto"` unless noted):

| Corridor | Default route | `use_tolls = 0.0` | `has_toll` (default -> no-toll) | Finding |
| --- | --- | --- | --- | --- |
| CH Zurich → Bern (A1 vignette) | `124.8 km`, `98.7 min` | `120.7 km`, `184.5 min` | `true` → `false` | Vignette motorways marked `toll=yes` in OSM; avoided cleanly |
| AT Innsbruck → Brenner (A13 Sondermaut) | `37.5 km`, `31.4 min` | `39.1 km`, `48.9 min` | `true` → `false` | Special toll corridor (`toll:special` in OSM) avoided cleanly |
| FR Paris → Lyon (A6 distance toll) | `465.8 km`, `297.5 min` | `492.0 km`, `453.3 min` | `true` → `false` | Distance-tolled autoroute avoided cleanly |
| FR Chamonix → Courmayeur (Mont Blanc) | `22.9 km`, `27.7 min` | `22.9 km`, `27.7 min` | `true` → **`true`** | `use_tolls=0` is a cost penalty, not a hard block when no free alternative exists |
| IT Milan → Bergamo (A4/A51 toll) | `54.3 km`, `55.0 min` | `56.9 km`, `85.1 min` | `true` → `false` | Distance toll avoided cleanly |
| SI Ljubljana → Koper (A1 vignette) | `105.0 km`, `69.4 min` | `114.8 km`, `153.4 min` | `true` → `false` | Vignette motorways avoided cleanly |
| CZ Prague → Brno (D1 vignette) | `207.5 km`, `131.9 min` | `229.4 km`, `273.5 min` | `true` → `false` | Vignette motorways avoided cleanly |
| SK Bratislava → Trnava (D1 vignette) | `58.4 km`, `48.3 min` | `54.9 km`, `67.4 min` | `true` → `false` | Vignette motorways avoided cleanly |
| HU Budapest → Győr (M1 e-vignette) | `121.3 km`, `83.4 min` | `126.0 km`, `157.4 min` | `true` → `false` | E-vignette motorways avoided cleanly |
| PT Lisbon → Porto (A1 toll) | `315.6 km`, `193.1 min` | `407.4 km`, `373.7 min` | `true` → `false` | Electronic/barrier toll avoided cleanly |
| HR Zagreb → Karlovac (A1 toll) | `53.6 km`, `50.7 min` | `57.7 km`, `81.3 min` | `true` → `false` | Distance toll avoided cleanly |
| GR Athens → Corinth (A8 toll) | `83.1 km`, `66.4 min` | `85.2 km`, `115.6 min` | `true` → `false` | Distance toll avoided cleanly |
| PL Poznań → Konin (A2 toll) | `107.4 km`, `86.4 min` | `99.6 km`, `115.9 min` | `true` → `false` | Concession motorway toll avoided cleanly |
| DE Lübeck Herrentunnel | `7.5 km`, `12.5 min` | `7.5 km`, `12.5 min` | `true` → **`true`** | Unavoidable tunnel toll still flagged `has_toll=true` |
| NO Oslo outer → center (Bomring) | `14.9 km`, `25.3 min` | `14.0 km`, `26.2 min` | `true` → **`true`** | City toll cordon flagged via gantry nodes even with `use_tolls=0` |
| UK Dartford Crossing (M25) | `8.9 km`, `18.6 min` | `8.9 km`, `18.6 min` | `true` → **`true`** | Crossing still used and flagged `has_toll=true` |
| US NJ → Manhattan (Lincoln Tunnel) | `7.6 km`, `11.3 min` | `7.6 km`, `11.5 min` | `true` → **`true`** | All Hudson crossings tolled; `use_tolls=0` still sets `has_toll=true` |
| JP Tokyo Haneda → Shinjuku (Shutoko) | `25.9 km`, `45.2 min` | `27.8 km`, `62.4 min` | `true` → `false` | Urban expressway tolls avoided cleanly |
| AU Sydney North → CBD (Harbour Bridge) | `4.4 km`, `7.1 min` | `4.4 km`, `7.2 min` | `true` → **`true`** | Unavoidable bridge toll flagged `has_toll=true` |
| **DE Berlin → Nuremberg (`weight=4.2`)** | `446.9 km` (`auto`), `440.6 km` (`truck`) | `446.9 km` (`auto`), `440.6 km` (`truck`) | `false` → **`false`** | **Critical gap:** Valhalla ignores `toll:hgv`, `toll:N2` (`4,824` DE ways), `toll:N3` (`357` DE ways) in both `auto` and `truck` |

### Why `> 3.5 t` motorhomes and tall campers (`> 2 m` / `> 3 m`) differ from cars

1. **Vignette vs weight-based national systems:**
   - **Switzerland:** `<= 3.5 t` needs the annual CHF 40 motorway vignette (avoided by `use_tolls=0`); **`> 3.5 t` motorhomes pay PSVA on ALL Swiss roads** (not avoidable by skipping motorways!).
   - **Austria:** `<= 3.5 t` needs the vignette plus `Sondermaut` (Brenner, Tauern, Arlberg, Karawanken, Bosruck/Gleinalm — tagged `toll:special` in OSM); **`> 3.5 t` motorhomes require a GO-Box** distance toll on all motorways/expressways (`S`/`A`), not a vignette.
   - **Germany & Belgium (`> 3.5 t`):** Germany tags `toll:N2` (`4,824` ways), `toll:N3` (`357` ways) and `toll:hgv` (`1,740` ways); Belgium tags `toll:hgv` extensively. Critically, **private M1 motorhomes (`Wohnmobil`) `> 3.5 t` are legally exempt** from German Lkw-Maut and Belgian Viapass, whereas commercial vans/trucks `> 3.5 t` pay — Valhalla ignores `toll:hgv`/`toll:N2`/`toll:N3` completely anyway.
   - **Slovenia, Czechia, Slovakia, Hungary, Romania, Bulgaria:** Vignette (`<= 3.5 t`) vs distance e-toll/OBU (`> 3.5 t`).
2. **Height-dependent motorway classes (France, Italy, Spain, Portugal):**
   - **France (`Tarifs autoroutes APRR`, `2026-02.csv`, Etalab `lov2`, `21,506` OD pairs):** Measured on `ALLAINES → AMBERIEU` (`462.6 km`):
     - Class 1 (`height <= 2.0 m`, `weight <= 3.5 t`, Car): **`€58.20`**
     - Class 2 (`2.0 m < height < 3.0 m`, `weight <= 3.5 t`, most motorhomes/campervans): **`€89.10`** (`+53 %`)
     - Class 3 (`height >= 3.0 m` or `weight > 3.5 t`, Décret art. 25.2): **`€143.00`** (`+146 %`)
   - **Data gap:** On `data.gouv.fr`, only `APRR` (`21,506` rows) publishes machine-readable toll tariffs; major French networks (Vinci/ASF/Cofiroute/Escota, SANEF/SAPN, ATMB/SFTRF) publish PDFs or web calculators only. Norway's `NVDB` (`vegobjekter/45`) returned `HTTP 400` without station-specific filters, and commercial multi-country toll price APIs require paid keys.

---

## 3. Privacy, global behaviour, and scope

- **On-device LEZ and vehicle-rule checks:** Never send `VehicleProfile` dimensions, weight, fuel/emission class, or the route's polyline to an external LEZ or third-party toll server. All polygon intersection (`route.points` vs compacted LEZ/congestion zones) and country vehicle toll-rule evaluations run offline on the phone; country and tolled-step classification asks only `/trace_attributes` on the same routing server that already planned the route, without sending vehicle dimensions, weight, fuel, or emission class.
- **No false assurances:** Missing OSM/open-data zones (such as Greater London ULEZ, temporary smog rules in Geneva/Paris, or unmapped municipal ZTLs) must never be reported as "clear". Always show warnings for matched zones/tolls with a link to the official authority and retain the road-sign disclaimer.
- **Global fallback:** Outside Europe, Valhalla's `summary.has_toll` + `maneuvers[].toll` already flags tolled expressways and crossings (measured in Tokyo Shutoko, NYC Lincoln Tunnel, and Sydney Harbour Bridge) without country-specific rules.

---

## 4. Recommended build slices (future work)

1. **Slice A — Surface Valhalla toll flags & vehicle-weight/height toll notices (built; see [Directions](../features/directions.md)):**
   - Decode `trip.summary.has_toll` and `maneuvers[].toll` in `Valhalla.kt`, and classify countries/tolled steps asynchronously via the same server's `/trace_attributes` (`edge_walk`).
   - Show one muted toll line on the Car route sheet (`"Motorway vignette needed"` for `CH`/`CZ`/`SK`/`SI`/`HU`, `"Vignette or toll needed"` for `AT`/`RO`/`BG`/`MD` up to 3.5 t, `"Includes tolls"` / `"Tolls on route — could not avoid"` otherwise, combined with country-aware vehicle rules joined with `" · "` while keeping any uncovered tolled country visible: `CH` heavy vehicle charge > 3.5 t on all roads, `AT` GO-Box or toll needed in Austria > 3.5 t on tolled roads, `FR` Class 2 `< 3.0 m` / Class 3 `>= 3.0 m` or `> 3.5 t` on tolled roads, and `DE`/`BE` HGV tolls for `> 3.5 t` vans while exempting private motorhomes) and `"Toll"` only on steps with >= 0.5 km or >= 50 % tolled outside both lists.
2. **Slice B — Offline LEZ & urban-toll polygon warnings (`~350–500 KiB` gzipped):**
   - Build a compact bundled asset (or scheduled feed configured in `config/ServerDefaults.kt`) from OSM `boundary=low_emission_zone` + `type=toll`, France `aires.geojson` (`odc-odbl`), and Netherlands `emissiezones.xml.gz` (`CC0 1.0`), omitting repealed zones verified against Germany UBA (`35` active, `23` repealed). Before shipping Slice B, verify ODbL share-alike and attribution handling for any external polygon merged alongside OSM polygons (or keep non-ODbL sources separated cleanly as with Overture) and confirm UBA's reuse terms.
   - Check `Route.points` locally on `Dispatchers.Default` against zone bounding boxes + point-in-polygon; show `"Crosses Berlin Umweltzone"` / `"Crosses London Congestion Charge"` on the route sheet with rules, active hours, and official URL.
3. **Slice C — Optional emission standard in Settings → My vehicle (deferred):**
   - Only after Slice B proves useful: add an optional Euro/sticker emission standard (`Euro 4/5/6`, `Crit'Air`, `Green sticker`) alongside the existing `VehicleProfile.fuelOrPlug` field, kept strictly on-device to tailor the LEZ banner between `"Allowed for Electric"` and `"Euro 6 diesel required"`.
4. **Out of scope without owner decision:**
   - Exact toll-cost calculation across Europe (no complete keyless source exists; requires a commercial/keyed provider or per-concessionaire scraper).
