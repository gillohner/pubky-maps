# Decisions: Pubky and sign-in

Format and how to add one: [README](README.md).

## The core and its objects

- 2026-11-25 **The grant's client id is `pubky.maps` and the app's private folder is `/priv/pubky.maps/`.** One stable name keeps Ring's session list and the folder readable together.
- 2026-11-25 **Ring's return links are `pubkymaps://auth/{success|error|cancel}?nonce=<random per flow>`, checked by `parse_auth_callback`.** The scheme is short and unique to the app, and the nonce rejects stale or foreign callbacks.
- 2026-11-25 **The default auth relay is the SDK's inbox (`https://httprelay.pubky.app/inbox`), not `/link/`.** The SDK marks the link channel deprecated, and the inbox holds approvals about 5 minutes, so a killed app can resume.
- 2026-11-25 **Core defaults: 30 s request timeout (the SDK has none), DHT on with Mainline bootstrap, the SDK's Pkarr relays; all overridable through `CoreConfig`.** The app passes the user's server lists in.
- 2026-11-25 **`geo:` places are rounded to 5 fraction digits with trailing zeros dropped; altitude and `;u=` dropped; non-WGS84 refused; Android's `geo:0,0?q=lat,lon` read from `q`.** The same pin must always give the same Tag id.
- 2026-11-25 **An Android search link `geo:0,0?q=<name or address>` is kept as pasted, not turned into `geo:0,0`.** It names a place by text, and `0,0` is no place.
- 2026-11-25 **Tag and Bookmark writes read first, skip the write when the identical object is stored, and keep the stored copy's unknown members.** The homeserver takes about 4 writes a second, and other apps' fields must survive.
- 2026-11-25 **The core takes photos only as JPEG, PNG or WebP, sniffed from the bytes and matching the declared type; HEIC is refused with a hint. EXIF is stripped in Kotlin before queueing.** HEIC is converted to JPEG on the phone first, so the core never decodes it.
- 2026-11-25 **Posts, photos and Collections are built by the core's spec builders when the user makes them (ids minted then), and the outbox sends them with plain writes to that path.** A retry after a lost answer then rewrites the same object instead of making a second Post or Collection. (Replaces: a Collection queued offline gets its id when sent.)

## Sign-in

- 2026-11-25 **A relay switch is a sign-in event (`RelayChanged` with a new request), not an error; every relay failing is `Network` ("the sign-in relay is unreachable").** The app needs the whole new request (link, nonce, state to store), and a relay switch is a normal step.
- 2026-11-25 **A relay is left after 4 failed listens in a row (2/4/8 s back-off, about 14 s); a listener that ran 60 s before failing resets the count.** A short network cut while the user is in Ring must not throw away an approval waiting on the first relay.
- 2026-11-25 **The relay probe is `GET {relay}/{random id}/ack` (10 s) when a listener starts and every 25 s; only 200, or 404 with http-relay's own body, is healthy.** That route never touches the sign-in's channel, so it cannot steal the approval, and anything else (a block page, a proxy's 404, 5xx, 429, a timeout) means the relay is not usable.
- 2026-11-25 **A sign-in result is parked and installed only when the app collects it; the result of a sign-in that was replaced, or never collected before the next start, is revoked.** The core must never act as an account the app does not know about.
- 2026-11-25 **`current_session_secret()` gives a lost session secret again, instead of a confirm step.** It adds no state or protocol step, an app that forgets to confirm cannot end up signed out, and it covers any "session but no stored secret" case.
- 2026-11-25 **Session changes carry a counter: restore, refresh and revoke results apply only to the session they were made for; sign-out cancels and joins running session jobs first.** The core installs a handed-out session and must never act as an account the app does not show.
- 2026-11-25 **One action queue in `AccountController` orders start, Ring's return link, cancel and sign-out.** `Application.onCreate`'s start and the activity's deep link must apply in that order after a process kill.
- 2026-11-25 **Ring's approval is awaited only while `MainActivity` is started; `MainActivity` is `singleTask`, so `pubkymaps://auth` returns to the running app.** Android 15 cuts a backgrounded app's network, and the core parks an approval that arrives meanwhile.
- 2026-11-25 **Ring's return opens the Account page through a state flag, and links replayed from Recents are ignored.** A state flag also works when the link cold-starts the app.
- 2026-11-25 **Ring on this phone is found with a `<queries>` entry for `pubkyauth`: installed, sign-in opens Ring with a "Use Pubky Ring on another device" QR option; not installed, the QR code shows at once with store and GitHub links.** The same pattern as Bitkit's and Ring's web sign-ins.
- 2026-11-25 **The user shows as the Profile name (`/pub/social/v1/profile.json`, else `/pub/pubky.app/profile.json`) and a shortened `pubky<first4>…<last4>`.** That is the SDK's human-facing form of a pubky.
- 2026-11-25 **A 404 on the user's Tags or Bookmarks folder is an empty list, and only network failures mark the homeserver unreachable.** The homeserver has no folder until something is written; other read failures keep the cached data without the banner.
- 2026-11-26 **A network return retries an unreachable homeserver once, also in the background; the callback reacts to `onAvailable` and to the change to `VALIDATED`.** Writes wait for the account to be online, and validation often lands after `onAvailable`.

## Writes and the outbox

- 2026-11-25 **Every write goes into one outbox in the account cache and is sent in order, one at a time, only while signed in and online; a network failure keeps it, `Auth` drops it and checks the account, any other refusal drops it with a message.** One path for immediate and retried writes is simpler to test and keeps order; dropping a write is the rollback.
- 2026-11-25 **An expired grant drops the failed write and signs out, which clears the outbox, instead of parking it.** The outbox must never be sent as another account.
- 2026-11-25 **A write is marked in flight from send until its result is applied.** A finished send's result can wait behind other queued actions, and CI showed the same write sent two or three times otherwise.
- 2026-11-25 **A 429 or 5xx from the homeserver keeps the write and its back-off but says "Your homeserver is busy…", with Try now.** It is not an offline phone.
- 2026-11-25 **A write that needs sign-in is remembered in memory; after sign-in the app returns to the place page and opens that write. It is dropped only when the user goes back from the Account page.** A process death during sign-in is rare and the user can tap again, while an activity recreated during Ring's approval must not drop it.
- 2026-11-26 **Waiting writes are sent with the app closed through one JobScheduler job (any network, kept over a reboot, exponential back-off from 30 s), not WorkManager.** One job needs no library, and WorkManager opens its own database at every app start. `RECEIVE_BOOT_COMPLETED` is only for the job to survive a restart.
- 2026-11-26 **Each outbox job run lasts 1 minute.** A run holds a wakelock and uses the app's job quota, and Android's back-off, not a long run, retries an unreachable homeserver. (Replaces: 3-minute runs.)
- 2026-11-26 **Each run keeps a guard job (due 90 s after the run starts) that schedules the outbox job anew; the job is expedited from Android 12 on.** On API 35 a run whose process dies is registered again but never looked at again, while a fresh schedule and a timer always are; expedited jobs are not held back for connectivity batching.
- 2026-11-25 **Queued photos are files in `outbox-photos/`, deleted at every sign-out and, at start, all but those still queued. The app does not ask for `ACCESS_MEDIA_LOCATION`.** Gallery photos then come without their GPS spot, so "Photo locations: Public" keeps a location for camera photos only, and the page says so; a public location is the rare, opt-in case.

## Tags and Posts

- 2026-11-25 **Tag labels are folded to ASCII for Latin letters (é→e, ß→ss), lower case, spaces and underscores to `-`, 1-20 characters, with the folded label shown before adding; other scripts are kept.** "cafe" and "café" must be one Tag, but folding Chinese to nothing would refuse it. Suggestions: the place's top Tags you have not used, then its OSM category, cuisine and shown category, at most 10.
- 2026-11-25 **A tap on any Tag chip tags the place with the same label, and a tap on your own removes it from every link you tagged it on; the page merges your own Tags over Nexus' counts.** Nexus lags the homeserver.
- 2026-11-25 **One-tap Tags stay one tap and still say they are public: a Public badge on the title row, a one-time "Tags are public" dialog, and an Undo snackbar after every Tag, untag and collection tick.** A confirmation on every tap would slow the most common write, while silence on the first public write would mislead.
- 2026-11-25 **Tag and collection pages have only a close button, no Done; "Each tap is sent at once." is part of their Public notice.** Each tap is sent at once, and Done implied a save on confirm.
- 2026-11-25 **Posts are notes up to the spec's 2000 characters with a live counter, no article kind.** An article needs a title, and a review is a note whose parent is the place.
- 2026-11-25 **Photos are always re-encoded on the phone as JPEG quality 85, longest edge 2048 px, turned upright; only with "Photo locations: Public" is the GPS spot written back. Photos come from Android's photo picker or the camera.** Re-encoding drops all metadata (make, model, software, times, GPS); the picker needs no storage permission.

## Bookmarks and Collections

- 2026-11-25 **The user's Collections are found by scanning their own `/pub` and `/priv` post folders through the core, remembering posts that are not Collections.** Nexus and Pinakes lag and never see `/priv`.
- 2026-11-25 **`/pub` and `/priv` Collections are scanned separately, a folder whose read fails is skipped and read again next time, and Collections written during a scan are kept over its result.** A homeserver refusing `/priv` still lists the public ones.
- 2026-11-27 **The user-facing words follow pubky.app: Bookmark, Bookmarks, Collection, Add to collection; cache wording says "copy", not "saved". Code names (`SavedScreen`, `OwnList`, settings keys, database columns) keep their names.** The maintainer asked for Pubky terms, and renaming stored names touches data for no user gain.
- 2026-11-27 **Bookmarks and Collection items show only targets that can be places (the core's `mayBeMapPlace`): every map link and every http(s) page; other apps' `pubky://` objects are left out.** The app bookmarks a Pinakes card without an OSM element under the card's own web address, so hiding web links would hide real places.
- 2026-11-27 **`list_bookmarks` follows at most 20 listing pages without a place and then returns an empty page with its cursor; the app follows up to 100 such reads.** A fixed cap hid places sorted after thousands of pubky.app Bookmarks, while an unbounded call could make thousands of requests.
- 2026-11-27 **The core shows a Collection's items only when they can be places, counts the others (`other_items`), and leaves out a Collection of only others but keeps an empty one.** pubky.app shares the posts folder, and its Collections of Posts are not maps data, while a new empty Collection is the user's own. The 100-item limit counts every item.
- 2026-11-27 **Another user's Collection on a place page counts only items `mayBeMapPlace` takes.** One rule shared with iOS and with the Bookmarks page.
- 2026-11-27 **The Account page keeps only Tags whose target `mayBeMapPlace` takes.** The Tags folder is shared with pubky.app.
- 2026-11-28 **The account refresh keeps which Tag files hold no place Tag and reads at most 2000 unknown files per refresh.** A Tag file's name is a hash of its target and label, so known files need no read, and a heavy pubky.app user's place Tags are reached on later refreshes. A known file is read again when `mayBeMapPlace` judges its target otherwise.
- 2026-11-27 **A Collection has an optional description (up to 500 characters) and a "Title" field, as on pubky.app.** pubky.app shows the description on every Collection card, and the app was dropping descriptions made there.
- 2026-11-26 **A Bookmarked place's point, name and one-line summary are kept on the phone (phone database, or the account cache for homeserver Bookmarks) and never written to the homeserver.** The bookmark spec holds only the link.
- 2026-11-26 **A Bookmarked or Tagged place with no name or point on the phone takes those its open page shows (fill only, never overwrite); names are stored by the core-normalised link.** Bookmarks from another device stayed nameless otherwise, and Bookmarks come back in that spelling.
- 2026-11-27 **A summary taken while Pinakes is unreachable is kept but marked partial, and a page Pinakes answered replaces it; a dropped pin's page marks its district and town as loading at once.** Dropping it left Synonym-blocked Bookmarks with no line, keeping it for good left them degraded, and "Dropped pin" alone would otherwise be kept as the summary.
- 2026-11-26 **On the Bookmarks and Account pages, an entry with a name shows the name alone, not an OSM id; a nameless one shows its core-normalised link in words.** Google Maps, CoMaps and OsmAnd never show OSM ids in lists, and the homeserver may spell the same link differently.
- 2026-11-27 **Of two same-named entries, a row shows its point when it has no summary or the other has the same one.** The summary already tells them apart otherwise.
- 2026-11-30 **The Account page's Tag and Bookmark rows open their place on the map, with the Tag or Bookmark icon in front.** A list of places that does nothing on a tap is a dead end.

## The Bookmarks screen

- 2026-11-25 **The Bookmarks screen opens from the search page, lists from this phone's copy and refreshes from the homeserver when it opens.** Google Maps puts its saved places beside search.
- 2026-11-27 **A Collection opens as its own page (name, full description, its places), kept as state inside the screen, not a navigation destination.** Google Maps, CoMaps and OsmAnd all open a list as its own page, and inline unfolding mixed a Collection's places with the Bookmarks around it.
- 2026-11-28 **The Bookmarks show as one "Bookmarked places" row (count, not-sent count) above the Collections, opening as its own page; the screen title stays "Bookmarks".** pubky.app's collections page has its Bookmarks card first, and inline, 30 Bookmarks pushed every Collection off the screen. Without Bookmarks the row carries a hint and opens nothing.
- 2026-11-27 **A Collection on a place page with no countable places shows no count.** "0 places" contradicts the section the Collection is listed in.
- 2026-11-30 **The Bookmarks screen forgets an open Collection that is gone only once the account's lists are known for this run.** Removing the last Collection or a sign-out left it remembered and able to reopen by itself.
- 2026-11-30 **The screen remembers which take of the account (run of the app plus sign-in count) its open Collection was shown for, and forgets it at once after a sign-out and sign-in in the same run; a Collection on this phone stays.** A page back from the back stack and a screen restored after Android stopped the app look the same, and the same steps must end on the same screen whatever the network's speed. The take is not stored on disk, so a sign-out and sign-in during which Android stops the app waits for the read as a restored screen would.

## Add to collection

- 2026-11-28 **Add to collection lists the Collections under a "New collection" row that opens the form; the form is open from the start only with no Collections.** The always-open form took half a phone screen, and Google Maps, CoMaps, OsmAnd and pubky.app keep it behind one tap.
- 2026-11-30 **Typing in the form, a field taking focus, or a pick of where it goes opens it for good (until Cancel, back or Create).** A form shown only for having no Collections vanished under the finger when the first read returned. (Replaces: the form counts as opened while its text is not empty.)
- 2026-11-28 **With no Collections, the reading bar stands in the "no collections" line's place.** The form then sits in the same place before and after the read.
- 2026-11-30 **Cancel and back move the focus to the New collection row, which can take focus in touch mode; its ripple shows as focused only in keyboard mode.** TalkBack follows the focus, and after a finger tap a focused ripple looked like a press that stuck.

## Web pages: place or not

- 2026-11-27 **A Bookmarked web page that no map link reader reads stays only when Pinakes' card for it is a place; it is dropped on a 404 or a non-place card, and stays when no Pinakes server answers.** pubky.app and other apps share the folder, and a missing service never hides the user's data. At most 100 pages per refresh, 3 at a time; a place answer is kept for the run, a no-place answer for an hour.
- 2026-11-27 **A refresh shows the homeserver's data first and checks web pages after it, and pages with a kept answer do not count toward the 100.** Holding the data behind up to 10 s of checks let it overwrite a change the user made meanwhile, and counting kept answers left page 101 on unchecked forever.
- 2026-11-28 **Tagged web pages share the Bookmarked pages' check (one answer per page, one budget, Bookmarked pages first).** A second budget would double the requests to Pinakes.
- 2026-11-28 **Collection items on web pages that Pinakes knows as no place count as other links; a Collection left with only such pages is hidden unless edited since the last scan. The Collection check has its own 100-page budget per scan.** The core counts other apps' objects the same way, and scans and refreshes run apart.
- 2026-11-28 **All card reads share at most 3 at a time across the account refresh and the Collection reads, and a page is read once while its read runs.** At sign-in both checks ran 3 each against the Pinakes the map also uses, and a page both Bookmarked and collected was fetched twice.
- 2026-11-30 **No-place answers are stored in the account cache for 30 days, and a page answered no place over an hour ago stays hidden while it is asked again; only no-place answers go to disk, and they are cleared at sign-out.** Otherwise such a page showed and went again under the finger on every start; a place answer only shows what the homeserver already gave.
- 2026-11-30 **The no-place answers of a round are written in one transaction when the round ends, outside the answers' lock.** One write per answer took about 4 ms each while other reads waited.

## Naming places from Pinakes

- 2026-11-30 **Homeserver Bookmarks, Tags and Collection items with no name on the phone are named by their Pinakes card: once per start, online, 50 per round, 3 at once.** After a new phone every Bookmark read "OpenStreetMap node N".
- 2026-12-01 **A card read with no answer does not stop the round by itself; 3 in a row, or no answer in the whole round, do. Failed places are asked after the others, the one that failed longest ago first.** Pinakes answers 400 to some links (no scheme, over 2048 bytes), and one such link first kept every later place unnamed. (Replaces: the first failure stops the round.)
- 2026-11-30 **A place Pinakes answered with no name is stored in the account cache and not asked again for 7 days.** A cold start otherwise asked about hundreds of places again, sharing the server list where a 429 cools a server, while a week still lets a name added in OSM through.
- 2026-12-01 **A Collections read that comes while a naming round runs starts no new round when that round finds Pinakes down.** Remembering it re-ran a round after nearly every down sign-in, three more reads that most likely fail; the places are asked first at the next refresh.
- 2026-12-01 **A change of the Pinakes server list, 2 s after the last edit, forgets the no-name answers, asks those places and every web page again, and cancels a round still reading.** A better Pinakes added in Settings should name places and show pages now, not after a week; no-place answers are aged, not forgotten, so a hidden page stays hidden while it is asked.
- 2026-12-01 **A Pinakes list change or a write refused as signed out asks for a refresh that follows a running one (once for several asks); opening the Bookmarks page or tapping refresh on the Account page takes the running refresh's data.** The running refresh read the kept no-place answers, or the session, before the change, so its result hid a page the new list calls a place until a later refresh; a page opened or a tap mid-refresh gets data read just now, and one more read there would only add requests.
