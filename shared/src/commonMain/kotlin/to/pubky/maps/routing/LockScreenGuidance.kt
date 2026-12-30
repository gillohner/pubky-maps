package to.pubky.maps.routing

import to.pubky.maps.config.AppSettings

// Pure policy rules for showing active turn-by-turn guidance in the dedicated lock-screen activity
// (`LockedGuidanceActivity`) while keeping `MainActivity` unchanged behind the OS lock screen.

/**
 * Whether `LockedGuidanceActivity` should be launched when the screen turns off:
 * - Settings → Privacy → **Show guidance on the lock screen** is on ([settings]),
 * - pre-arrival guidance is actively running ([directions]),
 * - the background guidance service owns speech and location for this session ([serviceRunning],
 *   i.e. [GuidanceBackground.speechOwned]),
 * - `MainActivity` was in front ([mainInFront]) on the map screen ([onMapDestination]), and
 * - the device has a secure lock screen ([deviceSecure], i.e. `KeyguardManager.isDeviceSecure`).
 */
fun shouldStartLockedGuidance(
    directions: Directions?,
    settings: AppSettings?,
    serviceRunning: Boolean,
    mainInFront: Boolean,
    onMapDestination: Boolean,
    deviceSecure: Boolean,
): Boolean =
    shouldKeepLockedGuidanceOpen(directions, settings, serviceRunning) &&
        mainInFront &&
        onMapDestination &&
        deviceSecure

/**
 * Whether `LockedGuidanceActivity` may start or remain open:
 * Settings → Privacy → **Show guidance on the lock screen** is on ([settings]), guidance is
 * actively running before arrival ([directions]), and the background guidance service owns the
 * session ([serviceRunning]).
 */
fun shouldKeepLockedGuidanceOpen(
    directions: Directions?,
    settings: AppSettings?,
    serviceRunning: Boolean,
): Boolean =
    settings?.guidanceOnLockScreen == true &&
        directions != null &&
        directions.guiding &&
        !directions.hasArrived &&
        serviceRunning

/**
 * Whether `LockedGuidanceActivity` must finish on resume/focus because the phone is unlocked
 * ([interactive] and ![keyguardLocked]). While the screen is still turning off (![interactive]),
 * keyguard may briefly report unlocked during the screen-off transition.
 */
fun shouldFinishOnResumeForUnlock(
    interactive: Boolean,
    keyguardLocked: Boolean,
): Boolean = interactive && !keyguardLocked
