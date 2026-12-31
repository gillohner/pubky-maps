package to.pubky.maps.place

import to.pubky.maps.write.OwnData
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.isOvernightStayPlace

/**
 * The page's place as the user's writes name it: its link, its resolved name (null when unnamed),
 * where it is, whether it is a point of its own, what and where it is in words.
 */
internal val PlacePageState.writeTarget: WriteTarget
    get() = writeTarget(departures = null)

/**
 * The page's place as the user's writes name it, passing loaded [departures] so a street-level
 * stop keeps its vehicle-refined summary.
 */
internal fun PlacePageState.writeTarget(departures: DeparturesState? = null): WriteTarget =
    WriteTarget(
        place.uri,
        resolvedPlaceName(),
        placePagePoint(place, card),
        pointPage = place.source == PlaceSource.Coordinates,
        summary = summary(departures),
        summaryPartial = summaryPartial,
    )

/** Every link of [page]'s place, spelled as the core stores places: the keys of the user's own data about it. */
internal fun ownLinks(
    page: PlacePageState,
    writes: WriteController,
): Set<String> = PlacePageController.placeLinks(page.place, page.card).map(writes::normalize).toSet()

/** The place page's writes: what the user has about [page]'s place (by every link of it) and what they can do. */
internal fun placeWriteActions(
    page: PlacePageState,
    departures: DeparturesState? = null,
    own: OwnData,
    writes: WriteController,
    onWrite: (WriteTarget, WriteIntent) -> Unit,
    typedPosts: Boolean = false,
    onOpenComposer: () -> Unit = {},
    onOpenSleptHere: (() -> Unit)? = null,
): PlaceWriteActions {
    val links = ownLinks(page, writes)
    val ownPlace = own.forPlace(links)
    val target = page.writeTarget(departures)
    val signInToTag = writes.needsSignIn(WriteIntent.Tag)

    fun open(intent: WriteIntent) = if (writes.needsSignIn(intent)) writes.signInFirst(target, intent) else onWrite(target, intent)

    fun openComposer(intent: WriteIntent) = if (writes.needsSignIn(intent)) writes.signInFirst(target, intent) else onOpenComposer()

    fun openSleptHere() =
        if (writes.needsSignIn(WriteIntent.SleptHere)) writes.signInFirst(target, WriteIntent.SleptHere) else onOpenSleptHere?.invoke()
    return PlaceWriteActions(
        own = ownPlace,
        viewer = own.viewer,
        onToggleSave = {
            when {
                ownPlace.isSaved -> writes.unsave(target, links)
                writes.needsSignIn(WriteIntent.Save) -> writes.signInFirst(target, WriteIntent.Save)
                else -> writes.save(target)
            }
        },
        onTag = { if (signInToTag) writes.signInFirst(target, WriteIntent.Tag) },
        signInToTag = signInToTag,
        onToggleTag = { label ->
            when {
                writes.needsSignIn(WriteIntent.Tag) -> {
                    writes.signInFirst(target, WriteIntent.Tag, tagLabel = label)
                }

                ownPlace.labels?.contains(label) == true || (ownPlace.labels == null && page.tags.any { it.label == label && it.mine }) -> {
                    writes.untag(target, links, label)
                }

                else -> {
                    writes.tag(target, label)
                }
            }
        },
        onPost = { openComposer(WriteIntent.Post) },
        onPhoto = { openComposer(WriteIntent.Photo) },
        onAddToList = { open(WriteIntent.AddToList) },
        waiting = own.offline,
        busy = own.busy,
        onTypedPost = if (typedPosts) ({ open(WriteIntent.TypedPost) }) else null,
        onAddLink = if (typedPosts) ({ open(WriteIntent.AddLink) }) else null,
        onSleptHere = if (page.isOvernightStayPlace() && onOpenSleptHere != null) ({ openSleptHere() }) else null,
        ownPostsDeleted = own.deletedPosts,
    )
}
