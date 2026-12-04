package to.pubky.maps.typed

import kotlinx.serialization.Serializable
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.ConditionAbout
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.EntranceIs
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
        val how: PaidHow,
        val at: Long,
    ) : TypedContent {
        override val kind get() = TypedKind.Paid
    }

    @Serializable
    data class Condition(
        val about: ConditionAbout,
        val state: ConditionIs,
        val note: String?,
        /** Epoch ms; after it the condition is past. */
        val expiresAt: Long,
    ) : TypedContent {
        override val kind get() = TypedKind.Condition
    }

    @Serializable
    data class Review(
        val rating: Int,
        val text: String?,
    ) : TypedContent {
        override val kind get() = TypedKind.Review
    }

    @Serializable
    data class Access(
        val entrance: EntranceIs?,
        val toilet: Boolean?,
        val note: String?,
    ) : TypedContent {
        override val kind get() = TypedKind.Access
    }

    @Serializable
    data class Found(
        val taxon: String,
        val common: String?,
        val count: Int?,
    ) : TypedContent {
        override val kind get() = TypedKind.Found
    }
}

/**
 * One typed post (its newest version) as read from its author's homeserver. [uri] is its address
 * (`pubky://<author>/pub/maps/v1/posts/<id>`), by which every source of it is merged.
 */
@Serializable
data class TypedPostView(
    val uri: String,
    val author: String,
    /** When the post was made (its id's time), epoch ms. */
    val createdAt: Long,
    /** The place link it is about, as written. */
    val parent: String,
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
