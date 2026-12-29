package to.pubky.maps.place

/**
 * Pure helpers for resolving and displaying a preview card of a place's own website (OSM
 * `website`/`contact:website` or Overture's website) via Pinakes.
 */

private const val MIN_PREVIEW_IMAGE_PX = 100f
private const val MAX_PREVIEW_ASPECT_RATIO = 3.5f

private val GENERIC_IMAGE_EXTENSIONS = listOf(".svg", ".ico")
private val GENERIC_IMAGE_SUBSTRINGS =
    listOf(
        "favicon",
        "apple-touch-icon",
        "touch-icon",
        "mstile",
        "safari-pinned-tab",
        "spacer",
        "tracking",
        "tracker",
    )
private val GENERIC_IMAGE_TOKENS =
    Regex(
        "(^|[/_.-])(logo|brandmark|wordmark|pixel|blank|transparent|placeholder|noimage|no-image|avatar|badge|sprite|1x1|2x2)([/_.-]|$)",
    )

/**
 * The website URL to resolve via Pinakes for [page] when Details comes into view, or null when the
 * place has no website, is an Overture place without a Pubky URI (asks Pinakes nothing), or its
 * main [PlacePageState.card] is already that website.
 */
fun websitePreviewTarget(page: PlacePageState): String? {
    if (page.place.source == PlaceSource.Overture && !page.place.hasPubkyUri) return null
    val url =
        page.osm?.website
            ?: page.place.uri.takeIf { page.place.source == PlaceSource.Overture && httpLink(it) != null }
            ?: return null
    if (httpLink(url) == null) return null
    if (sameWebLink(page.card?.uri, url)) return null
    return url
}

/** Builds a [WebsitePreview] from a Pinakes card, returning null when it has neither text nor a usable image. */
fun websitePreviewFromCard(
    url: String,
    card: PlaceCardInfo,
): WebsitePreview? {
    val cleanUrl = httpLink(url) ?: return null
    val siteName = card.site?.trim()?.ifEmpty { null } ?: webHostName(cleanUrl).ifEmpty { null } ?: return null
    val title =
        card.name
            ?.trim()
            ?.ifEmpty { null }
            ?.takeUnless { it.equals(siteName, ignoreCase = true) }
    val description = card.description?.trim()?.ifEmpty { null }
    val text = description ?: title
    val imageUrl = card.image?.let { photoLink(it) }?.takeUnless(::isLikelyGenericImageUrl)
    if (text == null && imageUrl == null) return null
    return WebsitePreview(
        url = cleanUrl,
        siteName = siteName,
        text = text,
        imageUrl = imageUrl,
        imageCredit = card.credit("image"),
    )
}

/** Clean host name of an `http://` or `https://` [url], stripping a leading `www.` when a label remains. */
internal fun webHostName(url: String): String {
    val afterScheme =
        when {
            url.startsWith("https://", ignoreCase = true) -> url.drop(8)
            url.startsWith("http://", ignoreCase = true) -> url.drop(7)
            else -> url
        }
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    val host =
        if (hostPort.startsWith('[')) {
            val close = hostPort.indexOf(']')
            if (close > 0) hostPort.substring(0, close + 1) else hostPort
        } else {
            hostPort.substringBefore(':')
        }.lowercase()
    return if (host.startsWith("www.")) host.drop(4).ifEmpty { host } else host
}

/** Whether [a] and [b] point to the same web address ignoring `http` vs `https` and trailing slashes. */
internal fun sameWebLink(
    a: String?,
    b: String?,
): Boolean {
    val cleanA = httpLink(a) ?: return false
    val cleanB = httpLink(b) ?: return false
    val displayA = webUrlDisplayText(cleanA)
    val displayB = webUrlDisplayText(cleanB)
    return displayA.isNotEmpty() && displayA.equals(displayB, ignoreCase = true)
}

/**
 * True for URLs that clearly point to a site logo, favicon, vector mark, or tracking pixel rather
 * than a preview photograph.
 */
internal fun isLikelyGenericImageUrl(url: String): Boolean {
    val withoutQuery = url.substringBefore('?').substringBefore('#').lowercase()
    val afterScheme = withoutQuery.substringAfter("://", withoutQuery)
    val urlPath = if ('/' in afterScheme) "/" + afterScheme.substringAfter('/') else ""
    if (GENERIC_IMAGE_EXTENSIONS.any { urlPath.endsWith(it) }) return true
    if (GENERIC_IMAGE_SUBSTRINGS.any { it in urlPath }) return true
    return GENERIC_IMAGE_TOKENS.containsMatchIn(urlPath)
}

/**
 * True when decoded image dimensions indicate a tracking pixel, tiny icon/logo, or extreme banner/strip
 * shape rather than a preview photograph.
 */
internal fun isGenericImageSize(
    widthPx: Float,
    heightPx: Float,
): Boolean {
    if (!widthPx.isFinite() || !heightPx.isFinite() || widthPx <= 0f || heightPx <= 0f) return false
    if (widthPx < MIN_PREVIEW_IMAGE_PX || heightPx < MIN_PREVIEW_IMAGE_PX) return true
    val ratio = maxOf(widthPx / heightPx, heightPx / widthPx)
    return ratio > MAX_PREVIEW_ASPECT_RATIO
}

/** Credit line for a website preview photo shown in the place's photo strip. */
internal fun WebsitePreview.photoCreditText(): String =
    imageCredit?.let { creditText("Photo", it) }
        ?: if (siteName.isBlank()) "Photo" else "Photo: $siteName"

/** Link opened when tapping the website preview photo's credit strip. */
internal fun WebsitePreview.photoCreditLink(): String = imageCredit?.link ?: url

/** TalkBack click label for the website preview photo's credit strip. */
internal fun WebsitePreview.photoCreditLabel(): String = imageCredit?.linkLabel ?: "Open the website"
