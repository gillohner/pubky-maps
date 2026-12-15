# Decisions: releases and updates

Format and how to add one: [README](README.md).

## Builds and signing

- 2026-11-25 **Two product flavours: `direct` (GitHub APK with the updater, `REQUEST_INSTALL_PACKAGES`, FileProvider) and `store` (`.aab`, no updater), not a Gradle flag.** A flavour keeps the updater's code, manifest entries and Bouncy Castle out of the bundle by construction. `storeDebug` is disabled, and unit and screenshot tests run once, on `directDebug`.
- 2026-11-25 **Release builds use R8 minify and shrinkResources, and are signed after Gradle in a job that alone holds the keystore.** No third-party Gradle code ever runs with the key. The update probe builds the same minified release variant, so R8 problems fail CI.
- 2026-11-25 **The release key is a PKCS12 RSA 4096 key valid for 50 years, held only as GitHub environment secrets.** Android installs an update only when it is signed with the same key, so the key must last; only its certificate's SHA-256 is in the repository.
- 2026-11-25 **versionCode = (major×10000 + minor×100 + patch)×10000 + n, where n is the workflow run number for edge and dev (at most 9998) and 9999 for a `v*` release.** Run numbers only grow, a release installs over every edge build of its version, and the next version's edge builds install over the release.
- 2026-11-25 **Release files are named `pubky-maps-<versionName>.apk` and `.aab`, and old files are deleted after the new feed is up.** The previous edge feed then still points at an existing file until the new feed replaces it.
- 2026-11-25 **A build follows the channel it was built for (`update-edge.json`, `update.json`, `update-dev.json`); local builds have no channel and no updater.** Local builds are debug-signed and could not install a release anyway.
- 2026-11-25 **The update probe's builds allow cleartext to 127.0.0.1 only, through the release build type's resources; every other build ships the same HTTPS-only config.** The probe serves its feed and APK on the emulator.

## Edge releases

- 2026-11-26 **An edge run builds main's head as it starts, not its own commit, unless the head is not a descendant or has another `release.yml`.** GitHub cancels a pending run when another is queued, which once published edge from an older commit; building the head keeps the versionCode and the commit growing together.
- 2026-11-26 **Edge's target commit is written last, after the feed, and is the record of edge's live build; a run whose commit edge already has builds nothing.** A tag can fail to move, an empty answer used to skip publishing on a green run, and an identical "update" costs installs and 10-20 min of CI.
- 2026-11-26 **`publish.sh` retries every release edit five times; creates and asset deletes stay single calls.** A single GitHub 502 after the feed was up failed a run with edge's target commit naming the build before; a second try of a finished create or delete fails.
- 2026-11-27 **`publish.sh` only warns when an old release file cannot be deleted or listed.** The feed and `SHA256SUMS` already name the build's files, the install check fetches the APK by exact name, and the next publish removes leftovers.

## The update feed

- 2026-11-25 **The update feed is signed with raw Ed25519 (OpenSSL on the runner) and checked in the app with Bouncy Castle.** Android's own Ed25519 needs API 33 and minSdk is 26, and OpenSSL signs on any runner without extra tools.
- 2026-11-25 **The feed is one file, `{"feed": "<signed JSON as a string>", "signature": "<base64>"}`, not a document plus a `.sig`.** Two files replaced one after the other on the edge release would be out of step for a moment, and the app would report a bad signature.
- 2026-11-25 **Feed fields: format, app, channel, versionCode, versionName, minSdk, published and apk (url, size, sha256); the app requires its own package and channel.** minSdk decides whether a phone can take the update, and matching app and channel stops a feed being replayed across apps or channels.
- 2026-11-25 **The update feeds are fixed per build and not part of the user's settings.** A build's channel is fixed when it is built; only the update probe overrides it, for its own process.

## The updater in the app

- 2026-11-25 **Automatic checks never interrupt with errors; the last-check time is stored only when a server answered.** A refused feed or an unreachable server shows under Settings → About → Check for updates, and an offline start retries at the next start.
- 2026-11-25 **About has two rows, "Check for updates" (status as supporting text) and "Check automatically" (a switch, on by default).** A Material list row with a switch toggles on tap, so one row could not do both.
- 2026-11-28 **A waiting update shows as a card at the top of Settings (version, size, installed version, Install) and a dot on the map's Settings button.** Android's Settings and Google Play put a waiting update first with one button, and About is below the fold on a phone. The card has no dismiss; installing clears it.
- 2026-11-28 **The map's update dot is 10 dp inside a 2 dp ring of the button colour, not Material's 6 dp badge; TalkBack hears "Settings, update ready".** The 6 dp dot was barely visible on the 48 dp map button.
- 2026-12-15 **The check at start offers an update on the map in the notice chip ("Update ready", the last priority; a tap installs), not a dialog; "Check for updates" keeps its dialog. The chip stays until the update is installed from it or offered in a dialog; a swipe puts it away until the app starts again.** A modal dialog at start blocks the map you opened the app for; a chip under the search bar covers nothing and waits behind anything more urgent, so it need not be offered only once, and a swipe that hid a version for good would leave the dot as its only trace. (Replaces: an update in a map snackbar, "Update ready: Pubky Maps <version>", Install, close, offered once per version, 2026-11-28.)
- 2026-11-28 **The update snackbar stays until Install or close is tapped, and a version counts as seen only after Install, close, the manual-check dialog or Install in Settings.** A timed snackbar could time out unseen and count as seen for good; the maintainer asked for "not again for that version".
- 2026-11-28 **A snackbar pushed away by a page or another message does not count as seen, and comes back after 250 ms without any message.** So it never takes the turn of a message that replaced the one on screen.
- 2026-11-28 **The update snackbar waits for a free map: no place page or card, opening link, search, guidance or area picker.** The maintainer asked for "never over navigation or an open place sheet".
- 2026-11-28 **A found update is kept as its signed feed file (SharedPreferences `updates`) and verified again at start with the same rules.** Without it the dot and card vanished after a restart until the next day's check; verifying again also drops it after a key change. (Replaces: in-memory only.)
- 2026-11-28 **A check without a valid answer leaves a found update ready and opens no dialog; only a valid feed replaces or ends it.** The kept feed is still validly signed, and a refused answer is no signed news that the release was withdrawn.
- 2026-11-28 **A kept update not yet offered on the map is offered after a restart.** The rule is once per version, not once per check.
- 2026-11-28 **While a kept update waits, the start-up check runs at every start (when automatic checks are on).** Edge removes older APKs when a newer one is published, so a kept feed can name a file that is gone; it is one small request only while an update waits.
- 2026-11-28 **Install tapped during the start-up check installs the update found before, without waiting.** That build is still validly signed and newer, and its APK is checked against the signed feed.
- 2026-12-01 **A refused update offers Try again only when another download may work (a broken download, a server error, a wrong size or SHA-256, a file not kept), and OK when it would fail the same way; the user sees plain words, the SHA-256 and sizes go to the log.** Google Play and F-Droid offer Retry after a failed download, and the update probe reads the details from the log.
- 2026-12-01 **An update gone from the update server (HTTP 404/410) offers Check for updates and Not now; the check runs in a "Checking for updates" dialog that then offers the newer build or says why there is none.** Edge removes older APKs at every merge, so this is the refusal edge users meet most, and the only other way was three taps deep in Settings.
- 2026-12-01 **Cancel on "Checking for updates" closes the dialog, opens no answer afterwards, and also holds back the map's snackbar for that check; the check itself still ends.** You said you do not want to wait for it, and the start-up check it may share is not lost; the update stays ready in Settings.
- 2026-12-01 **After a check that reached no update server, the button reads "Try again"; Install or Try again on an update a later check no longer offers runs the check in the dialog, which says why.** "Try again" is how a failed network step reads in Google Play and elsewhere in the app, and doing nothing left you without a reason.
