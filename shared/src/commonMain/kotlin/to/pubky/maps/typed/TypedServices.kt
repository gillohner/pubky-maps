package to.pubky.maps.typed

/**
 * Reading typed posts (experimental): the app index of the user's and their follows' typed posts, and
 * the open place's from the Experimental Nexus list. Both ask nothing while Settings > Experimental's
 * switch is off.
 */
class TypedServices(
    val index: TypedPostIndex,
    val place: PlaceTypedPosts,
)
