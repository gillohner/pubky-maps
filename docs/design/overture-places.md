# Overture Maps places

Status: Spike measured on 2026-12-24 (`confidence >= 0.80` clears the bar), not built yet.

OpenStreetMap misses many local businesses, clinics, trades and small services, especially outside
city centres. Overture Maps' `places` theme (`2026-12-16.0`, `schema v2.1.0`) holds 99,022,406 places
worldwide from 12 open and partner sources (Meta 63.0 M, BrightQuery 17.0 M, Foursquare 10.3 M,
Microsoft 5.8 M, AllThePlaces 2.1 M, Uberall 0.55 M, PinMeTo 0.16 M, DAC 0.14 M, plus Birdeye,
Krick, OpenTravel and RenderSEO). It contains no OpenStreetMap data and is published under
CDLA-Permissive-2.0, Apache-2.0 (Foursquare) and CC0-1.0 (AllThePlaces), so it can live in a
separate file beside each region's OpenStreetMap search file.
Overture places carry names, categories, coordinates, websites, phones, emails, addresses and
`confidence` / `operating_status`, with no opening hours and no reviews.

## Spike measurements (2026-12-24)

Measured Overture release `2026-12-16.0` (`theme=places/type=place`, `part-00009`) against
OpenStreetMap's `switzerland.search.db` (built 2026-12-13, 612,758 named places) and
`liechtenstein.search.db` (1,952 non-line places).

### Matching rules

Each Overture entry with `operating_status` empty or `"open"` (excluding `permanently_closed` and
`temporarily_closed`: 3,131 closed in Zürich, 74 in Emmental) is compared against OpenStreetMap
non-line places (`line = 0`) within 300 m (expanded 500 m around each box edge):

1. Normalized phone match within 250 m (`+41` / `0041` / leading `0` normalized).
2. Normalized website match within 200 m (excluding multi-branch portals such as social networks,
   directories and nationwide chains unless within 150 m or sharing a name token).
3. Exact normalized name (folded accents, corporate suffixes such as `AG`, `GmbH`, `SA` stripped)
   within 250 m.
4. Whole-word containment or OSM `alt_name` word match within 150 m, token Jaccard `>= 0.5` or
   distinctive token overlap within 80 m, or `SequenceMatcher >= 0.85` within 120 m.

### Zürich and Emmental by confidence cut

Boxes measured:
- **Zürich** (`8.4480, 47.3200, 8.6250, 47.4350`): 22,703 OSM non-line places in box + margin;
  62,204 Overture places (59,073 open).
- **Emmental** (`7.6500, 46.8800, 7.9200, 47.0600`, Langnau i.E. / Sumiswald / Trubschachen):
  4,542 OSM non-line places in box + margin; 2,601 Overture places (2,527 open).

| Region | Confidence cut | Overture open | Matched OSM | Match % | Unmatched | Unmatched w/ web | Unmatched w/ phone |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Zürich | `>= 0.00` | 59,073 | 14,685 | 24.9 % | 44,388 | 32,552 | 37,905 |
| Zürich | `>= 0.50` | 53,693 | 14,064 | 26.2 % | 39,629 | 28,848 | 34,310 |
| Zürich | `>= 0.60` | 27,905 | 11,491 | 41.2 % | 16,414 | 13,908 | 14,378 |
| Zürich | `>= 0.70` | 25,386 | 11,011 | 43.4 % | 14,375 | 12,321 | 12,667 |
| Zürich | `>= 0.75` | 24,091 | 10,715 | 44.5 % | 13,376 | 11,599 | 11,906 |
| **Zürich** | **`>= 0.80`** | **20,969** | **9,698** | **46.2 %** | **11,271** | **10,242** | **10,349** |
| Zürich | `>= 0.85` | 18,613 | 8,348 | 44.9 % | 10,265 | 9,582 | 9,690 |
| Zürich | `>= 0.90` | 14,841 | 7,046 | 47.5 % | 7,795 | 7,274 | 7,412 |
| Zürich | `>= 0.95` | 11,582 | 5,896 | 50.9 % | 5,686 | 5,347 | 5,453 |
| Emmental | `>= 0.00` | 2,527 | 682 | 27.0 % | 1,845 | 1,312 | 1,645 |
| Emmental | `>= 0.50` | 2,394 | 669 | 27.9 % | 1,725 | 1,226 | 1,547 |
| Emmental | `>= 0.60` | 1,511 | 555 | 36.7 % | 956 | 842 | 884 |
| Emmental | `>= 0.70` | 1,414 | 540 | 38.2 % | 874 | 787 | 817 |
| Emmental | `>= 0.75` | 1,358 | 525 | 38.7 % | 833 | 757 | 784 |
| **Emmental** | **`>= 0.80`** | **1,261** | **493** | **39.1 %** | **768** | **709** | **733** |
| Emmental | `>= 0.85` | 1,013 | 300 | 29.6 % | 713 | 678 | 700 |
| Emmental | `>= 0.90` | 838 | 256 | 30.5 % | 582 | 551 | 572 |
| Emmental | `>= 0.95` | 657 | 206 | 31.4 % | 451 | 426 | 444 |

Why `>= 0.80` instead of lower or higher cuts:
- Between `0.50` and `0.60`, Overture adds 25,788 places in Zürich (24,724 in the `0.50–0.55` band),
  of which 24,198 come solely from BrightQuery business-registry rows (lawyers, holding companies,
  consultants). A 30-place spot check of `0.50–0.80` showed parked domains, mismatched foreign
  websites and wrong locations (`Lidl` at an empty address in Illnau-Effretikon).
- Raising the cut from `0.80` to `0.85` drops 193 of 493 OSM-matched places in Emmental (`39.1 %`
  down to `29.6 %`), and raising to `0.90` drops 24 % of Emmental's unmatched places including real
  services (`Prontophot` kiosks, dentists, `Ruedi Rüssel`, `Ärztezentrum Langnau`).

### Hand-check of 100 unmatched places (`confidence >= 0.80`)

50 random unmatched places from Zürich and 50 from Emmental (fixed seed `20261224`) were checked
against live websites (HTTP status and page title), Swiss directories and nearby OpenStreetMap
elements:

| Sample | Real & missing in OSM | Already in OSM (missed match) | Closed / stale | Non-POI |
| --- | --- | --- | --- | --- |
| Zürich (50) | 42 (40 exact + 2 rebranded active offices) | 2 (`竹園酒家` = Bamboo Inn; `kkiosk`) | 5 | 1 |
| Emmental (50) | 50 (31 HTTP 200 websites + 19 verified via local.ch / search.ch / official sites) | 0 | 0 | 0 |
| **Total (100)** | **92** (90 excluding 2 rebranded offices) | **2** | **5** | **1** |

At `confidence >= 0.80`, **92 of 100** unmatched places are real and missing in OpenStreetMap
(clearing the 80-of-100 threshold).

### Full-country numbers and region pack size

Measured across all Overture places tagged `country = 'CH'` (404,039 OSM non-line places in
`switzerland.search.db`) and `country = 'LI'` (1,952 OSM non-line places in
`liechtenstein.search.db`), stored in a separate prototype SQLite index (`<region>.overture.db`
with `place`, `cell`, `term`, `prefix`, `word`, `place_word`, `kind` and `details` for website,
phone and email):

| Region | Overture open `>= 0.80` | Matched OSM | Unmatched `>= 0.80` | Overture `.db` raw | Overture `.db.gz` | Current OSM `.search.db` (raw / `.gz`) |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Switzerland | 291,278 | 124,068 (42.6 %) | 167,210 | 60.0 MB | 25.3 MB | 137.6 MB / 67.0 MB |
| Switzerland (`>= 0.90` ref.) | — | — | 118,568 | 42.8 MB | 18.2 MB | 137.6 MB / 67.0 MB |
| Liechtenstein | 1,312 | 548 (41.8 %) | 764 | 336 KB | 135 KB | 819 KB / 392 KB |

- Over Switzerland's current region pack (`348.6 MB` map + `137.6 MB` / `67.0 MB` `.gz` search),
  adding `switzerland.overture.db` at `confidence >= 0.80` adds **+6.1 %** to download bytes
  (`25.3 MB` over `415.6 MB`) and **+12.4 %** to unpacked disk (`60.0 MB` over `486.2 MB`, about
  `359 B` raw / `151 B` gzipped per place).
- **Matched-place enrichment:** of the `124,068` OSM-matched places in Switzerland, `39,023`
  (`31.5 %`) lack a website in OSM and `58,554` (`47.2 %`) lack a phone in OSM.

## Design for build slices (not built yet)

1. **Pipeline (`pubky-maps-regions`):** build `<region>.overture.db` (`confidence >= 0.80`,
   `operating_status` not closed, unmatched against the region's OSM places) as a separate file
   listed under its own `files.overture` key in `regions.json`, separate from `<region>.search.db`.
   Never write Overture data back to OpenStreetMap.
2. **Search and map pins:** offline search queries `<region>.overture.db` after `<region>.search.db`,
   ranking Overture results under OSM results and drawing smaller, plainer pins on the map.
3. **Place page and Pubky writes:** an Overture place page shows `"From Overture, may be out of date"`
   and `"Not here?"` (stored locally on the phone to hide stale pins); Tags and Posts on an
   Overture place target its normalized website URL, or its `geo:` link when it has none. Matched
   OSM places may optionally show a missing phone or website from Overture, credited to Overture
   Maps Foundation.
4. **Attribution:** credit Overture Maps Foundation (`CDLA-Permissive-2.0`), Foursquare (`Apache-2.0`,
   including its `NOTICE.txt`) and AllThePlaces (`CC0-1.0`) in Settings → Map data and on the
   place page.
