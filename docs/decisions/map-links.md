# Decisions: map links

Format and how to add one: [README](README.md).

- 2026-11-25 **The map-link reader is the crate `core/map-links` (only `url` and `percent-encoding`), and its short-link follower is generic over a `HeaderFetcher` trait.** A server such as Pinakes can plug in its own guarded client and the app its rustls client.
- 2026-11-25 **`map-links` carries its own MIT licence and repository URL.** The app's Rust licence list then credits it, and other projects can vendor it as is.
- 2026-11-25 **Short links are followed with HEAD (GET only when HEAD is refused, body never read), HTTPS only, at most 4 hops, only while the target is still a short-link host; Google's consent page is unwrapped from its `continue` parameter.** Only the `Location` header may be read.
- 2026-11-25 **Waze share links (`waze.com/ul/h<geohash>`) are decoded locally as geohashes.** They redirect to the same geohash, so no request is needed.
- 2026-11-25 **Outgoing directions only where a documented "from where I am" link exists: Google (web and `google.navigation:`), Apple, Waze (driving), HERE and openstreetmap.org (no transit).** Organic Maps and CoMaps need an explicit start, OsmAnd's parser has no finish, and `geo:` has none.
- 2026-11-25 **The Pinakes lookup of a link runs in the core (`openMapLink`: the pasted link, then its OSM element); a 404 is an answer, a network error or 5xx moves to the next server; with none answering, the card comes from the link text with an "Offline" note.** The whole link flow is then cargo-tested and Kotlin needs no HTTP client for it.
- 2026-11-25 **An OSM element link with `#map=` gets the view's centre as its point until Pinakes answers, and an Apple link without a name takes its address as the name.** The card needs a title and the map a point offline.
- 2026-11-25 **Share sends the name plus an openstreetmap.org link (element URL, else a pin), not `geo:`.** Messengers make https links clickable, and `geo:` is not.
- 2026-11-25 **Open in lists installed apps first, then apps that open in the browser, then "Other map apps" (the `geo:` chooser, only when some app handles `geo:`); an installed OsmAnd gets a labelled `geo:` link, Organic Maps and CoMaps their own schemes.** Each app gets the link it reads best.
- 2026-11-25 **Open in: every app on by default except Apple Maps.** Android has no Apple Maps app, and the link only opens Apple's web map; `geo:` covers Magic Earth and others.
- 2026-11-25 **`MainActivity` is `singleTask`.** A link from another app opens the one map in its own task, as Google Maps and Organic Maps do, instead of a second copy inside the sending app.
- 2026-11-25 **No `autoVerify` on any map host, so the share sheet is the main way in for Google and Apple links.** We own none of those hosts; on Android 12+ a tapped https link opens the browser unless you turn on "Open supported links". `geo:`, `om://` and `cm://` open directly.
- 2026-11-25 **A linked place moves the map once per opening, not on every recomposition.** Coming back from Settings must keep where you panned; the same link opened again moves it again.
