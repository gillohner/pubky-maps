# Pubky Maps

A maps app on OpenStreetMap with Pubky social data on top. You search, browse and get directions
on an open map, and you Bookmark, Tag and Post about places on your own homeserver, signed in with
Pubky Ring. It runs on Android; the shared Kotlin code also declares iOS targets, which are not
built yet. Every server is an editable list with fallbacks, so the app keeps working when Synonym's
servers are blocked.

**Status:** pre-release. There is no stable release yet.

## Install

Download the APK from the [edge release](https://github.com/gillohner/pubky-maps/releases/tag/edge)
and install it on Android 8.0 (API 26) or newer. Edge is rebuilt on every merge to `main`, and the
app updates itself from it: see [Updates](docs/features/updates.md).

## Features

- **Map:** light and dark OpenStreetMap map, your location, points of interest, Pubky places,
  layers. [Map](docs/features/map.md)
- **Search:** places, addresses and coordinates from Photon and Pinakes, people you follow ranked
  higher, also without a connection. [Search](docs/features/search.md)
- **Offline maps:** download areas with their places, details and Tags.
  [Offline maps](docs/features/offline.md)
- **Place pages:** details, opening hours, introductions, Tags, Posts, photos, "Also on", "Look it up on" and reviews.
  [Place pages](docs/features/places.md)
- **You:** your Profile, Bookmarks, Collections, Posts and Tags in one place, also offline,
  with Settings on its top bar. [You](docs/features/you.md)
- **Pubky social:** sign in with Pubky Ring; Bookmark, Tag, Post, add photos and keep Collections;
  writes wait offline. [Pubky social](docs/features/pubky-social.md)
- **Directions and guidance:** car, bike, on foot and public transport, with turn-by-turn voice.
  [Directions](docs/features/directions.md), [Public transport](docs/features/transit.md)
- **Departures:** the next trams, buses and trains at a stop in and around Switzerland.
  [Departures](docs/features/departures.md)
- **Street-level photos:** Panoramax photos of a place and a coverage layer.
  [Street-level photos](docs/features/street-level-photos.md)
- **Report a map problem:** anonymous OpenStreetMap notes, kept until sent.
  [Map notes](docs/features/map-notes.md)
- **Map links:** links from Google Maps, Apple Maps, OSM and other apps open here; Open in sends a
  place back. [Map links](docs/features/map-links.md)
- **Tracks:** a GPX file from another app shows its track and waypoints on the map. [Tracks](docs/features/tracks.md)
- **Settings and servers:** server lists, Open in, theme.
  [Settings and servers](docs/features/settings-and-servers.md)
- **Privacy:** you choose what is stored online. [Privacy](docs/features/privacy.md)
- **Updates:** the APK updates itself from a signed feed. [Updates](docs/features/updates.md)

## Quick start for developers

Requirements: JDK 17 or newer, the Android SDK, and Rust (stable, via rustup). An APK also needs
the Android NDK r27 or newer, `cargo-ndk` and two Rust targets. Details:
[Development](docs/development.md#requirements).

```sh
./gradlew ktlintFormat check verifyRoborazziDirectDebug   # format, tests, lint, screenshots
./gradlew recordRoborazziDirectDebug                     # new reference screenshots after a UI change
./gradlew installDirectDebug                             # build and install the debug APK
cargo test                                               # Rust core tests
```

Read [AGENTS.md](AGENTS.md) before you change anything: it has the gates every change must pass.

## Repository layout

| Path | What it holds |
| --- | --- |
| `androidApp/` | The Android app (`to.pubky.maps`), its flavours and reference screenshots |
| `shared/` | UI and logic in Kotlin Multiplatform and Compose Multiplatform |
| `core/` | The Rust core: sign-in, the homeserver and the social objects, bound through UniFFI |
| `core/map-links/` | Rust crate that reads and builds map links |
| `scripts/` | Core build scripts, CI and emulator tests, release and fixture scripts |
| `release/` | Public keys and certificate hashes for releases and the update feed |
| `.github/` | CI and release workflows |
| `docs/` | Feature docs, architecture, development and decisions |

## Documentation

- Features: [Map](docs/features/map.md), [Search](docs/features/search.md),
  [Offline maps](docs/features/offline.md), [Place pages](docs/features/places.md),
  [Pubky social](docs/features/pubky-social.md), [You](docs/features/you.md), [Directions](docs/features/directions.md),
  [Public transport](docs/features/transit.md), [Departures](docs/features/departures.md),
  [Street-level photos](docs/features/street-level-photos.md),
  [Map notes](docs/features/map-notes.md), [OpenStreetMap account](docs/features/osm-account.md), [Map links](docs/features/map-links.md),
  [Tracks](docs/features/tracks.md),
  [Settings and servers](docs/features/settings-and-servers.md),
  [Privacy](docs/features/privacy.md), [Updates](docs/features/updates.md),
  [Look and motion](docs/features/theme.md)
- [Product](docs/PRODUCT.md), [Design](docs/DESIGN.md) and [Security](docs/SECURITY.md): the rules a
  change must respect.
- [Architecture](docs/architecture.md): modules, the Rust core, data on the phone, servers.
- [Development](docs/development.md): build, run, tests, CI and releases.
- [Decisions](docs/decisions/README.md): what was decided and why, by topic.
- Designs for work in progress: [Redesign](docs/design/redesign.md),
  [Offline regions](docs/design/offline-regions.md),
  [Overture places](docs/design/overture-places.md),
  [Transit map](docs/design/transit-map.md),
  [Low emission zones and tolls](docs/design/low-emission-zones-and-tolls.md).
- [Data sources and attribution](docs/data-sources.md)
- [AGENTS.md](AGENTS.md): rules for every change. [CONTRIBUTING.md](CONTRIBUTING.md): how to
  contribute.
- [core/README.md](core/README.md): the Rust core's API.
  [core/map-links/README.md](core/map-links/README.md): every map link format.

## Data sources and attribution

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) (ODbL). Tiles from
[OpenFreeMap](https://openfreemap.org) and [VersaTiles](https://versatiles.org), search by
[Photon](https://photon.komoot.io) and Pinakes, routes by [Valhalla](https://github.com/valhalla/valhalla)
on FOSSGIS' server, street-level photos from Panoramax. The app shows each source's credits where
its data shows. Full list: [Data sources](docs/data-sources.md).

## Licence

MIT, see [LICENSE](LICENSE).
