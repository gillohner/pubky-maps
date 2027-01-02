package to.pubky.maps.typed

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.OwnPostTag
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.conditionLifetimeDays
import to.pubky.maps.write.summary

private const val DAY_MS = 86_400_000L

/** What a draft the user sent at [at] says, as a reader of it would read it. */
fun TypedDraft.toContent(at: Long): TypedContent =
    when (this) {
        is TypedDraft.Paid -> {
            TypedContent.Paid(accepted, methods, note, at)
        }

        is TypedDraft.Condition -> {
            TypedContent.Condition(about, state, note, at + conditionLifetimeDays(about) * DAY_MS)
        }

        is TypedDraft.Hazard -> {
            TypedContent.Hazard(type, heading, note, at + type.defaultLifetimeMillis)
        }

        is TypedDraft.Rating -> {
            TypedContent.Rating(rating, text)
        }

        is TypedDraft.Facts -> {
            TypedContent.Facts(tags, note)
        }

        is TypedDraft.Found -> {
            TypedContent.Found(scientificName, vernacularName, count, eventDate, embed, note)
        }
    }

/** The user's ([viewer]) typed posts sent from this phone in this run, as posts about their place. */
fun sentViews(
    own: List<OwnTypedPost>,
    viewer: String,
): List<TypedPostView> =
    own.mapNotNull { post ->
        val uri = post.uri ?: return@mapNotNull null
        TypedPostView(
            uri,
            viewer,
            post.at,
            post.place,
            embed = (post.draft as? TypedDraft.Found)?.embed,
            content = post.draft.toContent(post.at),
        )
    }

/**
 * A place page's typed posts (experimental), for its Typed posts section: what they say grouped by
 * kind ([summary]), the user's own sent ones ([mine], which they can delete with [onDelete] when
 * [canDelete]), whether Nexus is still being read ([loading]) or could not be ([unreachable]).
 */
data class TypedPlaceUi(
    val summary: TypedSummary,
    val mine: List<TypedPostView>,
    val loading: Boolean,
    val unreachable: Boolean,
    /** The sign-in may delete `/pub/maps/v1/posts/` typed posts (false only when the app knows it may not). */
    val canDelete: Boolean,
    val onDelete: (uri: String) -> Unit,
    /** The signed-in viewer's pubky id used when summarizing [summary], or null when signed out. */
    val viewer: String? = null,
    val people: Map<String, PlacePerson> = emptyMap(),
    val follows: Set<String> = emptySet(),
    val onConfirmCondition: ((postUri: String, label: String, currentMine: Set<String>) -> Unit)? = null,
)

/**
 * The open place's typed posts from every source: the app index's about its [links] (spelled as the
 * core stores them, [normalize]), the user's sent ones ([own], about this place already), and Nexus'
 * ([nexus], when it is for these links); minus those being deleted ([deleted]).
 */
fun typedPlaceUi(
    links: Set<String>,
    normalize: (String) -> String,
    index: List<TypedPostView>,
    own: List<OwnTypedPost>,
    deleted: Set<String>,
    nexus: NexusTypedState?,
    viewer: String?,
    now: Long,
    canDelete: Boolean = true,
    follows: Set<String> = emptySet(),
    ownPostTags: List<OwnPostTag>? = null,
    ownKnown: Boolean = ownPostTags != null,
    removedPostTags: Set<Pair<String, String>> = emptySet(),
    onConfirmCondition: ((postUri: String, label: String, currentMine: Set<String>) -> Unit)? = null,
    allowSpeedCameraHazards: Boolean = false,
    allowPoliceHazards: Boolean = false,
    onDelete: (uri: String) -> Unit,
): TypedPlaceUi {
    val fromNexus = nexus?.takeIf { state -> state.links.any { normalize(it) in links } }
    val posts =
        mergeTypedPosts(
            index = postsAbout(index, links, normalize),
            own = viewer?.let { sentViews(own, it) }.orEmpty(),
            nexus = fromNexus?.posts.orEmpty(),
            deleted = deleted,
        )
    return TypedPlaceUi(
        summary =
            summarize(
                posts = posts,
                now = now,
                counts = fromNexus?.counts.orEmpty(),
                confirmationsByPost = fromNexus?.postTags.orEmpty(),
                followedByPost = fromNexus?.followedTags.orEmpty(),
                ownPostTags = ownPostTags,
                ownKnown = ownKnown,
                removedPostTags = removedPostTags,
                follows = follows,
                viewer = viewer,
                allowSpeedCameraHazards = allowSpeedCameraHazards,
                allowPoliceHazards = allowPoliceHazards,
            ),
        mine = if (viewer == null) emptyList() else posts.filter { it.author == viewer },
        loading = fromNexus?.loading == true,
        unreachable = fromNexus?.unreachable == true,
        canDelete = canDelete,
        onDelete = onDelete,
        viewer = viewer,
        people = fromNexus?.people.orEmpty(),
        follows = follows,
        onConfirmCondition = onConfirmCondition,
    )
}

/** A current condition on the map: the newest about [about] at the place [place], where it is. */
data class ConditionDot(
    val place: String,
    val point: GeoPoint,
    val about: String,
    val state: ConditionIs,
)

/**
 * The map's condition dots: for each place and subject the newest condition the app index knows,
 * when it is current at [now] (an expired one is past and gets no dot) and the place's point is known:
 * a `geo:` place's own, else one this phone kept for the place ([points], by the place as the core
 * spells it).
 */
fun conditionDots(
    posts: List<TypedPostView>,
    now: Long,
    points: Map<String, GeoPoint>,
    normalize: (String) -> String,
): List<ConditionDot> =
    posts
        .sortedByDescending { it.createdAt }
        .mapNotNull { post -> (post.content as? TypedContent.Condition)?.let { post to it } }
        .distinctBy { (post, condition) -> normalize(post.parent) to condition.about }
        .filter { (_, condition) -> condition.expiresAt > now }
        .mapNotNull { (post, condition) ->
            val place = normalize(post.parent)
            val point = post.point ?: points[place] ?: return@mapNotNull null
            ConditionDot(place, point, condition.about, condition.state)
        }

/** An active (non-expired) hazard on the map, at the place where it was reported. */
data class HazardDot(
    val place: String,
    val point: GeoPoint,
    val type: HazardKind,
)

/**
 * The map's hazard dots: non-expired hazards from the app index and the user's own sent ones,
 * respecting [allowSpeedCameras] and [allowPolice] from Settings → Local rules for other people's.
 */
fun hazardDots(
    posts: List<TypedPostView>,
    now: Long,
    points: Map<String, GeoPoint>,
    allowSpeedCameras: Boolean = false,
    allowPolice: Boolean = false,
    viewer: String? = null,
    normalize: (String) -> String,
): List<HazardDot> =
    posts
        .sortedByDescending { it.createdAt }
        .mapNotNull { post -> (post.content as? TypedContent.Hazard)?.let { post to it } }
        // The switches govern other people's reports: the user's own ([viewer]'s) stay on the map.
        .filter { (post, hazard) ->
            hazard.expiresAt > now && (post.author == viewer || hazard.type.isAllowed(allowSpeedCameras, allowPolice))
        }.distinctBy { (post, _) -> normalize(post.parent) }
        .mapNotNull { (post, hazard) ->
            val place = normalize(post.parent)
            val point = post.point ?: points[place] ?: return@mapNotNull null
            HazardDot(place, point, hazard.type)
        }

/** One line saying what a typed post says, as the user's own rows say it. */
fun TypedContent.toDraftSummary(): String =
    when (this) {
        is TypedContent.Paid -> {
            TypedDraft.Paid(accepted, methods, note)
        }

        is TypedContent.Condition -> {
            TypedDraft.Condition(about, state, note)
        }

        is TypedContent.Hazard -> {
            TypedDraft.Hazard(type, heading, note)
        }

        is TypedContent.Rating -> {
            TypedDraft.Rating(rating, text)
        }

        is TypedContent.Facts -> {
            TypedDraft.Facts(tags, note)
        }

        is TypedContent.Found -> {
            TypedDraft.Found(
                scientificName,
                vernacularName,
                count,
                eventDate,
                embed,
                note,
                to.pubky.maps.write.FoundWhere.Place,
            )
        }
    }.summary()
