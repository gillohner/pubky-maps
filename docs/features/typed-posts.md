# Typed posts (experimental)

Typed posts are small facts about a place that others can use: that Bitcoin is accepted, that a
water tap is dry, a star rating, step-free access, a species found. They are public posts on your
homeserver, as a reply to the place. This is an experiment: the format may change.

## What you can do

- Switch typed posts on in Settings → **Experimental** → **Typed posts (experimental)**. It is off
  until you switch it on.
- See what typed posts say about a place on its page, in its **Typed posts** section: current
  conditions, "Paid with Bitcoin here", the rating, access facts and species found. They come from
  you and the people you follow, and from the Experimental Nexus.
- See current conditions as dots on the map: green for OK, red for closed, dirty, broken or dry.
- Signed in, add a typed post on a place's page: **Add** in its **Typed posts** section (all five
  kinds), or tap stars directly at the top of the place composer sheet (**Post** / **Add photo**)
  for a **Review**, and delete your own.
- Pick one of five kinds and fill in a few fields:

| Kind | What it says | Fields |
| --- | --- | --- |
| Paid here | You paid with Bitcoin here | Lightning, on-chain or both |
| Condition | The state of a water tap, toilet, trail, bench or shelter | What, its state (OK, closed, dirty, broken, dry), an optional note |
| Review | A rating | 1 to 5 stars, optional text |
| Access | How the place is reached | Entrance (step-free, steps, ramp), accessible toilet (yes or no), a note |
| Found | A species you found | Scientific name, common name, how many, where |

With the switch off, nothing on this page shows anywhere in the app, nothing about typed posts is
read, and the sign-in asks for the same permissions as before.

## The switch and the sign-in

Typed posts are kept in their own folder on your homeserver, `/pub/maps/v1/posts/`. With the switch
on, the sign-in also asks Pubky Ring for that folder.

- Signed in before you switched them on, your sign-in does not allow typed posts. Switching on then
  asks "Sign in again?", and Experimental shows a **Sign in again** row until you do. Signing in
  again signs you out and starts a new sign-in at once.
- While changes wait on the phone to be sent, the app does not sign you out for this: it says to
  sign in again once they are sent, as a sign-out drops them.
- When the old sign-in cannot be revoked (no connection), you stay signed out with the note that
  Pubky Ring still lists it, and sign in from the Account page.
- The typed post page says so too, and **Post** is off while the app knows your sign-in does not
  allow typed posts. Before the app reached your homeserver in this run (offline at start), a typed
  post waits in the outbox; if the sign-in turns out not to allow it, it is taken back with a
  message.

## Writing a typed post

The page has the kinds in one row and the fields of the chosen one under it. What you typed stays
when you switch kinds.

- **Paid here**: the post's own time is when you paid.
- **Condition**: it is shown as current for a time set by what it is about (water 7 days, toilet
  3, trail 14, bench 30, shelter 14, other 7), then as past. The page says how long.
- **Review**: **Post** is on once you gave stars.
- **Access**: give at least one of entrance, toilet and note. A second tap on a choice clears it.
- **Found**: the scientific name is needed; the common name and the count (1 to 10,000) are
  optional.
- Notes take 280 characters, a review's text 1000, names 100, counted as the spec counts them.

### Where a find is

Typed posts are public, so a find is placed only roughly unless you choose otherwise:

- On the page of a mapped area (an OpenStreetMap way or relation: a park, a forest), the find is at
  that place by default.
- On any other page with a point (an OpenStreetMap node such as a tree or a spring, a dropped pin,
  coordinates, a link from another map app), it is at that point rounded to about 1 km, marked as
  such (`;u=1000`). The page shows the rounded coordinates. Such a link is never used as the find's
  place, as it names the exact point.
- **The exact point** is used only when you pick it; the page then says that anyone can see it.
- A page with neither (a web page with no point) cannot take a find: the page says so.

### Sending

A typed post goes through the outbox like a Post: it shows at once in the place's **Typed posts**
section ("You · Paid here · Waiting for a connection"), works offline, and is sent when the
homeserver can be reached. One that is refused (by the homeserver, or by the app when the sign-in
does not allow typed posts) is taken back with a message. The section lists the typed posts you
wrote on this phone, waiting or sent since the app started.

Switching typed posts off hides all of this; a typed post already waiting in the outbox is still
sent.

Your own sent typed posts have **Delete** (TalkBack: "Delete typed post") while your sign-in allows
typed posts; without that permission the section says to sign in again in Settings → Experimental
instead. Delete asks first ("Delete this typed post?"), then deletes every version of it through the
outbox, and hides it at once, also after a restart while the delete waits. Once the homeserver
confirms the delete, the kept index forgets the post too; a delete the homeserver refuses shows the
post again, with a message.

## Reading typed posts

A place page shows its typed posts grouped by kind, under **Add**:

| Group | What it shows |
| --- | --- |
| Conditions | The newest condition about each subject (water, toilet, …), current ones first: "Water: dry", "Now · 2 h ago · until 9 Dec". One past its expiry says "Past" and is never shown as current. |
| Paid with Bitcoin here | The newest payment's date and how ("Last on 3 Dec 2026 · Lightning"), and how many typed posts say so |
| Rating | The average of each person's newest rating ("★ 4.5", "2 ratings"): one person counts once |
| Access | The newest entrance and accessible-toilet facts, and the newest notes (up to three) |
| Found here | One line per species (common and scientific name, how many, when, how many finds) |
| Yours | Your typed posts waiting to be sent, and your sent ones with **Delete** |

While the Experimental Nexus is read the section says "Reading typed posts…", and shows the posts
as they come. When none of its servers answer within 20 seconds, it says "No Experimental Nexus
server answered" and shows the typed posts of you and the people you follow.

### Where they come from

Every typed post shown is read from its author's homeserver and checked by the core; an indexer's
copy of what a post says is never used. They come from two sources, merged by the post's address:

- **The app index**: your typed posts and those of the people you follow (your Follows in
  `/pub/social/v1/follows/` and pubky.app's `/pub/pubky.app/follows/`), read from their homeservers.
  - At most 20 per person (the newest), 200 people, 2000 posts in all, and 30 seconds per read,
    your own posts and the list of your Follows included: what is read by then is kept, the people
    not reached keep what the last read found, and the next read starts with them. Someone whose
    homeserver cannot be reached is left out of that read; when your Follows cannot be read, everyone
    keeps what the last read found.
  - Read when the app starts or you sign in, switch typed posts on, or open a place page, once the
    last read is 15 minutes old and your homeserver can be reached.
  - Kept on the phone (`typed-posts.json`, no-backup folder), so it shows offline; deleted at
    sign-out and when you switch typed posts off.
- **The Experimental Nexus**: for the open place, the newest typed posts about each of its links (at
  most 3 links, 50 posts each) and how many of each kind there are, asked once per place and not
  again while its page stays open. Nexus keeps no content: the app reads each post it does not
  already have from its author's homeserver, at most 30 per place, 4 at a time: the newest version
  in the post's folder there (at most 64 KB), whichever version Nexus names, and only for an exact
  typed post address. A post whose own place is not this place is left out, whatever
  Nexus says. Nexus only adds posts; it never hides one the app index has. "Paid with Bitcoin here"
  counts Nexus' number when it knows of more than were read.

### On the map

The map shows a dot for each current condition the app index (or your own sent typed posts) knows a
place for: green when the newest says OK, red when it says closed, dirty, broken or dry. A dot goes
within a minute of its condition's expiry. A condition about a `geo:` point is
at that point; one about another link only where this phone knows the place's point (you
Bookmarked, Tagged or opened it). A tap opens the place. An expired condition has no dot.

TODO: the map has no Bitcoin layer yet; once it has one, its freshness can come from `paid` posts.

## Servers

Settings → Experimental → **Experimental Nexus** is a server list like the others (add, remove,
reorder, reset; the next server when one fails). Its default is `Nexus (typed posts, experimental)`,
a Nexus build that indexes typed posts: their kind, author and place, never what they say. It is not
listed under Server lists, and Server lists still counts its 12 lists. It learns the places you
open while typed posts are on.

## Details

- The post is a `maps` post of the namespaced-posts draft of the Pubky social specs, built and
  checked by the Rust core (`core/src/maps.rs`) with the specs' fork, `pubky-social-specs-maps` in
  `core/Cargo.toml`. Every other object the app writes uses the released specs. The replacement
  `maps` sub-spec crate (`pubky-maps-specs`, `core/maps-specs/`) defines `payment`, `condition`,
  `hazard`, `facts`, `found` and `route` on `pubky_social_specs::subspec` with canonical
  OpenStreetMap and `geo:` place URIs (without `;u=`).
- `kind` is the bare kind name (`paid`, `condition`, `review`, `access`, `found`), `content` the
  kind's document as JSON text, `parent` the place link the app's Tags and Posts use.
- The permission is `/pub/maps/v1/posts/:rw`. The core refuses to write a typed post without it,
  with a message, rather than sending a write the homeserver would refuse. It also reads the path
  and body back as a valid typed post of the user before writing, and, when it builds a find,
  refuses the place's own link unless it is an OpenStreetMap way or relation.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/` unless they start with `core/`.

- `settings/ExperimentalScreen.kt`: the switch, the sign-in note and the server list row.
- `typed/TypedPostIndex.kt`: the app index; `typed/TypedNexus.kt`: the Experimental Nexus reads;
  `typed/PlaceTypedPosts.kt`: the open place's posts from Nexus and the merge;
  `typed/TypedSummary.kt`, `typed/TypedPlace.kt`: grouping, the section's state, the map's dots.
- `map/ConditionDots.kt`: the dots on the map.
- `shared/src/androidMain/kotlin/to/pubky/maps/typed/AndroidTypedPosts.kt`: the core's reads and the
  kept index.
- `write/TypedPosts.kt`, `write/TypedPostPage.kt`: the kinds, the drafts and the page.
- `write/WriteController.kt` (`typedPost`), `write/WriteModels.kt` (`WriteOp.TypedPost`): the outbox.
- `place/TypedPostsSection.kt`: the section on the place page.
- `account/AccountController.kt` (`signInAgain`): signing in again.
- `core/src/maps.rs`, `core/src/auth.rs`: building, checking, writing, reading (yours, another
  user's, one version at an address), the Follows, and the permission.

## Decisions

[Typed posts](../decisions/typed-posts.md)
