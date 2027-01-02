# Typed posts (experimental)

Typed posts are small facts about a place that others can use: whether Bitcoin worked or was refused,
that a water tap is dry or a trail is muddy, a road or cycleway hazard, a half-star rating, place
facts, or a species found.
`payment`, `condition`, `hazard`, `facts` and `found` are stored as `maps` posts under `/pub/maps/v1/posts/`;
`route` posts (saved planned routes and opened GPX tracks) are stored privately under
`/priv/maps/v1/posts/`; ratings are stored as social `rating` posts under `/pub/social/v1/posts/`.
This is an experiment: the format may change.

## What you can do

- Switch typed posts on in Settings → **Experimental** → **Typed posts (experimental)**. It is off
  until you switch it on.
- See what typed posts say about a place on its page, in its **Typed posts** section: current
  conditions, active hazards, "Paid with Bitcoin here", the rating, place facts and species found.
  They come from you and the people you follow, and from the Experimental Nexus.
- See current conditions as dots on the map (green for OK, red for closed, dirty, broken, dry,
  blocked, muddy, icy or snow) and active hazards as amber dots.
- Signed in, add a typed post on a place's page: **Add** in its **Typed posts** section (all six
  kinds), tap **Report hazard** (the warning button on top of the map buttons) while driving to
  report a **Hazard** (with a confirmation before every post), or tap stars directly at the top of the place composer sheet
  (**Post** / **Add photo**) for a **Rating**, and delete your own.
- Keep planned routes and opened GPX tracks with a line privately under **You → Routes** on your
  homeserver (`/priv/maps/v1/posts/`): saved offline through the outbox, simplified to stay within
  the 200,000-character post limit, renamed on your homeserver, deleted with **Undo**, and
  reconstructed back to GPX when opened on the map or shared (with an optional 200 m trim at both
  ends).
- Pick one of six public place kinds and fill in a few fields:

| Kind | What it says | Fields |
| --- | --- | --- |
| Paid here | Whether Bitcoin worked or was refused here | Worked or Refused, methods (`Lightning`, `Lightning contactless`, `On-chain`), optional note |
| Condition | The state of a water tap, toilet, trail, bench, shelter or place feature | Subject (prefilled from the place's own OpenStreetMap tags), state (`OK`, `Closed`, `Dirty`, `Broken`, `Dry`, `Blocked`, `Muddy`, `Icy`, `Snow`), optional note |
| Hazard | Something on a road or cycleway people should know now | Type (`Accident`, `Road closed`, `Roadworks`, `Obstacle`, `Traffic jam`, `Ice`, `Flooding`, `Poor visibility`, `Police`, `Speed camera`, `Other`), optional heading (`0–359°`), optional note (required for `Other`) |
| Rating | A star rating | 0.5 to 5 stars in half-star steps (tap a star again for a half star), optional text |
| Facts | Plain-language facts checked about the place | Tailored yes/no/choice questions by place type (raw OpenStreetMap tags stay hidden), optional place link (`website`, `website:menu`, `website:booking`, `contact:instagram`, `contact:facebook`, `contact:tripadvisor`), optional note |
| Found | A species you found | Built-in species picker (with Wikidata link) or free name offline, optional Wikidata URL, count, date (`YYYY-MM-DD`), note, where |

With the switch off, typed-post creation, other people's typed posts, `maps` typed posts and
private `route` posts stay hidden everywhere (the phone's cached `private-routes.json` is cleared
while phone-only routes remain), nothing under `/pub/maps/v1/posts/`, `/priv/maps/v1/posts/` or
from followed users is read, and the sign-in asks for the same permissions as before. Your own
social **Rating** posts under `/pub/social/v1/posts/` stay listed and deletable on **You** across
restarts even with the switch off.

## The switch and the sign-in

`maps` typed posts (`payment`, `condition`, `hazard`, `facts`, `found`) are kept in `/pub/maps/v1/posts/` and
private `route` posts in `/priv/maps/v1/posts/` on your homeserver; social `rating` posts live
under `/pub/social/v1/posts/`. With the switch on, the sign-in also asks Pubky Ring for
`/pub/maps/v1/posts/` and `/priv/maps/v1/posts/`.

- Signed in before you switched them on, your sign-in already allows writing social `rating` posts,
  while `/pub/maps/v1/posts/` and `/priv/maps/v1/posts/` are not allowed yet (new routes stay on
  this phone until you sign in again). Switching on then asks "Sign in again?" (or "Sign in again later" while changes wait, both scrolling on short screens), and Experimental
  shows a **Sign in again** row until you do. Signing in again signs you out and starts a new
  sign-in at once.
- While changes wait on the phone to be sent, the app does not sign you out for this: it says to
  sign in again once they are sent, as a sign-out drops them.
- When the old sign-in cannot be revoked (no connection), the phone could not delete all of it,
  or the new sign-in cannot start, you stay signed out and the Account page opens with the reason.
- On the typed post page, **Post** stays off for `Paid here`, `Condition`, `Hazard`, `Facts` and `Found` while
  the app knows your sign-in does not allow `/pub/maps/v1/posts/`; **Rating** stays available.
  Before the app reached your homeserver in this run (offline at start), a typed post waits in the
  outbox; if the sign-in turns out not to allow it, it is taken back with a message.

## Writing a typed post

The page has the kinds in one row and the fields of the chosen one under it, with **Post** and a
font-scaled public globe icon in the top bar. What you typed stays when you switch kinds.

- **Paid here**: pick Worked or Refused and 1 to 3 methods; the post's own time counts. Never
  include amounts or invoices.
- **Condition**: the subject (`about`, an OpenStreetMap `key=value` tag) is prefilled from the
  place's own OpenStreetMap tags (the card's or offline area details' tags) when known, and starts
  with nothing picked when the place has no known tag (**Post** stays off until one is picked). It
  is shown as current for the spec's default lifetime (`amenity=drinking_water` 7 days,
  `amenity=toilets` 3, `highway=*` 14, `amenity=bench` 30, `amenity=shelter` 14, anything else 7),
  then as past. The page says how long.
- **Hazard**: pick a type (`Accident`, `Road closed`, `Roadworks`, `Obstacle`, `Traffic jam`, `Ice`,
  `Flooding`, `Poor visibility`, `Other`, plus `Police` and `Speed camera` when their own switches
  under Settings → **Local rules** are on), an optional compass heading (`0–359°`, blank for both
  directions), and an optional note (required for `Other`). Active hazards stay visible for their
  default lifetime (`Traffic jam` 1 hour; `Police` 2 hours; `Accident`, `Obstacle`, `Poor visibility`
  and `Speed camera` 4 hours; `Ice`, `Flooding` and `Other` 24 hours; `Road closed` and
  `Roadworks` 7 days) and disappear once expired.
- **Report hazard while driving**: signed in with the permission for typed posts, a road route
  (not public transport) shows **Report hazard** on top of the column of map buttons, away from
  **End**. Its card takes the guidance bar's place, so the next turn's banner and the voice's switch
  stay in view: pick a type, then **"Post this hazard publicly?"** shows the summary, the exact
  `geo:` point, the heading and the lifetime before **Post**. Nothing is posted by picking. System
  Back goes one step back: from the public step to the types, from the types out of the card.
  - The report uses only a fresh measured position: at most 10 s old and 50 m wide. While the
    position is estimated (in a tunnel, in a short gap, waiting at a tunnel's end), approximate,
    off or missing, the card only says why nothing can be reported now.
  - The heading is the route's way ahead, sent only while you drive along the route; off the
    route or while a new route is asked for, no heading is sent.
  - A report still waiting in the outbox when its lifetime has passed (written offline, sent hours
    later) is dropped before sending, and the app says so: "Your hazard report expired before it
    could be sent, so it was not posted."
- **Rating**: tap a star for full stars, tap the same star again for a half star, tap a third time
  to clear (`1` to `10` half stars). **Post** is on once stars are picked.
- **Facts**: answer at least one plain-language question (such as Entrance, Accessible toilet,
  Outdoor seating, Takeaway, Wi-Fi, Drinking water, Shelter, Card payment or Entry fee, matched to
  the place's category), or enter a place link (`Website`, `Menu`, `Booking`, `Instagram`,
  `Facebook`, or `Tripadvisor`, saved under its OpenStreetMap tag key; social handles such as
  `@name` normalize to HTTPS links, and invalid or unsafe links are rejected before posting). You can
  also jump straight to the link field from **Add a link** under **Details** on a place page. A
  second tap on a choice clears it.
- **Found**: picking a species from the picker fills its scientific and common names and links its
  Wikidata page (`https://www.wikidata.org/wiki/Q...`) as `embed`. Typing a scientific name works
  offline without an `embed` link; common name, count (1 to 10,000), date (`YYYY-MM-DD`) and
  Wikidata link are optional.
- Notes take 280 characters, a rating's text 2000, species names 100, counted as the spec counts
  them.
- At large fonts or narrow widths, the typed post text fields (notes, link input, rating comment and
  `Found` fields) reserve extra top clearance so wrapped floating labels stay clear of chips,
  helpers and character counters above them, `Wikidata page (optional)` and `Date (optional)` align
  their focused cursor with line 1 of wrapped placeholders, and **Clear link** uses the standard
  `Cancel` clear icon.

### Where a find is

Typed posts are public, so a find is placed only roughly unless you choose otherwise:

- On the page of a mapped area (an OpenStreetMap way or relation: a park, a forest), the find is at
  that place by default.
- On any other page with a point (an OpenStreetMap node such as a tree or a spring, a dropped pin,
  coordinates, a link from another map app), it is at that point rounded to 2 fraction digits
  (about 1 km) with no `;u=` parameter. The page shows the rounded coordinates. Such a link is never
  used as the find's place, as it names the exact point.
- **The exact point** (5 fraction digits) is used only when you pick it; the page then says that
  anyone can see it.
- A page with neither (a web page with no point) cannot take a find: the page says so.

### Sending

A typed post goes through the outbox like a Post: it shows at once in the place's **Typed posts**
section ("Paid here · Waiting for a connection"), works offline, and is sent when the
homeserver can be reached. One that is refused (by the homeserver, or by the app when the sign-in
does not allow it) is taken back with a message. Any waiting typed post from the older experimental
format (`paid`, `access`, `review`, old `condition` or `found`) is taken back from the outbox with
a message on load instead of being sent.

Switching typed posts off hides `maps` typed posts and writing new ratings; a current-format typed
post already waiting in the outbox is still sent, and your own sent **Rating** posts stay listed
under **You → Posts** with **Delete**.

Your own sent `maps` typed posts have **Delete** (TalkBack: "Delete typed post"), on the place page
and under **You → Posts**, unless your sign-in is known not to allow `/pub/maps/v1/posts/`; social
**Rating** posts can always be deleted. Without the maps permission, the place's **Typed posts**
section, **You** and **You → Posts** (above the posts) say to sign in again in Settings → Experimental for
`maps` posts. Delete
asks first ("Delete this typed post?", scrolling on short screens), then deletes every version of it through the outbox, and
hides it at once, also after a restart while the delete waits. Once the homeserver confirms the
delete, the kept index forgets the post too; a delete the homeserver refuses shows the post again,
with a message.

## Reading typed posts

A place page shows its typed posts grouped by kind, under **Add**. Old-format posts (`paid`,
`access`, `review`, old `condition`/`found`, `;u=` links) are skipped when reading homeservers,
Nexus and the kept index.

| Group | What it shows |
| --- | --- |
| Conditions | The newest condition about each subject, current ones first: "Drinking water: dry", "Now · 2 h ago · until 9 Dec". Current conditions show **Still there** and **Gone** buttons with counts and people you follow first. One past its expiry says "Past" and is never shown as current. |
| Hazards | Every active (non-expired) hazard reported here, newest first, with its type, note, age, when it ends (the time when that is today, else the date) and optional heading; other people's `Speed camera` and `Police` hazards are shown only while their own switches under Settings → **Local rules** are on (both on by default). Your own stay, and stay under **Yours** and on **You**, with a switch off. |
| Paid with Bitcoin here | The newest payment's date, whether it worked or was refused, and how ("Last on 3 Dec 2026 · Worked · Lightning"), plus how many typed posts say so |
| Rating | The average of each person's newest rating ("★ 4.5", "2 ratings"): one person counts once |
| Facts | The newest value per checked tag across users (plain-language labels; a later post adds to the same person's earlier ones), tappable rows for validated place links naming who posted them (your own also fill missing quick-action and **Look it up on** buttons on the place page), and the newest notes (up to three) |
| Found here | One line per species (grouped by Wikidata `embed` when present, else scientific name; count, date, finds count, and Wikidata badge when linked) |
| Yours | Your typed posts waiting to be sent, and your sent ones with **Delete** |

While the Experimental Nexus is read the section says "Reading typed posts…", and shows the posts
as they come. When none of its servers answer within 20 seconds, it says "No Experimental Nexus
server answered" and shows the typed posts of you and the people you follow.

### Where they come from

Every typed post shown is read from its author's homeserver and checked by the core; an indexer's
copy of what a post says is never used. They come from two sources, merged by the post's address:

- **The app index**: your typed posts (`maps` posts and social `rating` posts) and those of the
  people you follow (your Follows in `/pub/social/v1/follows/` and pubky.app's
  `/pub/pubky.app/follows/`), read from their homeservers.
  - At most 20 per person (the newest), 200 people, 2000 posts in all, and 30 seconds per read,
    your own posts and the list of your Follows included: what is read by then is kept, the people
    not reached keep what the last read found, and the next read starts with them. Someone whose
    homeserver cannot be reached is left out of that read; when your Follows cannot be read, everyone
    keeps what the last read found.
  - Read when the app starts or you sign in, switch typed posts on, or open a place page, once the
    last read is 15 minutes old and your homeserver can be reached.
  - Kept on the phone (`typed-posts.json`, no-backup folder), so it shows offline; deleted at
    sign-out and when you switch typed posts off.
- **Condition confirmations (`Still there` / `Gone`)**: current conditions can be confirmed with
  `still-there` or `gone` social tags (`/pub/social/v1/tags/{hash}.json` targeting the condition
  post's versionless URI). Tapping **Still there** or **Gone** toggles your confirmation (removing
  the opposite side automatically when switching, with **Undo**), shows counts on the chips, lists
  people you follow before others (long-press or TalkBack **See who confirmed** opens the full list),
  and works with any sign-in without requiring `/pub/maps/v1/posts/` permission. Confirmations are
  read from Experimental Nexus `by_ids`, falling back to direct homeserver scans of people you
  follow only when Nexus does not answer or does not know the route (`404` / `405`) — an empty
  `200` answer from Nexus means nobody confirmed yet and does not scan followed homeservers —
  merged with your own cached and pending tags (`account-cache.db` `post_tag`, kept separate from
  place **Tags** on **You**).
- **The Experimental Nexus**: for the open place, the newest `maps` typed posts about each of its
  links (at most 3 links, 50 posts each) and how many of each kind there are, asked once per place
  and not again while its page stays open. Nexus keeps no content: the app reads each post it does
  not already have from its author's homeserver, at most 30 per place, 4 at a time: the newest
  version in the post's folder there (at most 64 KB), whichever version Nexus names, and only for
  an exact typed post address. A post whose own place is not this place is left out, whatever Nexus
  says. Nexus only adds posts; it never hides one the app index has. "Paid with Bitcoin here" counts
  Nexus' number when it knows of more than were read.

### On the map

The map shows a dot for each current condition the app index (or your own sent typed posts) knows a
place for: green when the newest says OK, red for any problem state. Active non-expired hazards
show as amber dots; other people's speed cameras and police only while their switches under
Settings → **Local rules** are on, your own always.
A dot goes within a minute of its condition's or hazard's expiry. A condition or hazard about a
`geo:` point is at that point; one about another link only where this phone knows the place's point
(you Bookmarked, Tagged or opened it). A tap opens the place. Expired entries have no dot.

## Servers

Settings → **Experimental** → **Experimental Nexus** is a server list like the others (add, remove,
reorder, reset; the next server when one fails). Its default is `Nexus (typed posts, experimental)`,
a Nexus build that indexes typed posts: their kind, author and place, never what they say. It is not
listed or counted under Server lists. It learns the places you
open while typed posts are on.

## Details

- `payment`, `condition`, `hazard`, `facts`, `found` and private `route` are `maps` posts built and checked by
  `pubky-maps-specs` (`core/maps-specs/`) and `core/src/maps.rs`; `rating` is a `PubkySocialPost`
  (`kind = "rating"`, 1 to 10 half stars) built and checked by `pubky-social-specs` (v1.1 sub-spec
  draft).
- `kind` is `payment`, `condition`, `hazard`, `facts`, `found` (under `/pub/maps/v1/posts/`), `route` (under
  `/priv/maps/v1/posts/`, encoding 2 to 100 waypoints, a 5-decimal Google Encoded Polyline
  simplified via Douglas-Peucker within 200,000 JSON characters, distance/climb/duration and recorded
  flag, skipping already-cached `editId` versions on refresh, and reconstructing GPX 1.1 files from
  the stored `route` post on open, share and delete **Undo**; switching Experimental off shows
  `"Routes on your homeserver are hidden while Experimental is off."` on **You** and **Routes** when
  the account has private routes without polling `/priv/maps/v1/posts/`, and a queued delete that
  finishes while Experimental is off checks `/priv/maps/v1/posts/` once to clear that notice when
  no private routes remain), or `rating` (under
  `/pub/social/v1/posts/`), with `content` carrying the kind's document as JSON text.
- The core checks the write grant (`/pub/maps/v1/posts/:rw` for public `maps` posts,
  `/priv/maps/v1/posts/:rw` for private `route` posts, `/pub/social/v1/posts/:rw` for `rating`
  posts) before writing, refuses with a message instead of letting the homeserver answer 403, reads
  the path and body back before writing, and refuses a `found` post at the place's own link unless
  it is an OpenStreetMap way or relation.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/` unless they start with `core/`.

- `settings/ExperimentalScreen.kt`: the switch, the sign-in note and the server list row.
- `typed/TypedPostIndex.kt`: the app index (plus the user's followed pubkys);
  `typed/TypedNexus.kt`: the Experimental Nexus reads (`namespaced`, `counts`, and `by_ids`
  confirmations); `typed/PlaceTypedPosts.kt`: the open place's posts and confirmations from Nexus and
  direct followed-homeserver fallback; `typed/TypedConfirmations.kt`: `still-there` / `gone`
  merging and follows-first formatting; `typed/TypedSummary.kt`, `typed/TypedPlace.kt`: grouping,
  the section's state, the map's dots.
- `routes/PrivateRoutes.kt`, `routes/Polyline5.kt`: draft simplification, 5-decimal polyline codec,
  GPX reconstruction and `private-routes.json` cache.
- `map/ConditionDots.kt`: the dots on the map.
- `shared/src/androidMain/kotlin/to/pubky/maps/typed/AndroidTypedPosts.kt`: the core's reads and the
  kept index.
- `write/TypedPosts.kt`, `write/TypedPostPage.kt`, `write/PlaceComposer.kt`: the kinds, questions,
  species presets, half-star picker, drafts and pages.
- `write/WriteController.kt` (`typedPost`, `savePrivateRoute`, `renamePrivateRoute`,
  `deletePrivateRoute`), `write/WriteModels.kt` (`WriteOp.TypedPost`, `WriteOp.RetiredTypedPost`,
  `WriteOp.SavePrivateRoute`, `WriteOp.RenamePrivateRoute`, `WriteOp.DeletePrivateRoute`),
  `write/WriteStores.kt` (`decodeOutboxOp`): the outbox and retired draft handling.
- `place/TypedPostsSection.kt`: the section on the place page.
- `account/AccountController.kt` (`signInAgain`): signing in again.
- `core/src/maps.rs`, `core/src/follows.rs`, `core/src/auth.rs`: building, checking, writing,
  reading (yours, another user's, one version at an address, followed users' `still-there` / `gone`
  confirmations), the Follows, and the permission.

## Decisions

[Typed posts](../decisions/typed-posts.md)
