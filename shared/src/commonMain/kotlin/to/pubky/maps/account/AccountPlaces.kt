package to.pubky.maps.account

import to.pubky.maps.place.PlaceRef
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.placeText
import to.pubky.maps.write.savedPagePoint

/**
 * How the account page names a place: the name the app stored for it ([names], keyed as [normalize]
 * spells places), else its link in words. [place] is spelled as the homeserver has it, which another
 * app may have written differently (`http://`, no `www.`, a trailing `/`).
 */
fun accountPlaceLabel(
    place: String,
    names: Map<String, String>,
    normalize: (String) -> String,
): String {
    val key = normalize(place)
    return names[key] ?: placeText(key)
}

/**
 * What an account-page row opens: [place] spelled as the app keeps places ([normalize]), and its own
 * point page when it was bookmarked or put in a collection from one ([savedPagePoint]), as the Bookmarks page opens
 * it; null for any other place, which is read as its link is.
 */
internal fun accountRowTarget(
    place: String,
    own: OwnData,
    normalize: (String) -> String,
): Pair<String, PlaceRef?> {
    val key = normalize(place)
    return key to savedPagePoint(key, own.names[key], own)
}
