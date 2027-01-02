# Pubky social

Signed in with [Pubky Ring](https://github.com/pubky/pubky-ring) or
[Pubky Passport](https://passport.pubky.app), you can Bookmark, Tag and Post
about places, add photos, and keep Collections of places. Everything is written to your own
homeserver, except what you choose to keep on the phone only. Writes work offline and are sent
later.

## What you can do

- Open [You](you.md) from your Profile picture or person icon at the end of the search bar to see
  your Profile, Bookmarks, Collections, Posts, Routes and Tags in one place, and open Settings from
  its gear.
- Sign in with Pubky Ring or Pubky Passport from [You](you.md) → Profile (or Settings → Account),
  and sign out.
- See your Profile, connection status and offline availability on the Account page.
- On a place page: Bookmark, Tag, Post (from **Share your experience** or **More**, with photos),
  Add to collection.
- Open the **Bookmarks** screen from the search page: your Bookmarked places and your Collections.
- Share your Bookmarked places or a collection as a GPX file, for another map app, a watch or a GPS
  unit.
- See your Bookmarked places as purple badges on the map.

## Sign-in

The app opens Ring's `pubkyauth://` link in Pubky Ring (`to.pubky.ring`), or shows it as a QR code when Ring is not on this phone or is on another device.
Ring sends you back with `pubkymaps://auth/…`.

**Sign in with Pubky Passport** is under the Ring button, with or without Ring on the phone ("Sign in
with Google, no app needed."). It opens Passport's page in a Custom Tab of the browser:
`<Passport address>/authorize#d=<the link, URL-encoded once>`, the first address of the Pubky
Passport server list. Passport keeps your identity in that browser's storage. You approve there,
then come back to Pubky Maps; the page says "Approve in Pubky Passport" with **Open Pubky
Passport** (opens the page again) and Cancel, and the approval arrives through the sign-in relay
while the app is on the screen, as Ring's does.

- Passport's link has no return links: Passport takes only HTTPS ones, so after approving it shows
  its own "Authorization complete" and you go back to the app yourself.
- When the sign-in moves to another relay, the page says to open Passport again (the link changed).
- When no browser opens the page, the page says so.
- Passport takes only an HTTPS sign-in relay without a port; with another one at the top of the
  sign-in relay list, Passport refuses the request on its page.
- "Sign in again" for [typed posts](typed-posts.md) starts a Pubky Ring sign-in; after a Passport
  sign-in, Cancel on that page and tap Sign in with Pubky Passport.
- Passport approves sign-ins only; it cannot create a Pubky identity on a homeserver through the app
  (that happens in Passport, with Google).

- Sign-in uses the Pkarr relay and sign-in relay server lists, from the next start after a change.
- The app builds its Pubky client (with its Mainline DHT node) the first time something needs it: a
  stored sign-in, the Account page, a link to a place or [typed posts](typed-posts.md). Then it runs
  until the app closes. A phone that never needs it sends nothing to the DHT.
- With [typed posts](typed-posts.md) switched on, the sign-in also asks for their folder
  (`/pub/maps/v1/posts/`); off, it asks for exactly the folders it always did.
- A running sign-in and the session are stored encrypted with an Android Keystore key, never in a
  backup.
- When the Keystore does not answer at start, the app reads the stored sign-in once more a moment
  later, so you stay signed in. When that fails too, the Account page says the stored sign-in could
  not be read and to restart the app; the sign-in stays on the phone for the next start. A sign-in
  left over beside a stored session is deleted without being read, so it never signs you out.
- Sign out deletes the session, a running sign-in and your data on the phone step by step; when one
  step fails the others still run, and the Account page says what is left. What is left (also when
  the app was closed during the sign-out, even before the homeserver answered the revoke) is deleted
  at the next start, and you stay signed out; the page then says that Pubky Ring may still list the
  sign-in. While the phone's storage keeps refusing, a new sign-in does not start; the page says so
  and that restarting the app may help. The network coming back or a prior retry during a sign-out
  or while signed out does not sign you in again.
- A sign-in you cancel just as Ring approves it, or one Ring approved that the phone cannot store,
  is dropped on the phone only, so the next sign-in never takes it over; the page says that Pubky
  Ring may still list it, and you can revoke it there.
- When the homeserver cannot be reached, the app stays signed in, shows the cached data and says so
  in the map's notice ("Can't reach your homeserver"; its **Try again** tries at once). While the app is open it tries again after 15 s, 30 s, 1
  and 2 minutes, then every 5 minutes, and at once when the network comes back or the app comes back
  to the screen. A try that reaches the homeserver but cannot store your data on the phone (full or
  locked storage) counts as failed: the next one follows after the next wait. When no wait runs (the
  try ran with the app off the screen, or leaving the screen stopped the wait), it follows at once
  when the network or the app comes back. At start this
  needs your data cached on the phone; with nothing cached, the app says the stored sign-in could not
  be read and to restart it. A write that cannot be stored meanwhile leaves the next try where it was.

See [Architecture](../architecture.md#the-rust-core) for how the Rust core does the sign-in.

## The Account page

The Account page shows sign-in with Pubky Ring or Pubky Passport and, once signed in, your Profile
picture (or name initial), Profile name (wrapping up to two lines), shortened pubky (`8pin…mfye` without a `pubky` prefix),
homeserver connection status, **Refresh**, and **Sign out** (with a scrollable confirmation dialog on short screens). When waiting with the QR code and **Get Pubky Ring**, wrapped **Google Play**, **App Store**, and **GitHub** buttons keep `8 dp` vertical spacing. Your Bookmarks, Collections, Posts,
Routes and Tags live on the [You](you.md) page.

On a screen wider than 720 dp (a tablet, a phone in landscape) the page is a 720 dp column in the
middle, its bar too: the back arrow sits over the text's start and Refresh ends where the rows do.
The sign-in's QR code sits in the middle of the column. With a navigation bar at the screen's side,
the column and its bar are centred in the room the navigation bar leaves.

While a refresh reads, You and Bookmarks show a progress bar and Account's Refresh button is greyed
out; when your homeserver answered last, Account says "Reading your data from your homeserver…"
instead of "Up to date with your homeserver". You lists only Tags and Bookmarks on places (the
core's `mayBeMapPlace`); Tags and Bookmarks other apps put on their own Pubky objects and web
pages Pinakes answered are not places stay out.

### Reading many Tags

The Tags folder is shared with other apps, and a Tag file names its target only inside. So a refresh:

1. lists up to 10 000 files;
2. reads the ones it does not know from the last refresh, at most 2000 (the next refresh goes on
   with the rest);
3. keeps which ones are Tags on no place.

So a user with many pubky.app Tags gets their place Tags without the same files being read each
time.

## Writing about a place

You must be signed in. A write that needs the homeserver opens the sign-in first and continues
after it.

- The page's action row has **Directions**, **Bookmark**, **Share** and **More** (**Start here**, **Post**, **Add to collection**, **Open in**).
- Tags sit inline right under the action row (`+ Tag` to type one); **Share your experience** at the top of **Posts** (or **Post** under **More**) opens one composer bottom sheet over the place page, and **Add to collection** under **More** (alongside **Bookmark**) opens the collection page.
- Every object is built by the core's spec builders.
- The Collection and typed-post pages show how many characters their fields hold ("16 / 2000"). Past the limit the field turns red and the page's button (**Post**, **Create collection with this place**) turns off. The limits: a Post and a photo's caption 2000 characters, a photo's description 1000, a Collection's title 100 and its description 500. The New collection form shows a Public note, and adding a place to an existing public collection explains once on the phone's first public write that it is public in its Undo snackbar; the composer sheet and typed-post page explain once before the phone's first public write that posts and photos are public, and after that show only the small globe icon beside **Post**.
- A count never splits over two lines: at a large font the note wraps before "16 / 2000", not
  inside it.
- On a screen wider than 640 dp (a tablet, a phone in landscape) a write page is a 640 dp column in
  the middle, its bar too: **Close** starts and **Post** or **Send** ends where the fields do.
  The composer bottom sheet is capped at 640 dp and centred over the map and place panel.

### Tags

Tags go directly on the place page in a row right under the action buttons, on the link you had
(the OpenStreetMap element when picked on the map, or a pasted Google or Apple link as pasted).

- One tap on any Tag chip adds it without a confirmation dialog, and a second tap on your own
  filled chip removes it; each change shows an Undo snackbar (explaining on the phone's first
  public write that tags and posts are public, and after that saying `Tagged “cafe”.`). A long
  press on a Tag chip (or its TalkBack action) shows who used that tag. Waiting tags show a small
  clock on the chip.
- Tapping **+ Tag** turns the last chip into an inline text field in place,
  expanding the phone sheet to full height above the keyboard, with up to 6 suggestion chips under
  it while focused. Suggestions are the place's top Tags, its OpenStreetMap category and cuisine,
  folded to ASCII by the spec's label rules.
- Pressing Done, comma or space adds the tag and keeps the field open and focused; pressing Done on
  an empty field, tapping its close button when empty, or pressing Back closes the field.
- The label is normalised silently: whitespace around it is trimmed, whitespace inside pasted text
  (also a no-break or a Japanese full-width space, since typing a space or comma adds the tag)
  becomes `-` (`ラーメン　屋` is tagged `ラーメン-屋`), and `:` and `,` are dropped. Its 1 to 20
  characters are counted in code points, as the spec counts them.
- The character counter (`16 / 20`) appears under the field only from 16 of 20 characters (red past
  20); an error shows only when non-whitespace typing leaves nothing usable left (`:,`) or goes past
  20 characters.

### Posts, photos and Slept here

Tapping **Share your experience** at the top of **Posts** (or **Post** under **More**) opens one
composer bottom sheet over the place page, so the place stays visible above the scrim. On
motorhome sites, campsites and car parks, **Slept here** opens the same composer sheet in stay
mode to record the night date (`Last night`, `Tonight` or `Earlier`, by the phone's date), noise (`Quiet`, `Moderate`
or `Noisy`), ground (`Level` or `Sloped`), surroundings (`In nature` or `Town or road`), legal signs seen (`Overnight allowed`, `No overnight
signs` or `No signs seen`), half-star rating, photos and optional note as one public stay post. On a
dropped pin, typed coordinates, saved point or GPX waypoint it also asks the spot: `Within about
100 m` (default) or `Exact point` (see [Dropped pins](places.md#dropped-pins));
its stars are in the post's text, so editing or deleting it in **You** changes or removes the whole
stay. Under the night's date the sheet always says "Public: anyone can see this place and date."
(TalkBack reads it on the globe beside **Post**, before **Post**); the first-time note about public
writes is not shown beside it. A post is read as a stay only when its text is exactly what the app
writes (first line `Slept here · YYYY-MM-DD`, whole or half stars from 0.5 to 5, the known words in
their order); any other text, from another app or typed by hand, shows in full as an ordinary post. The keyboard
pushes the composer up: the stars, the text and **Post** stay over it. Swiping the sheet down, tapping the scrim or pressing
Back closes it and keeps your draft (text, star rating, stay choices and attached photos) while that place page
stays open; text, star rating and stay choices (plus an active camera/picker flow) also survive an activity
restart, whereas attached photo previews stay in memory for the current session and need to be
re-attached after an activity restart.

- **Text:** one field, up to 2000 characters, sent without the whitespace around it and counted in
  code points as the spec counts it (most emoji are one character); whitespace alone cannot be
  posted. The character counter (`1800 / 2000`) shows only from 200 characters left on (red past
  2000).
- **Stars (experimental):** when [typed posts](typed-posts.md) are on in Settings → Experimental, a
  row of 1 to 5 stars sits at the top (tapping the chosen star clears it). On narrow split phones
  all five touch targets tighten their gaps down to `0 dp` to stay on one unclipped row while the
  rating text (`4.5 stars`) wraps cleanly onto a line below instead of breaking mid-word. If your sign-in does not
  allow typed posts yet, choosing a rating asks you to sign in again and keeps **Post** off until
  you sign in again or clear the rating. With a rating, text up to 1000 characters is posted as a
  `Review` typed post; longer text is sent alongside the rating as a separate `note` post (or as the
  caption on the photo post when photos are attached).
- **Photos:** **Add photos** opens the photo picker (for up to the remaining slots of the spec's 10
  attachments) or lets you choose between **Choose photos** and **Take a photo** when the phone has
  a camera. At 10 photos, **Add photos** disables with a note; any extra photos a picker returns are
  dropped with a message. Each photo is re-encoded on the phone as JPEG (HEIC too), stripping camera
  and phone details and, unless Photo locations is Public, its GPS spot (when a camera photo keeps
  its location, the composer says so). A **Slept here** stay **Within about 100 m** on a point of
  its own sends its photos without their spot whatever Photo locations says, as does any other
  stay on a `geo:` link (Exact point on a point of its own aside) and a photo added later to a stay
  on a `geo:` point while editing it.
- Each attached photo shows as a thumbnail with an **×** button to remove it and a small **Alt**
  pill (with a check mark when filled, scaling with the font size) that opens an optional
  description field (up to 1000 characters, counter from 800 on) for people who cannot see the
  photo, reserving extra top clearance whenever the wrapped floating label grows past Material's
  `8 dp` notch allowance.
- **Post** (with a public globe icon beside it that scales with the font size showing posts are
  public; on narrow phones at large fonts, the place title drops full-width under it instead of
  splitting a word) queues the rating (when set) and **one** `image` post attaching every photo (uploading
  every file before writing the post) or one `note` post when no photo is attached, atomically so a failure leaves nothing queued. While it
  is being saved to the outbox, **Post** stays off and the draft cannot be edited; the draft is
  cleared only once it is in the outbox (if building or saving to the phone fails, the composer
  reopens with the draft kept).

### Bookmarks

**Bookmark** keeps the place privately on the homeserver, or on the phone only, per the setting
(see [Privacy](privacy.md#what-is-stored-online)).

The homeserver's bookmark holds only the link. So the place's name, point and summary are kept on
the phone with the bookmark (by the link as the core spells it), and never sent. The summary says
what and where the place is ("Café · Napfgasse 4, 8001 Zürich"), as its page says once its card and
offline district and town are in.

The map shows each Bookmarked place as a purple bookmark badge that opens it.

### Collections

Collections (`OwnList` in the code) are yours: read from your homeserver (public or private) or
kept on the phone.

- 100 items each.
- A title (1 to 100 characters) and, as on pubky.app, an optional description: up to 500
  characters, in the collection post's `description`. The Bookmarks screen shows it under the name.
  At large fonts or on narrow screens, the `Title` and `Description (optional)` fields keep extra
  vertical clearance above their floating labels so a wrapped label stays clear of the character
  counter above it.
- Both are sent without the whitespace around them, and counted as the spec counts them: an emoji is
  one character. A title of only whitespace cannot be created; a description of only whitespace is
  none.
- A collection shows only its places. Other Pubky apps' objects in it (pubky.app Posts and Profiles:
  the folder is shared) are counted under its places ("3 other links not shown") and kept when the
  app edits it.
- A collection that holds only such objects is left out.
- So are web pages in it that are no map link and that Pinakes answers it does not know or knows as
  no place (see [Web pages: place or not](#web-pages-place-or-not)). Each list read sends up to 100
  such pages not answered yet. A page with no answer stays. A collection you just took its last
  place out of, or has a change waiting, stays until the next read or a restart of the app. The
  answers are kept as for Bookmarks, so after a start such a page shows until its answer comes.

#### Add to collection

**Add to collection** lists your collections to tick, under a **New collection** row that opens the
form for a new one: title, description and where it goes.

- **Cancel** or back closes the form and puts the focus back on that row. The row is shown as
  focused only after a key, not after a tap.
- With no collections, the form is open from the start. The reading bar takes the "no collections"
  line's place, so the form does not move.
- Starting on the form (tapping into a field, typing, picking where it goes) opens it. It then stays
  until Cancel, back or Create, also when the read finds collections.
- When **New collection** fits beside **Cancel** on one line they share that line; on narrower or
  large-font screens **New collection** takes the full width and **Cancel** sits underneath at the
  end.
- A full collection cannot be ticked, only unticked when it holds the place. When it does not hold
  the place, its row says what fills it: "Full: 100 of 100 places", or "Full: 1 place and 99 other
  links" when other apps' objects share it.

## The Bookmarks screen

The **Bookmarks** screen opens from the search page (or from **You**).

- It has one **Bookmarked places** row (how many, how many not sent yet; wrapping up to two lines
  when narrow or at large font) above the collections, as pubky.app's collections page has its
  Bookmarks card first. So a long run of Bookmarks never pushes the collections away.
- **New collection** under **Your collections** creates a collection directly (Title, optional
  Description, and `On this phone`, or `Private` / `Public` when signed in, with its plain
  sentence).
- The row opens the Bookmarked places as their own page. It and each collection end in a chevron
  (moving under the text at the end on narrow 200 % font screens when a word of the name,
  description or count line does not fit beside the icon or cover thumbnail and chevron);
  without Bookmarks the row only says how to make one (`None yet. Tap Bookmark on a place's page.`
  when signed in or set to **Phone only**, or `None yet. Sign in to bookmark, or choose Phone only in Settings.`
  when signed out with Bookmarks kept on your homeserver), without a chevron or a tap.
- When **Your collections** is empty without an inline **New collection** control (or when you open
  an empty collection or an emptied **Bookmarked places** page while signed out with that data
  type kept on your homeserver), the hint explains signing in or choosing **Phone only** in
  **Settings → What is stored online** instead of telling you to tap **Bookmark** or **Add to collection**.
- On the **Bookmarked places** page (when there is at least one bookmark):
  - **Filter bookmarks** narrows the list by name, kind, address or link (accent- and case-folded),
    wrapping its placeholder across lines on narrow 200 % font screens with the cursor aligned to
    line 1 and the `Cancel` clear icon shown while text is entered.
  - **Sort** orders rows by **Newest** (waiting writes and bookmarks saved or synced on this phone
    first, preserving order where no save time is known), **Nearest** (from your position or last
    map centre, showing each row's distance in your chosen unit; disabled while no location is
    known), or **Name**.
  - When bookmarks hold two or more kinds (such as **Café** and **Park**), kind chips filter the
    list by category; **Clear filters** resets both filters when nothing matches. While more chips lie
    past a side of the Sort and kind row, the chips fade out over the last 32 dp towards that side;
    a chip that keyboard focus moves to scrolls in clear of the fade.
  - When at least one shown bookmark has a known point on this phone (and outside multi-select),
    **Show on map** frames the filtered and sorted bookmarks on the map with purple bookmark badges
    and opens a sheet (side panel on a wide screen) listing them in the same order; tapping a pin
    or row opens that place's page and closing it returns to the bookmarks on the map, while
    generic bookmark badges stay hidden until the sheet closes.
  - **Select** in the top bar, a long press on a row, or the TalkBack **Select** action starts
    multi-select (with **Select all** / **Clear** in the bar and Back leaving selection mode). From
    the bottom bar, **Add to collection** shows how much room each collection has left, switches off
    full ones or ones that cannot fit the selected places (and disables **New collection** above
    100 places), adds all in one version (with **Undo**), or creates a new one holding all selected
    places (keeping the selection and typed details if refused), and **Remove** removes the selected
    bookmarks with **Undo** restoring their names, points, summaries and save times (leaving
    phone-only bookmarks untouched when queueing the homeserver removals fails, and keeping
    **Undo** for already-removed bookmarks if a homeserver removal is refused or the sign-in has
    ended).
- A page says once where its rows are kept, at its top: a badge and a sentence ("Kept on your
  homeserver, not public."), when more than half of its rows are kept there. Only a row kept
  elsewhere carries its own badge, and only a row not sent yet its clock and "Not sent yet"
  (`pageKept` in `write/SavedScreen.kt`). The clock stands before the first word, on the first
  line; at a large font the words wrap under it on the row's whole width (`FactsText` in
  `write/WriteComponents.kt`, on Bookmarks, a collection's page, You, Routes, a tag's places and
  Posts). A row's facts and a place's line under its name ("Café · Napfgasse 4") keep the dot
  with the fact before it, so a wrapped line never starts with "·" ("0 places ·" / "not sent yet",
  `factsLine` and `keepFactSeparators` in `ui/FactsLine.kt`), also on a collection's map, a tag's
  places, a post's kind line and rating text on You and Posts ("Condition · Toilet: ok",
  "Rating · ★ 4.5 · Quiet") and Add to collection, whose
  collection not sent yet has the same clock and facts as on Bookmarks. Where no place holds most rows (one public collection and
  one on the phone), each row keeps its badge. A collection's own page shows its badge, its count
  and the plain sentence explaining where it is kept (`Public`, `Private` or `On this phone`) under
  its description.
- A collection opens as its own page with its cover photo (when set), all of its description and
  its places (showing any curator note under each place). When at least one place has a known point
  on this phone, **Show on map** opens the collection on the map with numbered purple pins (`1`,
  `2`, ...) in collection order and a sheet (side panel on a wide screen) listing its places;
  tapping a pin or row opens that place's page, and closing it returns to the collection on the
  map. Places without a cached point show unnumbered as "No location on this phone" and stay
  tappable to open and load their location. When the collection holds at least one place, **Share**
  beside **Show on map** shares the collection's name, optional description and up to 50 places in
  order with their `https` links (plus `"and N more"` when more remain; nothing is sent to a
  server) through Android's share sheet. Each place row has a remove
  button (**×**) that removes the place from the collection with **Undo** in a snackbar. **Edit
  collection** in the top bar opens the editor for this phone's collections and (when signed in)
  your homeserver collections: change the title (`1–100` characters) and optional description
  (`0–500` characters), add, change or remove a cover photo (metadata stripped; stored on the phone
  for phone-only collections, under `/priv/pubky.maps/covers/` for private collections, and under
  `/pub/social/v1/files/` for public collections, cached locally in `collection-covers/`), drag a
  handle (or use **Move up** / **Move down** for TalkBack) to reorder places, and tap any place to
  add, edit or clear a note (`1–1000` characters, with extra top clearance at large fonts or narrow
  widths so the label stays clear below the bar). Closing with unsaved changes asks to discard
  first (scrolling on short screens); **Save** writes one revision (at most one new post version on your homeserver, keeping
  places added on another device and other Pubky apps' objects). Once a complete scan confirms no
  other own collection or waiting write uses an old private cover photo under
  `/priv/pubky.maps/covers/`, a replaced, removed or deleted private collection's cover file is
  deleted from the homeserver (keeping it until the next complete scan when not yet known; a failed
  delete never undoes the edit). Public cover files under `/pub/social/v1/files/` are never deleted
  from the homeserver because `/pub/pubky.maps/` is not in the requested sign-in scopes and
  another post or Pubky app may share the same content-addressed file.
  **Delete collection** in the top bar asks for confirmation first (scrolling on short screens and noting any other Pubky apps'
  objects in it) before deleting the collection from this phone or your homeserver; bookmarked
  places stay bookmarked. Back returns to Bookmarks (or **You** when opened from **You**).
- The screen shows each place's summary under its name, also for the places in collections. Two
  same-named places with the same summary (or none) are told apart by their points.
- A place's or collection's name takes up to two lines and a summary up to three before they end in
  "…", so at the largest font a place without a name keeps its number ("OpenStreetMap relation
  1682248") and a summary its street.
- On a screen wider than 720 dp (a tablet, a phone in landscape) each page is a 720 dp column in
  the middle, its bar too: the back arrow sits over the rows' icons, the title over their names, and
  the share-file button ends where the rows do. With a navigation bar at the screen's side, the
  column and its bar are centred in the room the navigation bar leaves.

### Share as a GPX file

The share-file button at the top of the Bookmarked places page (TalkBack: "Share bookmarks as GPX
file") and of a collection's page ("Share collection as GPX file") hands its places to another app
through Android's share sheet: OsmAnd, CoMaps, a watch's app, a message, a file.

- The file is `Bookmarked places.gpx`: one GPX 1.1 waypoint per place, in the page's order, with the
  place's name (its link in words when it has none), its summary as the description and its web
  link, and OpenStreetMap's copyright in the file's metadata.
- A collection's file is named after it (`Coffee in Zürich.gpx`) and has its description in the
  file's metadata. Its places are named as the collection's page names them.
- A place kept both on the phone and on the homeserver is one waypoint, as is a place a collection
  holds twice.
- A place whose point this phone does not know (Bookmarked on another device and not yet read here)
  is left out, and a message says how many until you dismiss it: "2 Bookmarked places are not in
  the file: this phone does not know where they are." For a collection: "1 place in this collection
  is not in the file: this phone does not know where it is."
- This phone knows a place's point from its page: when you Bookmark it or add it to a collection, or
  when you open it later. For a homeserver Bookmark or collection item it knows no point for (added on
  another device, or before collection items kept points), the app takes the point from the place's
  Pinakes card (see [Naming your places](#naming-your-places)), also when it already has its name.
- A collection whose name leaves nothing for a file name (only dots) is `Collection.gpx`.
- The file waits in the app's cache for the app you picked and is deleted after a day; a file that
  cannot be written (the phone's storage is full) says so.
- The button shows only when a place has a point, and not on the Bookmarks overview. At the largest
  font the page's title wraps up to three lines beside it.
- The file is made on the phone; no server is asked.

Left out of the Bookmarked places:

- Bookmarks of other Pubky apps' objects in the same folder, such as pubky.app Posts.
- A Bookmarked web page that is no map link, when Pinakes answers that it does not know the page or
  knows it as something other than a place, such as an article. When no Pinakes server answers, or
  not within 10 seconds, it stays. It shows until the first answer comes, after the homeserver's
  data. A page answered no place before stays hidden, also after the app restarts, until a Pinakes
  server says it is a place.

### A collection that goes away

- A collection gone while its page is open (removed on another device, also the last one, or by a
  sign-out) leaves its page and does not open again by itself.
- An account's collection also leaves its page after a sign-out and sign-in again under the Account
  page, also when the account's read brought it back before you went back, unless Android stopped
  the app meanwhile. A collection on this phone stays open.
- When Android restored the screen, its page waits for the account's collections.

## Web pages: place or not

To tell which Bookmarked or Tagged web pages are places, each refresh sends the addresses of up to
100 Bookmarked or Tagged web pages to your Pinakes servers. This includes pages other apps
Bookmarked or Tagged, such as a reading list.

- One request per page, the next server when one fails.
- At most 3 at a time for the refresh and the collection reads together. A page both Bookmarked and
  in a collection is asked once when both check it at the same time.
- Pages with an answer still kept on the phone are not sent again, so later refreshes reach the
  pages after the first 100. A place answer is kept for as long as the app runs, a no-place answer
  for an hour.
- The no-place answers are stored with the account's data for 30 days and deleted at sign-out.
- When you change the Pinakes server list, every page is asked again 2 s after the last edit: the
  collections' pages at once, the Bookmarked or Tagged ones by an account refresh. A page answered no
  place stays hidden while it is asked. When a refresh is already running then, one more follows it,
  so a page the new list knows as a place comes back. While your homeserver is unreachable, the next
  retry asks the Bookmarked or Tagged pages; the change does not move that retry later.

## Naming your places

A `geo:` link names its own point. A Bookmarked, Tagged or posted place that the phone knows no
name, point or summary for (made on another device, before the last sign-out, or before summaries
were kept) takes those its page shows when you open it. From then on it has its name on the
Bookmarks and [You](you.md) pages and, when Bookmarked, its badge on the map.

Until then, online, the app asks your Pinakes servers for the card of each homeserver Bookmark, Tag,
collection item and place post it knows no name for, and of each homeserver Bookmark and collection
item it knows no point for. So a Bookmark made on another device reads "Zürich", not "OpenStreetMap
relation 1682248", has its badge on the map, and is in the GPX files.

- Not asked: a `geo:` point, or anything kept on the phone only.
- Once per start, 50 at a time. The places that are no web page go in one request (Pinakes'
  lookup); a card names each link that is its own or one of the spellings people used for it.
- Read on their own, at most 3 requests at once: web pages, and what the lookup did not name (a link
  Pinakes does not know, a link under another spelling, a link with no scheme or over 2048 bytes,
  which would make it refuse the whole lookup). When no server answers the lookup, each place is
  read on its own, and the lookup counts as the first read with no answer.
- A web page is read once for its check (see [Web pages: place or not](#web-pages-place-or-not)) and
  its name: a card a check read in the last hour names it without a new request, and a check and the
  naming asking at the same time share one request. The naming's own read answers the check too, and
  counts toward the checks' 3 at a time.
- The app keeps the card's name, a Bookmark's point for its badge, and a collection item's point for
  the collection's GPX file. A name or point the phone already has stays.
- A place a server answered with no name, or with no point when the app asked for its point, is not
  asked again for a week. That answer is stored with the account's data and deleted at sign-out. It
  is forgotten when you change the Pinakes server list, which asks those places again 2 s after the
  last edit.

When no server answers for a link (Pinakes answers 400 to a link with no scheme or over 2048 bytes):

- It does not stop the places after it and is asked again after them.
- Three reads in a row with no answer, or a round with none answered, stop asking, as Pinakes being
  down. Until a read or the lookup is answered, at most three start, the lookup among them.
- The rest is asked at the next refresh, reconnection, or collections read after the stop. The
  places a collections read brought while the round ran wait for it too.
- The failed ones are asked last, the one that failed longest ago first. So three refused links do
  not keep a place whose read timed out once from being asked again.

A summary kept stays, except one taken while Pinakes could not be reached and no card or address was
known (the offline district and town only). The summary of a page Pinakes answered replaces it.

## The outbox

A write shows at once and goes into an outbox on the phone, sent in order.

- A write without a connection waits and is retried. It goes out as soon as the phone is online
  again: the homeserver is tried again then, not only on a timer.
- This works with the app closed too. While writes wait, a JobScheduler job (`OutboxJobService`,
  expedited from Android 12 on, kept over a restart of the phone) has Android start the app when the
  phone has a network. It tries for one minute per run, and again after a backoff while the
  homeserver cannot be reached. Through a short guard job, it also runs again when the app's process
  dies during a run.
- A write the homeserver refuses is taken back with a message.
- When the phone cannot read the account's data on it at sign-in (the outbox, collections, posts,
  names), a message says so ("Pubky Maps could not read your changes on this phone ... It tries
  again soon; until then nothing is sent"). The app reads it again after 15 s, then 30 s, 1, 2 and
  every 5 minutes, and at once when it comes back to the front, the phone is online again or the
  homeserver can be reached again; within 5 s of a failed read it waits for the next retry instead,
  so the start and the app coming to the front, or the phone coming online and the homeserver
  answering, read it once. Until it is read, no Pubky write is sent, not even one made
  meanwhile, so older writes still go out first; a write of the account signed in before never goes
  out under the pubky signed in now, and signing in again is held back so an unread outbox is not
  deleted.

The same job sends waiting [map notes](map-notes.md#waiting-notes).

## Where the data is kept

- Your own data (Profile name, Tags, Bookmarks, collections, and public place posts, photos and per-photo
  alt text) and the outbox of writes are cached in SQLite (SQLDelight, `account-cache.db`) and
  deleted at sign-out. Editing a place post writes a new version in its post folder on top of the
  newest version on the homeserver (last edit wins for text and kept or removed photos while
  keeping `parent`, `embed`, `lock`, unknown fields, kept attachment metadata, and photos added
  concurrently by another app since the last scan); deleting a post removes every version in its
  `/pub/social/v1/posts/<id>/` folder without deleting shared files under `/pub/social/v1/files/`
  (the delete dialog notes this when deleting a photo post).
- What is kept on the phone only has its own database (`phone-data.db`), which sign-out keeps.

See [Architecture](../architecture.md#data-on-the-phone).

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/` unless they start with `androidApp/`.

- `account/AccountController.kt`, `account/AccountLoader.kt`, `account/AccountScreen.kt`: sign-in,
  refresh and the Account page.
- `account/PubkyPassport.kt`: Passport's page address for a sign-in link and the browser tab that
  opens it (`PubkyPassport.android.kt`: a Custom Tab).
- `account/WebPagePlaces.kt`, `account/AccountPlaces.kt`: web-page checks and naming places.
- `write/WriteController.kt`, `write/PubkyWrites.kt`: writes and the outbox.
- `write/PlaceComposer.kt`, `write/ListPage.kt`, `write/NewCollectionPage.kt`,
  `write/EditCollectionPage.kt`: the place composer bottom sheet, the Add to collection page, and the
  New and Edit collection pages (`write/TagLabels.kt`: inline tag normalisation, feedback and
  suggestions).
- `write/SavedScreen.kt`: the Bookmarks screen; `write/PlacesGpx.kt`: the Bookmarked places or a
  collection as a GPX file (`tracks/GpxWriter.kt`).
- `androidApp/src/main/kotlin/to/pubky/maps/android/OutboxJob.kt`: the background job.

## Decisions

[Pubky and sign-in](../decisions/pubky-and-sign-in.md)
