# OpenStreetMap account

You can optionally sign in with an OpenStreetMap account to send map notes under your
OpenStreetMap name. Everything else in Pubky Maps works without an OpenStreetMap account.

## What you can do

- Open Settings → **Accounts** → **OpenStreetMap**.
- Tap **Sign in with OpenStreetMap** to approve access in a browser Custom Tab (OAuth 2 with PKCE
  `S256`, scopes `read_prefs`, `write_api` and `write_notes`, returning to `pubkymaps://osm`).
- See your OpenStreetMap display name and refresh it, or tap **Sign out** to revoke the token on
  the server (`/oauth2/revoke`) and remove it from the phone.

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
- `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/kotlin/to/pubky/maps/android/links/AndroidLinks.kt`: `pubkymaps://osm` callback handling.

## Decisions

[Places](../decisions/places.md#map-notes)
