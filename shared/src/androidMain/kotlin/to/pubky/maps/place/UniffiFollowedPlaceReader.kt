package to.pubky.maps.place

import to.pubky.maps.account.mapped
import to.pubky.maps.core.CoreException
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.normalizePlaceUri

/** Reads followed users' public place tags and posts directly from their homeservers via the Rust core. */
class UniffiFollowedPlaceReader(
    private val core: suspend () -> PubkyMapsCore,
) : FollowedPlaceReader {
    override suspend fun follows(): List<String> = mapped { core().listFollows() }

    override suspend fun scanUser(
        user: String,
        maxTags: Int,
        tagsCursor: String?,
        maxPosts: Int,
        budgetMs: Int,
    ): FollowedUserScan =
        mapped {
            val scan =
                core().scanPublicPlaceSocial(
                    user = user,
                    maxTags = maxTags.toUInt(),
                    tagsCursor = tagsCursor,
                    maxPosts = maxPosts.toUInt(),
                    budgetMs = budgetMs.toUInt(),
                )
            FollowedUserScan(
                user = scan.user,
                name = scan.name,
                tags = scan.tags.map { FollowedTagItem(place = it.place, label = it.label, createdAtMs = it.createdAtMs) },
                postTags = scan.postTags.map { FollowedTagItem(place = it.place, label = it.label, createdAtMs = it.createdAtMs) },
                posts =
                    scan.posts.map {
                        FollowedPostItem(
                            id = it.id,
                            uri = it.uri,
                            place = it.place,
                            kind = it.kind,
                            content = it.content,
                            createdAtMs = it.createdAtMs,
                        )
                    },
                tagsNextCursor = scan.tagsNextCursor,
                tagsComplete = scan.tagsComplete,
                postsRangeComplete = scan.postsRangeComplete,
                postsFolderEnded = scan.postsFolderEnded,
                postsOldestMs = scan.postsOldestMs,
            )
        }

    override fun normalizeUri(uri: String): String =
        try {
            normalizePlaceUri(uri)
        } catch (_: CoreException) {
            uri
        }
}
