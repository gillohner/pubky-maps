# Architecture

Pubky Maps is a Kotlin Multiplatform app with a Rust core. The UI and logic are shared Kotlin, so
iOS can reuse them later; the Rust core does the Pubky work. This page explains the modules, how
the core is built and bound, where data is kept, and how servers and checks are set up.

## Product constraints

These shape most of the design:

- **OpenStreetMap plus Pubky.** Map, search, routing and details come from OpenStreetMap-based
  public services. Tags, Posts, Bookmarks and Collections are written to the user's own homeserver.
- **Android first, iOS from the same code.** `shared` already declares iOS targets; they are not
  built yet.
- **Works without Synonym.** Every server is an editable, ordered list with fallbacks. With every
  Synonym host blocked, the app must start and show the map; a missing service makes a feature
  degrade, never the app stop (see [AGENTS.md](../AGENTS.md#works-without-synonym)).
- **The user chooses what is stored online** (see [Privacy](features/privacy.md)).

## Modules

| Module | What it holds |
| --- | --- |
| `shared` | UI and logic in Kotlin Multiplatform with Compose Multiplatform. Targets Android, `iosArm64` and `iosSimulatorArm64`. |
| `androidApp` | The Android app (`to.pubky.maps`): activity, application, background job, flavours. |
| `baselineprofile` | Generates the app's Baseline Profile and startup profile, measures cold starts, and measures the frame timing of the app's main paths, on an emulator; nothing in it ships. See [development.md](development.md#baseline-profile) and [Frame timing in CI](development.md#frame-timing-in-ci). |
| `core` | The Rust core: sign-in, the homeserver, the social objects, and typed posts (experimental, with a fork of the specs: [Typed posts](features/typed-posts.md#details)). See [core/README.md](../core/README.md). |
| `core/map-links` | Rust crate that reads and builds map links, with no network or FFI dependencies. See [core/map-links/README.md](../core/map-links/README.md). |
| `core/maps-specs` | Rust sub-spec crate (`pubky-maps-specs`) for the `maps` post kinds (`payment`, `condition`, `hazard`, `facts`, `found`, `route`), built on `pubky_social_specs::subspec`. See [core/maps-specs/README.md](../core/maps-specs/README.md). |

- The map is drawn by MapLibre Native through
  [maplibre-compose](https://github.com/maplibre/maplibre-compose) (OpenGL runtime).
- Versions of every tool and library are in `gradle/libs.versions.toml`.
- `shared` code is under `shared/src/commonMain/kotlin/to/pubky/maps/`, one folder per area:
  `account`, `cache`, `config`, `links`, `map`, `offline`, `osm`, `place`, `routing`, `search`,
  `settings`, `status`, `tracks`, `typed`, `ui`, `update`, `write`, `you`.

## The Rust core

The core (`core/`) does the Pubky work: sign-in with Pubky Ring or Pubky Passport, the homeserver, and the social
objects (Tags, Posts, photos, Collections, Bookmarks). Map links are read and built by
`core/map-links`, exposed through the core.

The process builds one core (`SharedCore`: its runtime, HTTP client and Mainline DHT node) on its
first use: a stored session or a running sign-in at start, the Account page, a map link, a call to
the homeserver, or typed posts. A start with nothing stored builds none. Place spelling and the spec
builders are library functions that need no core.

Gradle builds it:

- `:shared:generateCoreBindings` builds the core for this machine and generates its Kotlin bindings
  (UniFFI, called through JNA). The JVM host tests also use that build for real calls.
- `:androidApp:buildCoreForAndroid` builds `libpubky_maps_core.so` for arm64-v8a and x86_64 with
  cargo-ndk and packages it into the APK.

For the core's API, its build scripts and its advisory check, see
[core/README.md](../core/README.md).

## Sign-in and the session

1. The app opens Ring's `pubkyauth://` link in Pubky Ring (`to.pubky.ring`), or shows it as a QR code when Ring is not on this phone or is on another device.
   For Pubky Passport it opens Passport's `/authorize` page with the link in its fragment, in a
   Custom Tab of the browser.
2. Ring sends the user back with `pubkymaps://auth/…`; Passport sends nobody back (its link has no
   return links), and both approvals arrive through the sign-in relay.
3. A running sign-in and the session are stored encrypted with an Android Keystore key, never in a
   backup (`SecretStore`). A sign-out first writes an empty `signed-out` mark file (without needing
   the Keystore) and deletes it only once both are gone; a start that finds it deletes them and
   reads nothing else.
4. When the homeserver cannot be reached, the app stays signed in, shows the cached data and says so
   in the map's notice under the search bar.

The rules for secrets are in [AGENTS.md](../AGENTS.md#secrets-on-the-phone).

## Data on the phone

All of these are in the app's no-backup folder (`noBackupFilesDir`) unless noted, so they are never
in an Android backup.

| File | What it keeps | At sign-out |
| --- | --- | --- |
| `datastore/settings.json` (in `filesDir`, excluded from Android backups) | Settings: one JSON file with a schema version, written by AndroidX DataStore; only the user's own changes | Kept |
| `map-view.json` | The map's last view | Kept |
| `recent-searches.json` | Recent searches | Kept |
| `secrets/` | The Pubky session, OpenStreetMap OAuth token, and running sign-ins, encrypted with an Android Keystore key | Session removed |
| `account-cache.db` | The user's Profile name, Tags, Bookmarks, Collections, and public place posts/photos; the names, points and summaries kept for homeserver Bookmarks, collection items and posts; the outbox of writes; Pinakes' no-place and no-name answers (SQLDelight) | Deleted |
| `avatars/` | The signed-in user's cached Profile picture (`<publicKey>-<hash>.img`) | Deleted |
| `outbox-photos/` | Photos waiting in the outbox | Deleted |
| `collection-covers/` | Phone-only collection covers (`phone/`, kept) and cached homeserver collection covers (`account/`, deleted) | `account/` deleted, `phone/` kept |
| `phone-data.db` | What the user keeps on the phone only (Bookmarks, Collections) with their names, points and summaries; which `geo:` places were Bookmarked from a dropped pin or typed coordinates; locally hidden Overture places (`hidden_overture`) | Kept |
| `place-cache.db` | What each place page showed, for reopening offline | Kept (own Tags and collections shown only to the account that saw them) |
| `maplibre.db` | MapLibre's map cache and offline maps | Kept |
| `offline-places.db` | The offline place index and the OSM details of offline areas | Kept |
| `overpass-cache.db` | Cached Overpass 1/64° grid cells for map layers (Wheelchair access, Vegan, Hiking's `sac_scale` trails, Motorhomes, Foraging forests, outside-pack Transit fallback), kept up to 7 days | Kept |
| `offline-pubky-places.db` | Pubky places of offline areas and their Tags from Nexus | Kept |
| `note-outbox.db` | Map notes and OpenStreetMap place edits waiting to be sent, plus local optimistic place-page overrides | Anonymous notes and sent local overrides kept; signed-in OSM notes and pending edits deleted on OSM sign-out |
| `bitcoin-places.json` | BTC Map's places for the [Bitcoin layer](features/map.md#bitcoin), when they were last brought up to date and BTC Map's latest change among them | Kept |
| `fuel-prices/` | Cached `fuel-manifest.json` and per-country fuel price bundles (`<cc>.json.gz` / `<cc>.meta.json`) for the covered countries | Kept |
| `charger-status/` | Cached Netherlands live EV charger availability feed (`ndw-chargers.geojson.gz`, `ETag` and `Last-Modified` metadata) for [Live availability](features/places.md), read-only in Offline mode | Kept |
| `regions/` | The signed list of offline regions as fetched (`manifest.json`), when it was last fetched, the regions on the phone and their downloads (`regions.json`), the region packs, the regions' search and Overture files (`<region>.search.db`, `<region>.overture.db`, SQLite, opened read-only), the parts being downloaded and the regions' boundaries (`boundaries-<sha256>.geojson.gz`) | Kept |
| `typed-posts.json` | The app index of [typed posts](features/typed-posts.md#where-they-come-from) (experimental): yours and those of the people you follow | Deleted |
| `open-track.txt` | The GPX file of the track shown, under a line with its name, until the track is closed | Kept |
| `saved-routes/` | Planned routes and GPX tracks kept on the phone: the list (`index.json`, up to 500) and each route's GPX file (`<id>.gpx`; see [You](features/you.md#what-you-shows)) | Kept |
| `guidance-notifications-asked` | Marker written once in `no_backup/` so the `POST_NOTIFICATIONS` prompt appears only on the user's first **Start** | Kept |

Other files:

- `maplibre-copy.db` (in `cacheDir`): the copy of MapLibre's database the offline place index reads.
- `shared/` (in `cacheDir`): files the app shared (a route's GPX, the Bookmarked places', a collection's, an opened track's), lent to the app picked through
  `SharedFileProvider`; those over a day old are deleted at the next share.
- SharedPreferences `updates` (`direct` flavour): a found update's signed feed file.
- `regions/` in the app's folder on an SD card (`getExternalFilesDirs`): the packs of regions the
  user chose to keep there.

## Settings

Settings are one JSON file with a schema version, written by AndroidX DataStore
(`config/SettingsRepository.kt`, `config/SettingsCodec.kt`).

- Only the user's own changes are stored, so new defaults reach everyone who did not change that
  setting.
- A file from an older version is migrated step by step.
- A file from a newer version is read as far as it is understood.

## Server lists and fallback

Server addresses are ordered lists.

- The defaults live in `shared/src/commonMain/kotlin/to/pubky/maps/config/ServerDefaults.kt`. Users
  edit the lists in Settings.
- When a server fails, the next one in the list takes over. When a map style fails to load, the map
  tries the next one in the list.
- A part that is missing because every server of its list failed goes into `ServiceHealth`, and
  the map names it in its notice under the search bar (`map/MapNotices.kt`). Its **Try again** calls
  `ServiceHealth.tryAgain`, which asks each missing part's owner to ask its servers again; the owners
  register how with `whenTriedAgain` and say whether they had anything to ask (a part none of them
  can ask is taken back). `ServiceHealth.retrying` holds the parts asked that have not answered yet.
  A part whose owners ask different things (street-level photos: the place page and the photo
  layer) is reported with each owner's `reporter` key and stays missing while any of them has an
  outage; owners that ask the same servers the same thing (Pubky places) share the part's one key.
- The update feeds are fixed per build and not part of the user's settings.
- The Offline regions list holds signed lists (`regions.json`): every server is asked and the newest
  list signed with the build's key wins (`offline/regions/RegionCatalog.kt`). Both flavours check the
  signature with Bouncy Castle's Ed25519 (`androidApp/src/main/.../crypto/Ed25519Verifier.kt`); the
  keys are the update feed's (`BuildConfig.REGIONS_PUBLIC_KEYS`: the release key, and in debug and
  dev builds also the dev key).

Which feature uses which list: [Settings and servers](features/settings-and-servers.md#server-lists).
The Experimental Nexus list (`Service.ExperimentalNexus`, [typed posts](features/typed-posts.md)) is
edited on Settings → Experimental and left out of Server lists (`Service.listed`).

## Networking

- Kotlin HTTP goes through Ktor. Requests carry `User-Agent: PubkyMaps/<version>`.
- The core uses its own HTTP client with its own Mozilla root store, so Kotlin needs no TLS setup.
- Plain http is allowed only to `localhost` and `127.0.0.1`.
- MapLibre asks the app's resource provider (`offline/OfflineMapResources.kt`) for the map's styles
  and, while an offline map downloads, for every request. The provider also answers requests for map
  files on the phone (`offline/LocalMapFiles.kt`) without the network; region packs are read by
  `offline/regions/PmtilesArchive.kt`. Today only the debug build has such files, for the
  [region-pack emulator test](development.md#region-pack-scriptsciemulator-region-packsh).
- A region's search file is read where it lies (`offline/regions/RegionSearchFile.kt`), through
  Android's SQLite opened read-only (`AndroidRegionSearch.kt`), not through SQLDelight: the app
  neither creates nor migrates the file, and its tables are the pipeline's
  ([format](https://github.com/gillohner/pubky-maps-regions/blob/main/docs/search.md)). Search,
  place details and district and town ask `OfflineSources`, which asks the regions' files and the
  custom areas' `offline-places.db`.
- Offline mode (`net/OfflineMode.kt`): the clients of search, places, routing, Overpass and notes
  carry `OfflineModeGate`, which refuses a request off the phone while the mode is on; the map's
  resource provider answers every map request as a failed connection then. The app sets the mode
  from the stored setting.
- Image loading (`net/ImageLoading.kt`): Coil `ImageLoader` (`appImageLoader`) keeps normal CDN
  redirects for Pubky attachments and avatars, enforces same-origin redirects
  (`sameOriginImageHttpClient`) for Mangrove review photos (`SameOriginImageRedirectsKey`), and
  checks every HTTP redirect hop against `photoLink` (`publicPhotoImageHttpClient`) for place card
  images, website preview images and street-level photos (`PublicPhotoRedirectsKey`, with optional
  `AllowedPhotoOriginKey` for a configured Panoramax server). Both restricted clients construct
  lazily on first network use and isolate Coil memory and disk cache keys inside the loader.
- The downloaded regions' style, sprite and glyphs are assets (`androidApp/src/main/assets/regions/`,
  written by `scripts/regions/regions_style.py`); `offline/regions/RegionMapFiles.kt` answers them
  and the packs' tiles under `https://regions.pubky-maps.invalid/`.
- Region downloads use their own Ktor client (`offline/regions/RegionHttp.kt`): no limit on a
  request's length, 30 s of silence at most, range requests to go on, no compression on the way.
  A JobScheduler job (`RegionDownloadsJob.kt`, id 3) starts the process for waiting downloads when
  the phone has the network they need; the outbox has ids 1 and 2.

## Licence list

The open-source licence list is generated at build time:

- The AboutLibraries Gradle plugin lists the app's Gradle dependencies.
- `scripts/rust-licences.py` (Gradle task `listRustLicences`) lists the Rust crates linked into the
  core with their licence files, from `cargo tree` for the Android targets. The standard Apache-2.0
  text is stored once for every crate; a crate's own files are one licence, named after the
  licences they hold (a choice loses Apache-2.0 when that text is the shared one). A crate without
  licence files links the SPDX page of each licence it offers. `scripts/ci/rust-licences-check.py`
  checks the naming.

## Advisory checks

- **Maven libraries:** the libraries the app ships (the release APK and bundle of both flavours,
  Gradle task `listShippedLibraries`, which fails when one does not resolve; not the test, lint and
  build tools) are checked against the advisories of [OSV](https://osv.dev)
  (`scripts/ci/gradle-advisories.py`, CI `.github/workflows/gradle-advisories.yml`, when a
  dependency changes and every Monday). An advisory fails the check unless
  `gradle/advisory-ignores.toml` ignores it with a reason. An ignore that matches nothing any more
  fails too, and so does OSV not answering.
- **Rust crates:** `cargo deny` against RustSec, and one version of the Pubky SDK in the core. See
  [core/README.md](../core/README.md#advisories).

## Decisions

[Toolchain and build](decisions/toolchain-and-build.md),
[Privacy and servers](decisions/privacy-and-servers.md),
[Pubky and sign-in](decisions/pubky-and-sign-in.md)
