# You

**You** puts everything that belongs to you on this phone and on your homeserver in one place,
and holds **Settings** on its top bar's gear. It opens in one tap from the map's search bar.

## Opening You

At the end of the map's search bar (or top-end when search is unavailable):

- **Signed out:** a person icon (`AccountCircle`).
- **Signed in:** your circular Profile picture (fetched from your homeserver's profile or shown
  as your Profile name's first letter on `primaryContainer`, falling back to `AccountCircle`).
- **Update badge:** when an app update waits to be installed, a 10 dp error dot ringed in the
  surface colour marks both the map's **You** button (`You, update ready` for TalkBack) and **You**'s
  **Settings** gear (`Settings, update ready`).

## What You shows

All sections are drawn from this phone's local copy first (`PhoneData`, cached `AccountCache`,
and pending or confirmed writes in the outbox), so **You** opens without waiting for the network
and works offline. Opening **You** refreshes your signed-in account and collections from your
homeserver in the background.

Sections appear in this order:

1. **Profile:** when signed in, your avatar, Profile name (or `No profile name`), shortened pubky
   (`8pin…5ewo`), and your homeserver connection status or pending write count; tapping opens
   [Account](pubky-social.md#the-account-page) for Refresh and Sign out. When signed out, a person
   icon, **Sign in**, and one line on what signing in adds (`Keep bookmarks, collections, posts and
   tags on your homeserver across devices.`). At large fonts on narrow split screens, Profile and
   collection rows move their chevron underneath when a word or shortened pubky would otherwise
   break beside it.
2. **Bookmarks (`N`):** newest preview items (up to 3), each opening its place on the map. Two
   places with the same name show their summary or coordinates so you can tell them apart. When
   signed in, items kept only on this phone carry the **On this phone** badge, and unsent writes
   show **Not sent yet**. When there is at least one bookmark, **All bookmarks** (or
   **See all `N` bookmarks** past 3) opens the full list directly (Back returns to **You**). When
   empty, a signed-in account prompts `Places you bookmark show here. Tap Bookmark on a place's page.`,
   while a signed-out phone shows `Places you bookmark on this phone show here. Tap Bookmark on a place's page.`
   only if Bookmarks are stored as **Phone only** and otherwise points to your homeserver and
   **Settings → What is stored online**.
3. **Collections (`N`):** newest collections (up to 3) with their cover thumbnail (when set), badge
   (`On this phone`, `Private`, `Public`) and place count; **New collection** right under the
   heading creates an empty collection on your phone or homeserver (Title, optional Description, and
   where it is kept with a plain sentence); tapping a collection opens its page directly (Back
   returns to **You**). Past 3 collections, **See all `N` collections** opens the collections
   overview.
4. **Posts (`N`):** your public posts, photos and place ratings read from `/pub/social/v1/posts/`
   on your homeserver in one scan (newest first, up to 2000 unskipped posts per scan with older
   cached collections, posts and ratings kept until a full scan completes, cached on the phone in
   `account-cache.db` with per-photo alt text so they show offline and at start, and merged by
   post address with waiting and just-sent writes; when Settings → Experimental → **Typed posts**
   is on, your own payments, conditions, hazards, facts and finds from the homeserver index
   `typed-posts.json` and this session also appear, each sent one with **Delete** unless your
   sign-in is known not to allow typed posts, which a line above the posts (here and on **Posts**)
   then says, as the place page does: "Your sign-in does not allow typed posts: sign in again in Settings → Experimental to
   delete them."); place ratings stay listed even when typed posts are
   switched off, each with **Delete** to remove every version after confirmation. Sent public place
   posts and photo posts carry **Post options** (`⋮`) with **Edit** (opening **Edit
   post**, with **Save** and a font-scaled public globe icon in the top bar, to revise text or
   captions, edit/add/remove photos and their alt text—with a font-scaled check mark on each filled
   **Alt** pill and extra top clearance under the place heading and thumbnails when floating field
   labels grow at large fonts—up to the homeserver limit while keeping the last photo of an image post, and ask
   before discarding unsaved changes (scrolling on short screens); when saving photos fails on the phone, the editor stays open
   with your draft and shows why). When another app edited the same post since your last scan, your saved text or
   caption and kept or removed photos win for those fields, while `parent`, `embed`, `lock`, unknown
   fields, kept attachment metadata, and photos added concurrently by the other app are preserved
   from the newest version on the homeserver. **Delete** asks `"Delete this post?"` (or `"Delete this rating?"`, scrolling on short screens and noting for
   photo posts that attached photos stay public in your files) before removing
   every version under `/pub/social/v1/posts/<id>/` while leaving shared `/pub/social/v1/files/`
   media intact. Both edits and deletes queue through the outbox when offline, update **You**,
   **Posts** and the place page right away with `Not sent yet` until confirmed, and hide stale
   Nexus copies. When
   signed out it reads **Posts (`0`)**; when signed in, the count appears once the homeserver scan
   runs; each preview row shows the place name, date, text and a photo thumbnail. **All posts**
   (or **See all `N` posts** past 3) opens **Posts** (re-scanning on open only when the earlier
   scan is not yet complete), which shows each post in a borderless list with its photo grid,
   opens its place or remote photos on tap, offers **Retry** when waiting offline or busy, and shows
   kind filter chips (**All**, **Posts**, **Ratings**, **Payments**, **Conditions**, **Hazards**, **Facts**,
   **Finds**) whenever two or more kinds are present, fading out over the last 32 dp at a side
   while more chips lie past that side (a chip that keyboard focus moves to scrolls in
   clear of the fade); pending posts wrap their `Not sent yet` status
   full-width above **Retry** when narrow (`NoteWithAction`). A note states that only things about places
   show here (other Pubky posts stay out).
5. **Routes (`N`):** planned routes and opened GPX tracks kept on this phone or privately on your
   homeserver (newest first, up to 3 previews with a small offline map, length, duration and any
   stored climb wrapping up to three lines to match **Routes**, including GPX tracks without timestamps kept privately;
   when Settings → Experimental → **Typed posts (experimental)** is on, badges show **Private**,
   **Not sent yet**, or **On this phone**); tapping opens the route on the map with its saved
   travel mode ready for **Start**. **All routes** (or
   **See all `N` routes** past 3) opens **Routes** to open, rename, share as GPX (asking first,
   checking **Cut first and last 200 m** by default for every route with a trimmable line, and
   keeping OpenStreetMap's copyright on planned routes, and on a track the copyright its own file has) or
   delete with **Undo**. When **Typed posts
   (experimental)** is switched on and your sign-in grants `/priv/maps/v1/posts/`, newly saved
   planned routes and tracks with a line save privately on your homeserver through the outbox and
   cache in `no_backup/private-routes.json`, rebuilding GPX from the `route` post on open, share
   and delete **Undo**; homeserver refreshes skip routes whose newest `editId` is already cached.
   **Undo** of a deleted private route writes its `route` post again while the same pubky is signed
   in, also when Experimental was switched off meanwhile; it never becomes a route on this phone,
   which every account on the phone would see.
   Switching typed posts off hides homeserver routes, clears `private-routes.json` while keeping
   phone-only items, and shows `"Routes on your homeserver are hidden while Experimental is off."`
   on **You** and **Routes** when the account has private routes; if a queued delete completes while
   typed posts are off, a 1-item check of `/priv/maps/v1/posts/` clears that notice once no
   homeserver routes remain. Deleting the last route shown clears the account's private routes only when
   a scan of `/priv/maps/v1/posts/` in the last five minutes, since the cache was read, listed every
   route; when it is older (a route may have been saved from another phone since), failed, met a
   route this version cannot read or stopped at its 500-route limit, the phone scans again
   (when it is next online, if the connection just dropped), lists what is left and keeps the
   notice while any route remains. If that scan fails, or Experimental is turned off before it
   ends, the 1-item check runs once Experimental is off and the phone is online; the phone keeps
   that check due across a restart while it still waits on the connection, so it also runs after
   the next start, once the phone is online (with Experimental on, the scan decides instead). A
   failed scan or 1-item check repeats automatically only after a network error (when coming back
   online or returning to the app); after a homeserver refusal it is asked again when you open Routes
   or You while online (opened offline, nothing is asked, and coming back online does not ask
   either), delete another route, switch Experimental on and off again or start the app again, not on
   every account update, and a refused 1-item check stays due, so the notice still goes once the
   homeserver answers.
6. **Tags (`N`):** your tags as a wrapping cloud, ordered by how many places carry each tag (with
   pending tags highlighted with a clock and higher-count tags emphasised); up to 12 tags show
   before **Show all `N` tags** expands inline. Tapping a tag opens a page of every place carrying
   it (with summaries, coordinates when two places share a name, and `Not sent yet` for pending
   tags), where tapping a place opens it on the map. While signing out, place rows are disabled and
   any open tag page closes.

While signed out, only phone-only Bookmarks, Collections and phone-saved Routes are shown;
when Bookmarks (or read-only Collections without an inline create control) are set to your
homeserver, empty sections explain that they are kept on your homeserver and how to choose
**Phone only** in **Settings → What is stored online** instead of telling you to tap
**Bookmark** or add a place to a collection while signed out.
**Posts (`0`)** and **Tags (`0`)** note that they are kept on your homeserver without repeating
sign-in prompts. Section **See all** / **All** rows and post dates wrap cleanly at large fonts
(keeping relative ages such as `"5 min ago"`, `"3 h ago"` and `"2 days ago"` with their unit),
and **Routes** page rows expand beyond 2 title lines and 3 fact lines at large fonts (`1.3×+`, placing
the mini-map and menu above full-width text on narrow screens under 340 dp) so full route names,
climb totals and waypoint counts stay visible without truncation or mid-word breaks.

On screens wider than 720 dp (tablets and phones in landscape), **You** uses the same centred
720 dp column as Settings, Account and Bookmarks (`ui/PageBar.kt`).

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/you/`: `YouScreen.kt`, `YouRoute.kt`, `MyPostsScreen.kt`,
  `EditPostPage.kt`, `TagPlacesPage.kt`
- `shared/src/commonMain/kotlin/to/pubky/maps/routes/`: `SavedRoutes.kt`, `SavedRoutesStore.kt`,
  `SavedRoutesController.kt`, `PrivateRoutes.kt`, `Polyline5.kt`, `RouteMiniMap.kt`,
  `SavedRoutesScreen.kt`;
  `shared/src/androidMain/kotlin/to/pubky/maps/routes/AndroidSavedRoutes.kt`
- `shared/src/commonMain/kotlin/to/pubky/maps/account/`: `AccountAvatar.kt` (`ProfileAvatar`,
  `AvatarStore`), `AccountLoader.kt`, `AndroidAvatarStore.kt`
- `shared/src/commonMain/kotlin/to/pubky/maps/map/`: `MapScreen.kt` (`YouInBar`, `YouMapButton`)
