# Typed posts (experimental)

Typed posts are small facts about a place that others can use: that Bitcoin is accepted, that a
water tap is dry, a star rating, step-free access, a species found. They are public posts on your
homeserver, as a reply to the place. This is an experiment: the format may change.

## What you can do

- Switch typed posts on in Settings → **Experimental** → **Typed posts (experimental)**. It is off
  until you switch it on.
- Signed in, add a typed post on a place's page: **Add** in its **Typed posts** section.
- Pick one of five kinds and fill in a few fields:

| Kind | What it says | Fields |
| --- | --- | --- |
| Paid here | You paid with Bitcoin here | Lightning, on-chain or both |
| Condition | The state of a water tap, toilet, trail, bench or shelter | What, its state (OK, closed, dirty, broken, dry), an optional note |
| Review | A rating | 1 to 5 stars, optional text |
| Access | How the place is reached | Entrance (step-free, steps, ramp), accessible toilet (yes or no), a note |
| Found | A species you found | Scientific name, common name, how many, where |

With the switch off, nothing on this page shows anywhere in the app, and the sign-in asks for the
same permissions as before.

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

## Details

- The post is a `maps` post of the namespaced-posts draft of the Pubky social specs, built and
  checked by the Rust core (`core/src/maps.rs`) with the specs' fork, `pubky-social-specs-maps` in
  `core/Cargo.toml`. Every other object the app writes uses the released specs.
- `kind` is the bare kind name (`paid`, `condition`, `review`, `access`, `found`), `content` the
  kind's document as JSON text, `parent` the place link the app's Tags and Posts use.
- The permission is `/pub/maps/v1/posts/:rw`. The core refuses to write a typed post without it,
  with a message, rather than sending a write the homeserver would refuse. It also reads the path
  and body back as a valid typed post of the user before writing, and refuses a find placed at a
  link that is no OpenStreetMap way or relation.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/` unless they start with `core/`.

- `settings/ExperimentalScreen.kt`: the switch and the sign-in note.
- `write/TypedPosts.kt`, `write/TypedPostPage.kt`: the kinds, the drafts and the page.
- `write/WriteController.kt` (`typedPost`), `write/WriteModels.kt` (`WriteOp.TypedPost`): the outbox.
- `place/TypedPostsSection.kt`: the section on the place page.
- `account/AccountController.kt` (`signInAgain`): signing in again.
- `core/src/maps.rs`, `core/src/auth.rs`: building, checking, writing and the permission.

## Decisions

[Typed posts](../decisions/typed-posts.md)
