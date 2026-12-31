# Security

What Pubky Maps protects, from whom, and which code does it. What each server learns in normal use is
in [Privacy](features/privacy.md#what-servers-learn). Paths are under
`shared/src/commonMain/kotlin/to/pubky/maps/` unless they start with another folder.

## What we protect

1. The Pubky session: whoever holds it can read and write the folders the sign-in asked for, as the user.
2. The user's private places: Bookmarks, points of their own, recent searches, the last map view.
3. The app itself: an update must come from this project.
4. The release and update-feed keys.

## From whom

- Anyone on the network, including a hostile or replaced mirror.
- Other apps on the phone, and links and files they hand over.
- People who write Posts, Tags, reviews, OpenStreetMap data or typed posts.
- A server on a list that answers with wrong data.
- A library or CI action that turns bad.

## What enforces it

| Risk | What the app does | Where |
| --- | --- | --- |
| The session is read from the phone's files | AES-256-GCM with a Keystore key that cannot be exported; the secret's name is bound in; stored outside backups | `shared/src/androidMain/.../account/EncryptedFileSecretStore.kt` |
| The session, OpenStreetMap token or sign-in link lands in a log | The types that hold them print `<redacted>`; the core cuts secrets out of error messages | `core/src/secret.rs`, `core/src/error.rs`, `account/PubkyCore.kt`, `osm/OsmAuth.kt`, `osm/OsmAccountController.kt` |
| The app gets more access than it needs | Pubky sign-in asks only for the social folders it writes and its own private folder; OpenStreetMap sign-in asks only for `read_prefs write_api write_notes` | [core/README.md](../core/README.md#api-in-short), `osm/OsmAuth.kt` |
| Another app fakes the return from Pubky Ring or OpenStreetMap | Return links check the running sign-in's random `nonce` / OAuth `state` (with PKCE `S256`); the tokens/session never travel in the return link | `core/src/auth.rs` (`parse_auth_callback`), `osm/OsmAuth.kt`, `osm/OsmAccountController.kt` |
| Pubky Ring sign-in leaves the app | Outgoing `pubkyauth://` links resolve and launch only `to.pubky.ring` by package (`<queries>` and `Intent.setPackage`), falling back to the QR code when Ring is absent or cannot open them | `shared/src/androidMain/.../account/AndroidPubkyRing.kt`, `androidApp/src/main/AndroidManifest.xml` |
| Traffic is read or changed | HTTPS only; plain HTTP only to `localhost` and `127.0.0.1` | `androidApp/src/main/res/xml/network_security_config.xml`, `config/ServerUrl.kt` |
| A forged update | Ed25519 signature over the feed, for this package and channel and a newer version; size, SHA-256, package and version of the APK, checked again before the installer; Android checks the signing key | `update/UpdateFeed.kt`, `update/UpdateChecker.kt`, `androidApp/src/direct/.../update/ApkUpdater.kt` |
| A forged or older offline region list | The same signature check; a list older than the kept one is refused; downloaded files must match their SHA-256, online streamed transit range reads check the signed byte size, `Content-Range`, consistent `ETag` and PMTiles structure, and names cannot leave the folder or replace the app's own files | `offline/regions/RegionManifest.kt`, `RegionCatalog.kt`, `RegionDownloads.kt`, `RegionHttp.kt` |
| An update feed, region list or pack, a map tile kept for offline use, an opened link's card or another user's typed post is made too big to hold | Each has a fixed size limit | `androidApp/src/direct/.../update/UpdateDownloads.kt`, `offline/regions/RegionHttp.kt`, `RegionManifest.kt`, `PmtilesArchive.kt`, `offline/MapLibreTiles.kt`, `core/src/links.rs`, `core/src/maps.rs` |
| A map, search, place, Overpass, routing, note, edit, metadata or image server sends an oversized answer | Every HTTP client and streaming reader enforces a size cap per kind of answer before buffering; route and public transport line decoding caps decoded points across each answer | `net/ResponseLimit.kt`, `search/SearchSources.kt`, `place/PlaceData.kt`, `routing/Routing.kt`, `routing/Valhalla.kt`, `routing/Transit.kt`, `osm/OsmNotes.kt`, `osm/OsmEdits.kt`, `offline/OfflinePlaceDetails.kt`, `offline/OfflineMapResources.kt` |
| A link in someone else's data starts another app | Card, credit, review and website links open only as `http(s)` | `place/PlaceTexts.kt` (`httpLink`), `place/OsmDetails.kt` (`webLink`), `map/MapRoute.kt` (`feedCredit`, search credits from fuel and charger feeds) |
| A short map link leads somewhere else | HTTPS to known short-link hosts only, at most 4 hops, headers only, no page is read | `core/map-links/src/redirect.rs` |
| A review photo points or redirects to another host | Review photos auto-load only from `files.mangrove.reviews` (`https://`), show other HTTPS hosts behind a **Load photo** tile, refuse HTTP redirects to another scheme, host or port before requesting the target, and isolate cache keys inside the image loader | `place/MangroveReviews.kt`, `net/ImageLoading.kt`, `place/PlacePage.kt` |
| A place card, website preview or street-level photo names or redirects to a local or plain-HTTP host | Card, website preview and street-level photos validate every address and HTTP redirect hop by the host name or address in the link (HTTPS with a public host name, or on the non-public Panoramax server asked only while the request stays on it), isolate their image caches and re-check cached snapshots on read, not what a host name resolves to | `place/StreetPhotos.kt` (`photoLink`), `place/PlaceParsers.kt`, `place/PlaceCache.kt`, `net/ImageLoading.kt` |
| Shared text or a GPX file is hostile | Size limits (16 KB, 10 MB); the GPX reader loads nothing external and defines no entities; an unreadable file is refused, not fatal | `links/IncomingLinks.kt`, `tracks/TrackFiles.kt`, `tracks/Gpx.kt` |
| An indexer invents a typed post, or names another file as one | The post is read from its author's homeserver, only at an exact typed post address, and checked by the core | [Typed posts](features/typed-posts.md#where-they-come-from) |
| A photo reveals where or with what it was taken | It is re-encoded, which drops all metadata; the location goes back in only with Photo locations set to Public, and never in a stay rounded to about 100 m (taken out again when it is sent) | `androidApp/src/main/.../photos/PhotoPreparer.kt` |
| A server learns a point of the user's own | Its page asks no server, and map layers wait until the user moves the map | `place/PlaceRef.kt` (`PlaceSource.Coordinates`), `map/MapPlacesLayer.kt` (`layerMayAsk`) |
| Background tracking without active guidance | The app requests no `ACCESS_BACKGROUND_LOCATION`; `GuidanceService` (`foregroundServiceType="location"`) starts only on **Start** while visible and stops itself on **End**, arrival, or task removal | `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/.../android/GuidanceService.kt` |
| Ongoing guidance notification on a locked screen | Guidance notification uses `VISIBILITY_PRIVATE` with a public version showing only `"Turn-by-turn guidance"` and no destination, stop, or street names | `androidApp/src/main/.../android/GuidanceService.kt` |
| Active guidance over the lock screen | `LockedGuidanceActivity` (`exported="false"`, empty `taskAffinity`, `excludeFromRecents="true"`, `launchMode="singleInstance"`) applies `setShowWhenLocked(true)` (never `setTurnScreenOn` and never in `AndroidManifest.xml`) and `setRecentsScreenshotEnabled(false)` (API 33+) only while **Show guidance on the lock screen** is on, `GuidanceService` owns the session, and pre-arrival guidance is active; it ignores its intent, exposes no navigation, search, place, account, or settings controls, and finishes on unlock, **End**, arrival, service stop, or when the setting turns off, leaving `MainActivity` without `showWhenLocked` behind the OS lock screen | `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/.../android/LockedGuidanceActivity.kt`, `androidApp/src/main/.../android/LockScreenGuidanceHost.kt`, `map/LockedGuidancePage.kt` |
| Another app reads the app's files | Its file providers are not exported. Another app gets one file by a grant for it alone: what the user shares, the photo the camera writes, a checked update for the installer | `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/.../tracks/SharedFiles.kt` |
| A signed-out phone still holds the account | Sign-out first writes a `signed-out` mark, under which a start restores nothing and no sign-in starts, then deletes the session, the account's cache and its waiting writes and photos (a photo that cannot be deleted then goes at the next start); what the user kept on the phone only stays | [Data on the phone](architecture.md#data-on-the-phone) |
| A shipped library has a known hole | Advisory checks for Rust and Maven libraries, on a change and every Monday | `.github/workflows/advisories.yml`, `gradle-advisories.yml` |
| A build step steals the signing key | Gradle never sees it; only the `sign` and `publish` jobs do, in a protected environment | `.github/workflows/release.yml`, [AGENTS.md](../AGENTS.md#no-secrets) |

## What is trusted

- Android, its Keystore and its installer.
- The user's homeserver, to store what they write.
- Pubky Ring or Pubky Passport, to approve a sign-in.
- The certificate authorities: Android's for the app, Mozilla's list in the Rust core.
- Servers the user adds. The app asks them what it would ask the built-in ones.

## Accepted risks

- **The homeserver operator can read private data.** `/priv` is not public, but it is not encrypted.
  Settings says so, and "Phone only" is the way around it.
- **Map and search servers see where you look.** They cannot draw or search a place without it. The
  servers can be changed, and Offline mode asks none of them.
- **Pinakes learns the links of your Bookmarks, Tags and Collections** kept on your homeserver, private
  ones too, when it names them. `geo:` points and what you keep on the phone only stay out.
- **The routing server learns both ends of a route,** also when one is a point of your own, and **on Start of a saved route or GPX track online it receives the whole line** (off in Offline mode).
- **The session opens without a screen lock,** so it can be restored when the app starts.
- **One key signs the update feed and the region list.** The list names its kind and the feed names
  none, and the app refuses one in place of the other.
- **Tags and Posts stay public.** Deleting one does not reach copies others made.
- **OpenStreetMap notes and edits under your OpenStreetMap account are public under your OSM name for good.** Staying anonymous keeps notes unattributed, and Pubky and OSM identities are never cross-posted.

## Not a concern

- The keys and certificate hashes in `release/`: they are public halves.
- `MainActivity` is exported: that is how map links and GPX files open.
- `BenchmarkSetupReceiver` is exported without a permission: it exists only in the benchmark build, which
  is never published.
- `android:allowBackup` is on: private data is in the no-backup folder, and settings (`datastore/`) are excluded by `fullBackupContent` and `dataExtractionRules`. The backup holds only the updater's state.
- Plain HTTP to `localhost`: it does not leave the phone.
- Test keys, sessions and recorded answers in the fixtures: made for the tests, valid nowhere.
- Map hosts without `autoVerify`: the project does not own them.

## Report a problem

This repository has no private channel for reports. Open an
[issue](https://github.com/gillohner/pubky-maps/issues) that says you found a security problem and in
which part of the app, and ask how to send the details. Leave out the steps to exploit it, and never
post a session, a sign-in link or a key.
