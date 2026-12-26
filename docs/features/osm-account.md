# OpenStreetMap account

You can optionally sign in with an OpenStreetMap account to send map notes under your
OpenStreetMap name and to correct OpenStreetMap place details. Everything else in Pubky Maps works
without an OpenStreetMap account.

## What you can do

- Open Settings → **Accounts** → **OpenStreetMap**.
- Tap **Sign in with OpenStreetMap** to approve access in a browser Custom Tab (OAuth 2 with PKCE
  `S256`, scopes `read_prefs`, `write_api` and `write_notes`, returning to `pubkymaps://osm`).
- See your OpenStreetMap display name and refresh it, or tap **Sign out** to revoke the token on
  the server (`/oauth2/revoke`) and remove it from the phone.
- On an OpenStreetMap place page, tap **Correct this place** to update opening hours, phone,
  website, wheelchair access, vegan and vegetarian diet options, payment methods, or to mark a
  place closed for good (`disused:<tag>`).

## Correcting a place

- **Read live first:** opening **Correct this place** reads the live object from OpenStreetMap API
  v0.6 (`/api/0.6/<type>/<id>.json`). If the object was deleted (`410`), the page stops and tells
  you.
- **Review before sending:** tapping **Review** shows each changed field's **Before** and **After**
  values, the plain-English changeset summary, and whether **I checked this in person**
  (`source=survey`) is set.
- **Safe updates and conflicts (`409`):** right before writing, the app reads the live OpenStreetMap
  object again, preserves every untouched tag, opens one changeset per nearby batch (within 5 km,
  with `created_by=Pubky Maps <version>`), and writes only your changes against the live version.
  If someone updated a changed tag meanwhile or the server returns `409 Conflict`, both values are
  shown side by side and nothing is overwritten.
- **Offline edits:** if no OpenStreetMap server can be reached, the edit waits in `note-outbox.db`,
  shows under **Notes & edits waiting** in Settings, and flushes through the background outbox job
  once online. Signing out of OpenStreetMap deletes waiting edits.
- **Immediate local view:** as soon as you send or queue an edit, the place page displays the new
  values with **"The map updates later."** (or **"Closed for good"**).
- Moving or deleting objects and drawing lines or areas are not supported, and values from Pinakes,
  Overture, Mangrove or other maps are never copied into OpenStreetMap edits.

## How sign-in works

- Each built-in OpenStreetMap API server carries its own public OAuth 2 client ID in `ServerDefaults`
  (`api.openstreetmap.org`, using `www.openstreetmap.org` for OAuth endpoints; and
  `master.apis.dev.openstreetmap.org` / `api06.dev.openstreetmap.org` when added). Adding another
  OpenStreetMap server accepts an optional OAuth client ID.
- The OAuth `state` and PKCE `code_verifier` are kept encrypted in `SecretStore` while the browser
  tab is open, checked on callback, and cleared only on a matching exchange or cancellation
  (stray or mismatched callbacks are ignored).
- The OAuth access token is kept encrypted in `SecretStore` (outside Android backups) and never
  logged or exposed to the UI state.
- A token is sent only to the exact server URL it was issued for. If the server rejects a request
  with `401 Unauthorized`, the stored token is cleared and the app asks you to sign in again.

## Privacy

- Notes and edits sent under your OpenStreetMap account are public under your OpenStreetMap name
  for good.
- On the [Report a map problem](map-notes.md) page, **Stay anonymous** lets you send any note
  without your OpenStreetMap account even while signed in.
- Your Pubky identity is never sent to OpenStreetMap, and your OpenStreetMap name or token is never
  written to your homeserver.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`:

- `osm/OsmAuth.kt`: PKCE `S256`, authorization URL, callback parser, OAuth token/user/revoke HTTP client.
- `osm/OsmAccountController.kt`: serialized sign-in, restore, refresh, 401 clearing and sign-out queue.
- `osm/OsmAccountScreen.kt`: Settings row and account screen.
- `osm/OsmEdits.kt`, `osm/OsmPlaceForm.kt`, `osm/OsmEditOutbox.kt`, `osm/OsmEditController.kt`, `osm/OsmEditPage.kt`: OpenStreetMap API v0.6 place-correction client, form diffing, changeset batching, outbox queue and edit screen.
- `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/kotlin/to/pubky/maps/android/links/AndroidLinks.kt`: `pubkymaps://osm` callback handling.

## Decisions

[Places](../decisions/places.md#map-notes)
