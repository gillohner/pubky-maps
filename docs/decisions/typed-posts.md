# Decisions: Typed posts (experimental)

Format and how to add one: [README](README.md).

## The switch and the format

- 2026-12-04 **Typed posts sit behind Settings > Experimental > "Typed posts (experimental)", off by default; with it off the app shows no typed-post control, makes no new typed-post request and asks for no new permission; a typed post already in the outbox is still sent.** The format is a draft on a fork of the specs and may change, so nobody meets it without choosing to; a post the user made is theirs to send.
- 2026-12-04 **The Experimental page comes after About in Settings, as Android's own Developer options.** It is out of the way of everyday settings, and the screens of everyone who never opens it stay as they were.
- 2026-12-04 **Typed posts are `maps` posts at `/pub/maps/v1/posts/{postId}/{editId}.json`, built and checked by the namespaced-posts fork of the specs, pinned by commit.** That is the fork's draft layout: the same ids, versions and post rules as social posts, with the kind's document as `content`.
- 2026-12-04 **The core depends on the fork as a second, renamed crate (`pubky-social-specs-maps`) beside the released `pubky-social-specs`; every other object stays on the released crate.** Cargo holds both (one from crates.io, one from git, with the fork's network client turned off), so nothing the app already writes can change with the experiment.
- 2026-12-04 **A typed post's `parent` is the place link the app's Tags and Posts use (the core's `normalize_place_uri`).** Readers and indexers then find a place's typed posts with the same link as its Tags and Posts.

- 2026-12-04 **The Experimental Nexus server list comes with the typed-post reads that use it, not with the switch and the writes.** A server list that nothing reads would be a control that does not work.

## Sign-in

- 2026-12-04 **The sign-in asks for `/pub/maps/v1/posts/:rw` only while the switch is on; off, the app calls the same core function as before typed posts, and a waiting sign-in's stored state is byte for byte as before.** A permission the user did not ask for would show in Pubky Ring for every user.
- 2026-12-04 **Turning the switch on while signed in without that permission asks once to sign in again, and Experimental keeps a "Sign in again" row; signing in again is a sign-out and a new sign-in, done only when the account queue finds no write waiting, and it stops signed out with the usual note when the old sign-in cannot be revoked.** Pubky Ring has no way to add a permission to a grant, a sign-out clears the outbox with the account's data, and the user must learn that Ring still lists an old sign-in.
- 2026-12-04 **The core checks the grant before it writes a typed post and refuses with a message, instead of letting the homeserver answer 403.** A 403 reads as an ended sign-in, which would sign the user out over one experimental post.

## Writing

- 2026-12-04 **A typed post goes through the outbox like a Post: built (its id minted) when the user posts, sent later to that same path.** It then works offline and a retry rewrites the same post.
- 2026-12-04 **The typed post page has one row of kinds (Paid here, Condition, Review, Access, Found) above the few fields of the chosen one, and keeps what was typed when the kind changes.** Each kind is a short form, as Google Maps' "Add a fact" and OsmAnd's quick actions are, and switching back must not lose a long note.
- 2026-12-04 **"Paid here" says only how (Lightning, on-chain or both); the time is the post's own.** A later payment is a new post, and the spec reads the post's time when `at` is absent.
- 2026-12-04 **A condition's expiry is the spec's default for its subject (water 7 days, toilet 3, trail 14, bench 30, shelter 14, other 7), said on the page.** One less field; the defaults fit how fast each changes.
- 2026-12-04 **A find is placed by default at the place's own link only when it is an OpenStreetMap area (a way or relation), else at its point rounded to about 1 km with `;u=1000`; the exact point only when the user picks it, with a line saying anyone can see it; the core refuses any other link as a find's place, an OpenStreetMap node included.** `/pub` is public and a spot of a rare species or a mushroom patch is often private, while a mapped park or forest is public already; a `geo:` link, a map app's link and a node (a single tree, a spring) name the exact point, as the spec's "or uses an area element" means.
- 2026-12-04 **The page rounds the shown point as the core does (halves away from zero), and a host test checks the page's lifetimes and rounding against the core.** The point the page shows must be the one published.

## Reading

- 2026-12-04 **Every typed post shown is its newest version, read from its author's homeserver (the post's folder listed there) and checked by the core; Nexus only says which posts exist and how many.** The fork Nexus keeps no content by design, and an indexer's word for what a post says, or for which version is current, could be wrong or stale.
- 2026-12-04 **The app index reads the user's and their direct follows' typed posts: 20 per person, 200 people, 2000 in all, 30 s for the whole read, 4 people at a time, again after 15 minutes when online; the next read starts after the last person asked, and a failed Follows read keeps everyone's posts.** It must work without any indexer and stay light on homeservers and the phone; the people a read does not reach keep what the last one found, and a long Follows list is read in turns.
- 2026-12-04 **Switching typed posts off stops a running read and deletes the kept index.** Off must mean no typed-post requests, and the index names who the user follows.
- 2026-12-04 **The core reads a version from another homeserver only at an exact typed post address (`pubky://<pubky>/pub/maps/v1/posts/<id>/<edit>[-<label>].json`), at most 64 KB, and the app keeps it only when its address is the listed post's and its `parent` one of the place's links.** An indexer must not be able to send the app to another file, a huge body, or put a real post on the wrong place.
- 2026-12-04 **Deleting a typed post is offered only while the sign-in allows typed posts; it asks first, deletes every version through the outbox, hides the post from every source while the delete waits, and the kept index forgets it only once the homeserver confirmed it.** It is public, as a Google Maps review is; a control that cannot work is not shown, and a refused delete must leave the post shown, as it is still public.
- 2026-12-04 **Follows are read from both `/pub/social/v1/follows/` and pubky.app's `/pub/pubky.app/follows/`.** Most people's follows are still in pubky.app's folder.
- 2026-12-04 **The app index is one JSON file in the no-backup folder, replaced whole, and deleted at sign-out.** It is a cache of public posts that a new read rebuilds, so no database schema is worth it; it names who the user follows, so it goes with the account.
- 2026-12-04 **Sources are merged by the post's address; Nexus only adds posts and never hides one the app index has.** A missing or lagging indexer must never remove what the user's own reads found.
- 2026-12-04 **The place page asks the Experimental Nexus about at most 3 of the place's links (as the core spells them, asked at the same time), 50 posts each, once per page, within 20 s, and reads at most 30 posts per place from homeservers, showing them as they come.** One place page must not turn into hundreds of requests or a long wait with every Synonym host blocked.
- 2026-12-04 **Conditions show the newest per subject, current ones first; an expired one is "Past", never current, and gets no map dot.** A dry tap reported last month says nothing about today.
- 2026-12-04 **The rating is the average of each person's newest rating.** One person posting many reviews must not move the average.
- 2026-12-04 **The map's condition dots and their minute clock are composed only while typed posts are on.** With the switch off the map must not even recompose for them.
- 2026-12-04 **The map's condition dots are green for OK and red for any problem, and are drawn only where the place's point is known (a `geo:` place, or a point this phone kept).** Two colours read at a glance, as Google Maps marks a reported problem; asking a server for every place's point would cost a request per place.
- 2026-12-04 **The Experimental Nexus list lives on Settings > Experimental, not under Server lists, and is asked only while typed posts are on.** It serves only the experiment, and Server lists' count of Synonym servers stays as it was for everyone else.
- 2026-12-04 **The map has no Bitcoin layer yet, so no layer's freshness comes from `paid` posts; the place page shows "Paid with Bitcoin here" instead.** The layer is a separate feature.
- 2026-12-04 **When no Experimental Nexus server answers, the place page's Typed posts section says so and shows the app index's posts; the map's status line does not name it.** The status line does not name Nexus either, and the app index keeps the section useful.
