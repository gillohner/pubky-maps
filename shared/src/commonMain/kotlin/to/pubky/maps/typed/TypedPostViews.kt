package to.pubky.maps.typed

import kotlinx.serialization.Serializable
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedKind

/*
 * Reading typed posts (experimental, behind Settings > Experimental's switch): what the app index
 * (homeservers of the user and the people they follow) and the Experimental Nexus list find, each
 * post read from its author's homeserver and checked by the core.
 */

/** What a typed post says, as read and checked by the core. */
@Serializable
sealed interface TypedContent {
    val kind: TypedKind

    /** [at]: when the payment was, epoch ms (the post's own time when it does not say). */
    @Serializable
    data class Paid(
        val accepted: Boolean,
        val methods: List<PaidHow>,
        val note: String? = null,
        val at: Long,
    ) : TypedContent {
        override val kind get() = TypedKind.Paid
    }

    @Serializable
    data class Condition(
        val about: String,
        val state: ConditionIs,
        val note: String? = null,
        /** Epoch ms; after it the condition is past. */
        val expiresAt: Long,
    ) : TypedContent {
        override val kind get() = TypedKind.Condition
    }

    @Serializable
    data class Hazard(
        val type: HazardKind,
        val heading: Int? = null,
        val note: String? = null,
        /** Epoch ms; after it the hazard expires and is hidden. */
        val expiresAt: Long,
    ) : TypedContent {
        override val kind get() = TypedKind.Hazard
    }

    @Serializable
    data class Rating(
        /** 1 to 10 half stars. */
        val rating: Int,
        val text: String? = null,
    ) : TypedContent {
        override val kind get() = TypedKind.Rating
    }

    @Serializable
    data class Facts(
        val tags: Map<String, String>,
        val note: String? = null,
    ) : TypedContent {
        override val kind get() = TypedKind.Facts
    }

    @Serializable
    data class Found(
        val scientificName: String,
        val vernacularName: String? = null,
        val count: Int? = null,
        val eventDate: String? = null,
        val embed: String? = null,
        val note: String? = null,
    ) : TypedContent {
        override val kind get() = TypedKind.Found
    }
}

/**
 * One typed post (its newest version) as read from its author's homeserver. [uri] is its address
 * (`pubky://<author>/pub/{maps|social}/v1/posts/<id>`), by which every source of it is merged.
 */
@Serializable
data class TypedPostView(
    val uri: String,
    val author: String,
    /** When the post was made (its id's time), epoch ms. */
    val createdAt: Long,
    /** The place link it is about, as written. */
    val parent: String,
    /** Optional embedded species link on `found` posts. */
    val embed: String? = null,
    /** Where it is when [parent] is a `geo:` point. */
    val point: GeoPoint? = null,
    val content: TypedContent,
)

/**
 * The core's reads of typed posts. On Android it wraps the UniFFI bindings; tests use a fake. Every
 * function talks to a homeserver and throws [to.pubky.maps.account.CoreFailure].
 */
interface TypedPostReader {
    /** The signed-in user's newest [limit] typed posts, newest first. */
    suspend fun own(limit: Int): List<TypedPostView>

    /** [user]'s newest [limit] typed posts, newest first, from their homeserver. */
    suspend fun of(
        user: String,
        limit: Int,
    ): List<TypedPostView>

    /** The pubkys the signed-in user follows. */
    suspend fun follows(): List<String>

    /** One version at [versionUri] (as Nexus names it), read from its author's homeserver and checked. */
    suspend fun read(versionUri: String): TypedPostView

    /** [link] spelled as the core stores a place (as Tags and typed posts spell it); itself when it is no place link. */
    fun normalize(link: String): String
}
