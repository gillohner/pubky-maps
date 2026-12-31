# Updates

The APK from GitHub releases updates itself from a signed update feed. App-store builds have no
updater; the store updates them. For how releases are built and signed, see
[Development](../development.md#releases).

## What you can do

- Let the app check at start (at most once a day), or turn that off in Settings → About.
- Tap **Check for updates** in Settings → About.
- Install a found update from the map's "Update ready" chip, from the card at the top of
  Settings, or from the dialog.

## How a check works

The APK checks the feed of the channel it was built for:

- when it starts, at most once a day, unless turned off in Settings → About;
- on **Check for updates**.

The feed is signed with Ed25519. The app accepts it only with a valid signature from the key in
`release/update-feed-key.pub`, for its own package and channel, and only for a newer versionCode.

The feed addresses are a server list like every other server (`ServerDefaults.updateFeeds`): any
mirror can serve the same signed files. They are fixed per build and not part of your settings.

## How an update installs

1. The app downloads the APK.
2. It checks the APK's size and SHA-256 against the feed, and its package and versionCode.
3. It checks it again, and hands it to Android's installer.
4. Android installs it only when it is signed with the same release key.

A feed or file that fails a check is never installed. The app says why in plain words; the sizes and
SHA-256 go to the log.

## When something goes wrong

| Situation | The dialog offers |
| --- | --- |
| Another download may work: the download broke off, the server had a problem, the file arrived damaged or changed on its way, or could not be kept on the phone (also when Android cleared it from the cache before the installer opened) | **Try again**, as Google Play does |
| The file is another app or version, the phone has no app installer, or Android has no setting for "Install unknown apps" | **OK** only |
| The update is no longer on the update server (a newer build replaced it) | **Check for updates**, which checks in a dialog and then offers the newer build or says why there is none |
| That check reached no server | **Try again** |
| A later check no longer offers the update | **Install** or **Try again** checks in the dialog, which says why |

**Cancel** on a check dialog closes it. The check still ends, and a found update then waits behind
Settings (the dot, the card), and the map offers it at a later start. All update dialogs scroll their
body when height is short (such as in landscape at 200 % font) so the buttons stay reachable.

## Where a found update shows

"Check for updates" answers in a dialog. The check at start opens no dialog over the map, unless the
app was stopped while you were allowing "Install unknown apps" for an update, which it then offers
again.

- **Map:** "Update ready" in the map's notice chip, the last of its priorities
  ([Map](map.md#notices)): a tap installs it. A swipe to the side puts it away until the app starts
  again. Once installed from the chip, or offered in a dialog (also a cancelled one), that version is
  not offered on the map again; the dot and the card stay while it waits.
- **You and Settings buttons:** the map's **You** button carries a dot (`"You, update ready"` for
  TalkBack), and **You**'s top-bar **Settings** gear carries the dot (`"Settings, update ready"`)
  while a found update waits to be installed.
- **Settings:** opens with a card at the top: the version, its size, the installed version, and
  **Install**.

## A found update across restarts

A found update stays ready after a restart and while no feed server gives a valid answer:

- The app keeps its signed feed file and reads it again at start with the same key and rules.
- While it waits, the app checks the feed at every start, as a newer build can have replaced it.
- It forgets the update once that version is installed, or once a valid feed no longer offers it.
- A check without a valid answer says so under "Check for updates" and leaves the update ready.

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/update/`: `UpdateChecker.kt`, `UpdateFeed.kt`,
  `UpdateState.kt`, `UpdateViews.kt`.
- `androidApp/src/direct/kotlin/to/pubky/maps/android/update/`: the APK download, the Ed25519 check
  and the installer (`direct` flavour only).

## Decisions

[Releases and updates](../decisions/releases-and-updates.md)
