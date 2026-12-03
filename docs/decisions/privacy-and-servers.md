# Decisions: privacy and servers

Format and how to add one: [README](README.md).

## Settings storage

- 2026-11-25 **Settings are one JSON document with a `schemaVersion`, in AndroidX DataStore, not multiplatform-settings.** DataStore writes atomically, serialises edits, has a corruption handler and a Flow, and a typed document versions more safely than loose keys.
- 2026-11-25 **Only the user's own changes are stored; everything else follows the code defaults.** A later release must be able to move a default for everyone who never touched it. It follows that a release making a privacy default less private must pin the old value for existing users in a schema migration.
- 2026-11-25 **Migrations are one JSON-to-JSON step per version, applied in order on read; a file from a newer version is read as far as understood.** No app start may fail on settings, and a downgrade should keep as much as possible.
- 2026-11-25 **A stored choice a kind does not offer becomes the kind's most private choice, and an unreadable settings file becomes defaults with every kind at its most private choice.** The default (homeserver private for Bookmarks and Collections) may be less private than what the user had chosen. (Replaces: invalid values fall back to the default.)
- 2026-12-01 **While the settings file cannot be opened, the app runs on the lost-file settings, but the Pinakes change check and waiting map notes follow only the settings read from the file (waiting notes wait for them and go to their list); a note the user sends and the other requests use the lost-file settings, except the core's relays (next line).** Taken as the Pinakes baseline, the built-in list made a custom list read a second later count as a change and every page asked again, and a waiting note could go to a server the user removed; what the user asks for must not hang on failing storage. The cost: what the built-in Pinakes list answered meanwhile is not asked again when the user's own list is read (a page it knew as no place stays hidden up to 1 h, also across a restart; one it knew as a place stays shown for the run; a place it knew no name or point for is not asked again for 7 days), accepted as storage that cannot be opened is rare and a custom list usually keeps the built-in servers; a change of the user's list still asks those answers again.
- 2026-12-02 **The Rust core waits up to 5 s for the settings read from the file before it takes the lost-file Pkarr and sign-in relays.** The core keeps its relays for the whole run, so taking the lost-file lists at once kept them until the next start, though the file is usually read a second later. 5 s covers the reads tried again after 1 s and 3 s. It delays only the core's first use (sign-in, account data and writes, a short map link), and only on failing storage. (Replaces: the core's relays use the lost-file settings.)
- 2026-11-25 **Settings are read before the map's first frame (a blank window for a few ms).** Starting on the default style and switching to the user's own would load two styles and flash.

## Server lists

- 2026-11-25 **Server URLs must be https; plain http only for `localhost` and `127.0.0.1`, which the network security config allows for exactly those two hosts.** A local server or one reached through `adb reverse` is a real development need and never leaves the phone; `10.0.2.2` and LAN addresses are refused, as cleartext on a LAN is not "development only". No user:password, no fragment; scheme and host lower-cased so duplicates are caught.
- 2026-11-25 **A list keeps at least one server; Reset to defaults shows only for a changed list and asks first; a list edited back to the defaults follows the defaults again.** New defaults must reach users whose list matches them.
- 2026-11-27 **Server lists reorder by drag (a handle or a long press on the row) with `sh.calvin.reorderable`; Move up and Move down stay as TalkBack actions.** The library handles auto-scroll and non-reorderable rows in the same list, and a drag needs a non-drag alternative (WCAG 2.5.7). The order is saved once on drop. (Replaces: an overflow menu per row.)
- 2026-11-27 **A dropped order whose store write fails stays on the list until the list changes or the page reopens.** Telling a failed write apart would need the update job threaded through every settings page for a rare case, and the app keeps using the stored order meanwhile.
- 2026-11-25 **A user-added map style credits its own host plus OpenStreetMap; the OSM credit is always in Map data.** Nearly every web map style draws OSM data, and the ODbL credit must not disappear when the defaults are replaced. (Replaces: a user-added style credits only its own name.)
- 2026-11-25 **Servers under pubky.app, pubky.org, synonym.to and our development hosts get a "Synonym" badge.** Users should see what depends on Synonym, the company behind Pubky, or on the Pubky Maps team. By default Pinakes, Nexus, the Pkarr relays and the sign-in relay are Synonym's; map styles and Photon are not.
- 2026-11-25 **Default Pkarr relays and sign-in relay come from the pubky SDK's defaults; no extra Nexus or Photon fallback; relay.pkarr.org left out.** No other public keyless Photon or Nexus with the needed API existed, and that relay's operator was unclear.
- 2026-11-25 **The core takes the Pkarr and sign-in relay lists when it is built at app start; a change applies from the next start.** The core is built once per process (one DHT node), and a running sign-in's link names its relay.

## Works without Synonym

- 2026-11-25 **Missing services go into `ServiceHealth`, and the map names them in its status line at the top ("Can't reach your homeserver"); map styles keep their own notice with Retry.** A missing service must make a feature degrade visibly, never the app stop.
- 2026-11-25 **A stored session shows the cached user at once and restores in the background; network errors, 5xx and 429 keep the user signed in offline.** A user whose homeserver is blocked must still see their own data.

## What is stored online

- 2026-11-25 **Bookmarks default to homeserver private (choices phone only or homeserver private).** There is no public bookmark in the specs, and syncing across devices is their point, as in Google Maps and Organic Maps.
- 2026-11-25 **Collections default to homeserver private (phone, private or public), and each new collection asks.** Nothing is public until the user says so; a collection is made public on purpose, as Google Maps also asks per list.
- 2026-11-25 **Photo locations default to phone only: the GPS spot is removed before a photo is posted (choices phone only or public).** GPS in a public photo often reveals a home; the photo still shows at the place the user picked.
- 2026-11-25 **Tags and Posts show as "Always public" with a Public badge and no control.** They are public by nature in Pubky, and a fake choice would mislead.
- 2026-11-25 **Home and work, check-ins, recorded tracks and location history default to phone only.** These reveal where someone lives, works and moves. Home and work and location history can never be public.
- 2026-12-01 **What is stored online lists only the kinds the app has (Bookmarks, Collections, Photo locations, Tags, Posts); the others keep their stored choices.** A choice nothing reads changes nothing, and a control is shown only when it works. The feature that brings a kind back shows its row again with the user's choice.
- 2026-12-01 **The public kind "Reviews and posts" is named "Posts"; its stored key stays `reviews_and_posts`.** The app writes Posts (a review is a Post), and the wording follows pubky.app.
- 2026-11-25 **Storage choices open a radio dialog with a one-line explanation under each option; "Homeserver, private" says it is readable by the homeserver operator.** `/priv` is not encrypted.
- 2026-12-01 **Settings no longer shows Follow local rules; the setting stays in the file, on by default.** No feature has a country rule yet, and a control is shown only when it works; a stored choice stands once the first such feature shows it again. (Replaces: one switch in its own Local rules group.)

## Phone-only data and secrets

- 2026-11-25 **The local database and secrets live in the no-backup folder.** Neither the session nor `/priv` data must go into an Android backup.
- 2026-11-25 **Secrets are AES-256-GCM files encrypted with a non-exportable Android Keystore key, with the secret's name as associated data; a file that does not decrypt reads as absent and is deleted. Not androidx.security-crypto.** A session must restore at start without user authentication, and security-crypto is deprecated.
- 2026-11-25 **Data kept on the phone only lives in its own `phone-data.db`, not tied to the account: kept at sign-out, never uploaded; changing the setting later does not move existing items.** Moving data on a setting change is a surprise upload or deletion.
- 2026-11-25 **Typed coordinates never leave the phone: a page of typed coordinates asks no source, and the Pubky places layer asks nothing until the map is moved.** A box centred on the view would tell Pinakes the typed point.
- 2026-11-27 **A dropped pin is a point of the user's own and is asked of no server.** A long-pressed point can be the user's home, the same rule as typed coordinates.
- 2026-11-28 **Street-level photos are not asked for a point of the user's own (dropped pin, typed coordinates, a `geo:` Bookmark such as home).** Those pages promise no request, and a home point must not reach a photo server.
- 2026-11-25 **Links from card data (Also on, image and text credits) open only as http(s) addresses.** They come from other people's references and Wikidata, and an `intent:` or `javascript:` link behind a "Google Maps" button could start another app.
- 2026-11-30 **Places are named from their Pinakes card, not Overpass or the OSM API; `geo:` places and phone-only data are never asked.** The app already asks Pinakes about each Bookmark when its page opens, so no new third party learns the private Bookmarks, and a `geo:` Bookmark may be the user's own point.
