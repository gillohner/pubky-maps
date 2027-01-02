# OpenStreetMap account

You can optionally sign in with an OpenStreetMap account to send map notes under your
OpenStreetMap name, correct place details and add missing places. Everything else in Pubky Maps
works without an OpenStreetMap account.

## What you can do

- Open Settings → **Accounts** → **OpenStreetMap**.
- Tap **Sign in with OpenStreetMap** to approve access in a browser Custom Tab (OAuth 2 with PKCE
  `S256`, scopes `read_prefs`, `write_api` and `write_notes`, returning to `pubkymaps://osm`).
- See your OpenStreetMap display name and refresh it, or tap **Sign out** to revoke the token on
  the server (`/oauth2/revoke`) and remove it from the phone. When the phone cannot delete it, the
  sign-out still ends and the page says so (and that the revoke failed, when it did).
- A sign-in waiting in the browser survives the app being closed: the next start within an hour of
  starting the sign-in restores it, and the link back from OpenStreetMap still finishes it. Later the
  page starts signed out and you tap **Sign in** again; when the link of that old sign-in comes back
  before you do, the page opens and says the sign-in has expired (or that it was cancelled, when you
  refused it). When the phone's key store does not answer,
  the app reads the stored sign-in once more a moment later; if that fails too, the page says the
  saved sign-in could not be read. It stays on the phone: restart the app to try again.
- On an OpenStreetMap place page, tap **Correct this place** to update opening hours, phone,
  website, the **Services** of a caravan site, camp site or car park, wheelchair access, vegan and
  vegetarian diet options, payment methods (with **Yes** / **No** chips stacking below full-width
  labels when narrow or at large fonts), or to mark a place closed for good (`disused:<tag>`).
  Outlined text fields reserve top clearance when floating labels grow or wrap at large fonts so
  labels stay clear of section headings and earlier hints or errors. The switches (**Closed for
  good**, **I checked this in person**) move under their text when a word would not fit beside
  them.
- On a dropped pin or typed coordinates page, tap **Add a missing place** to check nearby
  OpenStreetMap places and add a new place node (`PUT /api/0.6/node/create`) with its category,
  name and optional details.

## Correcting a place

- **Read live first:** opening **Correct this place** reads the live object from OpenStreetMap API
  v0.6 (`/api/0.6/<type>/<id>.json`). If the object was deleted (`410`), the page stops and tells
  you; **Delete edit** and **Done** go on two rows when they do not fit side by side.
- **Review before sending:** tapping **Review** shows each changed field's **Before** and **After**
  values, the plain-English changeset summary, and whether **I checked this in person**
  (`source=survey`) is set. Tap the top-bar **Back** arrow (or system back) to return to the form.
- **Safe updates and conflicts (`409`):** right before writing, the app reads the live OpenStreetMap
  object again, preserves every untouched tag, opens one changeset per nearby batch (within 5 km,
  with `created_by=Pubky Maps <version>`), and writes only your changes against the live version.
  If someone updated a changed tag meanwhile or the server returns `409 Conflict`, both values are
  shown side by side and nothing is overwritten.
- **Offline edits:** if no OpenStreetMap server can be reached, the edit waits in `note-outbox.db`,
  is bound to the OpenStreetMap server and account that wrote it (matching by user ID or by that
  sign-in's ID until the user ID is known, never matching two unknown accounts, and writing the
  user ID into waiting edits once it is read for that sign-in), shows under **Notes & edits
  waiting** in Settings, and flushes through the background outbox job once online. Server errors,
  rate limits (`429`), timeouts and interrupted runs stay in the outbox and try again safely
  (since the live object is read first); `401 Unauthorized` holds the edit until that same account
  signs in again; conflicts, refusals and deleted places stay listed with the reason and open for
  review when tapped without keeping the background job running. Signing out of an OpenStreetMap
  account deletes waiting edits belonging to that account before sign-out completes (named in the
  sign-out confirmation, which scrolls when the dialog overflows), while held edits from another
  OpenStreetMap account stay on this phone.
- **Offline baseline checks:** edits entered offline without reading live OpenStreetMap tags check
  for any non-empty live value (including `contact:phone` and `contact:website`), use what an
  earlier waiting or sent edit of the same place set as their baseline so consecutive offline fixes
  do not conflict with each other, and require confirmation against the live primary place kind
  when closing a place for good.
- **Immediate local view:** as soon as you send or queue an edit, the place page displays the new
  values with **"The map updates later."** (or **"Closed for good"**, cleared if the place is
  edited again while open). A sent local view leaves once a live OpenStreetMap read shows it was
  reverted or superseded, once a newer card or kept details catch up, or after 7 days.
- Moving or deleting objects and drawing lines or areas are not supported, and values from Pinakes,
  Overture, Mangrove or other maps are never copied into OpenStreetMap edits.

## Adding a missing place

- **Nearby check first:** opening **Add a missing place** on a dropped pin or typed coordinates
  reads `/api/0.6/map?bbox=...` around the pin on the active OpenStreetMap server and lists places
  already on OpenStreetMap nearby.
- **Update instead of duplicating:** tapping **Update instead** on a nearby place switches straight
  to **Correct this place** for that existing OpenStreetMap element (stacking **Update instead**
  below full-width place details when narrow or at large fonts, and keeping each nearby place's
  category dot and distance unit together on wrapped subtitles). If a nearby place looks like
  the same place, you must confirm **This is a different place** before continuing (its switch moves
  under the text when a word would not fit beside it).
- **Place type, name and details:** pick a place type (searchable by name and OpenStreetMap preset
  translations in your phone's and the pin's local languages, wrapping its example placeholder with
  the cursor aligned to line 1 on narrow large-font screens), enter the name (optional for utilities
  such as toilets, ATMs, benches or drinking water), and fill any optional opening hours, phone,
  website, wheelchair, diet, payment and in-person verification fields. Never prefills from private
  pin names, Pinakes, Overture or Mangrove.
- **Services of a site to sleep:** on a **Caravan site**, **Camp site** or **Parking**, both
  **Add a missing place** (when that type is chosen) and **Correct this place** (after **Details**,
  determined from the live OpenStreetMap element when read, else from the place's type on the page
  or waiting edit) have **Services**. Answer each row with **Yes** or **No**, or tap the chosen chip
  again to leave it open (or clear an existing `yes`/`no` tag on **Correct this place**):
  **Motorhomes allowed** (camp site and parking; parking is in [Overnight searches](search.md) only
  when it says yes), **Fee**, **Power hookup**, **Water to fill a tank**, **Dump station** and
  **Toilets**, and on a caravan or camp site also **Showers**, **Dogs allowed** and **Washing
  machine**. These are the tags the Overnight filters read (`motorhome`, `fee`, `power_supply`,
  `water_point`, `sanitary_dump_station`, `toilets`, `shower`, `dog`, `washing_machine`, each `yes`
  or `no`), so once OpenStreetMap has the new or updated site it passes **Free**, **Power** and the
  other filters (and the place page shows your update right away with **"The map updates later."**).
  When correcting an existing place, any other OpenStreetMap tag value (such as a specific fee or
  plug) shows below the row as **`On OpenStreetMap: …`** and stays untouched unless you pick
  **Yes** or **No**. When the row's own tag is unset, a related tag (`laundry` for
  **Washing machine**, `charge` for **Fee**, `sanitary_dump_station:grey_water` or
  `sanitary_dump_station:chemical_toilet` for **Dump station**) shows there too and always stays
  untouched—picking **Yes** or **No** writes only the row's own tag. In **Add a missing place**,
  your answers stay when you change the place type, but only the rows the chosen type asks are sent.
- **From the Overnight view:** on the page of a point picked with **Add a spot**
  ([Search](search.md)), **Add a missing place** lists **Camp site**, **Caravan site** and
  **Parking** first. Choosing **Parking** there answers **Motorhomes allowed** with **Yes**, so the
  car park shows in Overnight searches once OpenStreetMap has it; tap **No** or the chip again to
  change it. Leaving **Parking** for another type takes that answer back unless you changed it.
  After sending, Back goes to the point's page and from there back to the Overnight view.
- **Live check and outbox:** right before creating (`PUT /api/0.6/node/create`), the app checks
  `/api/0.6/map?bbox=...` again. Offline creations wait in `note-outbox.db` (`local_created_osm_place`
  and `waiting_osm_edit`), group into nearby changesets (within 5 km), hold as nearby duplicates if
  a matching place appears online first, and show on the pin's place page at once with
  **"The map updates later."** (and **Correct this place** once OpenStreetMap returns the new node
  ID). If `PUT /api/0.6/node/create` gets no answer, a `5xx`, or a broken connection (or the app
  stops mid-upload), the app never sends a second upload by itself: the next round checks nearby
  places first, settles as sent if a node with the same tags is at that point, or holds the item in
  **Notes & edits waiting** (**"Maybe already on the map. Check before you send again."**) without
  keeping the background job running until you tap **Send again** or delete it. New-place review
  shows only the entered values (no **Before**), and quick place-type picks start with common shops
  and utilities (such as toilets, ATM, drinking water, charging station and bench).

## How sign-in works

- Each built-in OpenStreetMap API server carries its own public OAuth 2 client ID in `ServerDefaults`
  (`api.openstreetmap.org`, using `www.openstreetmap.org` for OAuth endpoints; and
  `master.apis.dev.openstreetmap.org` / `api06.dev.openstreetmap.org` when added). Adding another
  OpenStreetMap server accepts an optional OAuth client ID.
- The OAuth `state` and PKCE `code_verifier` are kept encrypted in `SecretStore` while the browser
  tab is open, checked on callback, and cleared only on a matching exchange or cancellation
  (stray or mismatched callbacks are ignored). When the phone cannot delete them, the restore, the
  callback, the cancel and the sign-out go on all the same. A sign-in that ended (cancelled,
  signed out, refused or failed) is not finished by a link that comes back later in the same
  run; one left on the phone can show again after a restart within an hour of its start, never later.
- The OAuth access token is kept encrypted in `SecretStore` (outside Android backups) and never
  logged or exposed to the UI state.
- A token is sent only to the exact server URL it was issued for. If the server rejects a request
  with `401 Unauthorized`, the stored token is cleared and the app asks you to sign in again; when
  the phone cannot delete it, the page says that too.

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
- `osm/OsmEdits.kt`, `osm/OsmPlaceForm.kt`, `osm/OsmEditOutbox.kt`, `osm/OsmEditController.kt`, `osm/OsmEditPage.kt`, `osm/OsmAddPlacePage.kt`: OpenStreetMap API v0.6 place-correction and node-creation client, nearby duplicate check, form diffing, changeset batching, outbox queue and edit/add screens.
- `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/kotlin/to/pubky/maps/android/links/AndroidLinks.kt`: `pubkymaps://osm` callback handling.

## Decisions

[Places](../decisions/places.md#map-notes)
