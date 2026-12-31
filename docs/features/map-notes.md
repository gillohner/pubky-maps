# Report a map problem

**Report a map problem** at the end of a place page (also of a dropped pin) opens a note to
OpenStreetMap's mappers. Notes are public and anonymous by default; if you sign in under
Settings → **Accounts** → [OpenStreetMap](osm-account.md), notes go under your OpenStreetMap
name unless you turn on **Stay anonymous** on the note page. A note that cannot be sent yet waits
on the phone.

## What you can do

- Write what is wrong and send it. The app adds the place for you.
- Without a connection, let the note wait; it is sent once the phone is online.
- See and manage waiting notes in Settings → **Notes waiting**.

## What a note contains

1. What you write.
2. The place's name and OpenStreetMap link, when it has them. A point of its own, such as a dropped
   pin, goes without your label.
3. `#PubkyMaps`.

The note is placed at the place's own point. A page whose point is only a map view or a search
centre has no button.

- A note is up to OpenStreetMap's 2000 characters. The page counts down what is left only from 200
  left on, and past the limit says how many are too long.
- The page names the note's point once: in its text under a place's name, or in its top bar for a
  point of its own (a dropped pin, typed coordinates).
- At large fonts or narrow widths, the note field reserves extra top clearance so its wrapped
  floating label stays clear of the explanation and (when signed in) the anonymous switch above it.
- When a word of the **Stay anonymous** row would not fit beside its switch (200 % font on a split
  screen), the switch moves under the text at the end, so no word is broken.

## Sending

Notes go through the OpenStreetMap API list (`api.openstreetmap.org` by default). Anonymous notes
try each server in the list in order. Notes sent under your OpenStreetMap account go only to the
server you signed in on (never to another server on the list); if that server rejects your token
(`401 Unauthorized`), the stored sign-in is cleared and the page offers signing in again or
tapping **Send** again without an account.

| What happens | Result |
| --- | --- |
| A server cannot be reached, fails, or answers not as the API does (also a success that is not the new note, such as a web page answering every address) | The next server takes over (anonymous notes) |
| The API refuses the note | The refusal is shown with its reason |
| The OpenStreetMap sign-in token is no longer accepted (`401`) | Stored sign-in is cleared; sign in again in Settings or send without an account |
| A request gets no answer in time | Not sent elsewhere; the page says the note may be on the map already |

A note not sent at once keeps its text on the page, to send again.

## Waiting notes

A note whose request reached no server at all waits on the phone (`note-outbox.db` in the no-backup
folder), and the page says so. Anonymous waiting notes stay when you sign out; waiting notes set to
use your OpenStreetMap account are marked as signed in, bound to that account so a different
account never sends them, shown as such under **Notes waiting**, and deleted only if you confirm
explicit sign-out of that OpenStreetMap account (after its warning; held items from another
OpenStreetMap account stay on this phone and are noted separately) or delete them by hand. If your OpenStreetMap
sign-in ends by itself (`401 Unauthorized`, or another account is signed in), a signed-in waiting
note is not deleted and does not keep the background job running: it stays held under **Notes
waiting** with its reason, opens OpenStreetMap account settings when tapped, and goes out
automatically once the same OpenStreetMap account signs in again. "Reached no
server" means: no connection, no name, refused, or timed out connecting. A server error, an answer
that is not the API's, or a connection broken after sending is "the server had a problem" instead, as
that server may have the note.

A waiting note is sent, oldest first, and only to the OpenStreetMap API servers of your own list,
once the settings were read from the phone:

- when the phone has a network again;
- when the app starts or comes to the front;
- when the matching OpenStreetMap account signs in again (for a held signed-in note);
- by the outbox's background job with the app closed (see
  [Pubky social](pubky-social.md#the-outbox)).

Each try is marked first. So a note whose try was cut off (the app stopped before the answer) is
dropped as one that may be on the map, and is never sent twice. A waiting note that is refused,
fails or gets no answer leaves the phone and a page of this run of the app that is still open says
why; a `401` holds a signed-in waiting note in **Notes waiting** instead of deleting it.

### Notes waiting in Settings

While notes or place corrections wait, Settings has **Notes waiting** (shown as **Notes & edits
waiting** when place edits are queued). It lists each item with its place, its text or summary and
when it was written, with **Try now** when items are waiting to retry. At large fonts (`1.3×` and
above), waiting place titles, notes and edit summaries wrap without line caps so the full text stays
readable, narrow screens (`< 340 dp`) stack the delete button beside the title above full-width body
and status lines, and delete confirmations scroll when the dialog overflows. Any item whose try is not
under way can be deleted (asked first), so it never goes; held signed-in notes (ended sign-in or
wrong account) show why and open OpenStreetMap account settings when tapped, and held place edits
(conflicts, nearby duplicates, unconfirmed new places, refusals, deleted places or ended sign-ins)
show why and open for review when tapped.

### After Android stopped the app

A note page Android brought back after stopping the app:

- still thanks for a sent note;
- says a waiting note waits, also when another run of the app has sent it since;
- for a note that was on its way or got no answer in time, says it may be on the map already.

So none offers the same note again as new.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `osm/NotePage.kt`, `osm/NoteController.kt`: the page and its state.
- `osm/OsmNotes.kt`: the API client and server list.
- `osm/NoteOutbox.kt`, `osm/NotesWaitingScreen.kt`: waiting notes.

## Decisions

[Places](../decisions/places.md#map-notes)
