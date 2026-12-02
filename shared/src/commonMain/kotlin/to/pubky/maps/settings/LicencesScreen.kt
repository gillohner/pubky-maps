package to.pubky.maps.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.entity.License
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import com.mikepenz.aboutlibraries.ui.compose.style.ContrastLevel
import com.mikepenz.aboutlibraries.ui.compose.style.LibrariesStyle
import com.mikepenz.aboutlibraries.ui.compose.util.author
import com.mikepenz.aboutlibraries.ui.compose.variant.LibrariesDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import to.pubky.maps.ui.AppIcons
import kotlin.math.max

/** Reads the licence list with [loadLicences] off the main thread, then shows [LicencesScreen]. */
@Composable
fun LicencesRoute(
    loadLicences: suspend () -> String,
    onBack: () -> Unit,
) {
    val libraries by produceState<Libs?>(initialValue = null, loadLicences) {
        // A missing or unreadable list shows an empty screen instead of crashing the app.
        val json = runCatching { loadLicences() }.getOrDefault("")
        value = withContext(Dispatchers.Default) { parseLicences(json) }
    }
    LicencesScreen(libraries = libraries, onBack = onBack)
}

/** The AboutLibraries list in [json]; an empty list when it cannot be read. */
fun parseLicences(json: String): Libs = Libs.Builder().withJson(json).build()

/**
 * One AboutLibraries document from several (the Gradle libraries and the Rust crates of the core):
 * their libraries one after the other, their licences together. A document that cannot be read is
 * left out.
 */
fun mergeLicenceLists(vararg documents: String): String {
    val libraries = mutableListOf<JsonElement>()
    val licences = mutableMapOf<String, JsonElement>()
    for (document in documents) {
        val parsed = runCatching { Json.parseToJsonElement(document).jsonObject }.getOrNull() ?: continue
        (parsed["libraries"] as? JsonArray)?.let { libraries.addAll(it) }
        (parsed["licenses"] as? JsonObject)?.let { licences.putAll(it) }
    }
    return JsonObject(mapOf("libraries" to JsonArray(libraries), "licenses" to JsonObject(licences))).toString()
}

/**
 * Every library bundled in the app, with its licences; a tap on a library shows its links (source
 * code, website, sponsor, licence) under it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicencesScreen(
    libraries: Libs?,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Open-source licences") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        // The list's website and licence chips open links through LocalUriHandler; without an app
        // that can open them (no browser) that would throw and crash the app.
        val uriHandler = LocalUriHandler.current
        val safeUriHandler = remember(uriHandler) { SafeUriHandler(uriHandler) }
        // The licence text of a licence without a web page opens in the list's own dialog.
        var licenceShown by remember { mutableStateOf<Library?>(null) }
        CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
            LibrariesContainer(
                libraries = libraries,
                dialogLibrary = licenceShown,
                sheetLibrary = null,
                onDialogLibraryChange = { licenceShown = it },
                onSheetLibraryChange = {},
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding,
                libraryRow = { _, library, expanded, toggle, style ->
                    LicenceRow(library, expanded, toggle, style, onLicenceText = { licenceShown = it })
                },
            )
        }
    }
}

/** Opens links like [delegate] and does nothing when no app can open them. */
private class SafeUriHandler(
    private val delegate: UriHandler,
) : UriHandler {
    override fun openUri(uri: String) {
        runCatching { delegate.openUri(uri) }
    }
}

/**
 * One library in the list, in AboutLibraries' colours, text styles and paddings and laid out like its
 * own (Traditional) row, except that nothing is cut: its name, author and licences wrap, the version
 * stays beside a name that fits on one line beside it and goes under it otherwise ([NameAndVersion]),
 * and a tap shows its links as Material buttons that wrap onto more lines ([LicenceLinks]). TalkBack
 * hears whether the links are shown (Expanded or Collapsed) and what a tap does (Show links or Hide links).
 * AboutLibraries' row keeps a name to one line beside the version and its links to one row, so at
 * Android's largest font they end in "…" after a few letters, and a long name does at every font size.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LazyItemScope.LicenceRow(
    library: Library,
    expanded: Boolean,
    onToggle: () -> Unit,
    style: LibrariesStyle,
    onLicenceText: (Library) -> Unit,
) {
    val colors = style.colors
    val onBackground = colors.rowOnBackground.takeOrElse { MaterialTheme.colorScheme.onSurface }
    val subtle = colors.rowSubtleContent.takeOrElse { onBackground.copy(alpha = 0.6f) }
    val background by animateColorAsState(
        if (expanded) {
            colors.rowExpandedBackground.takeOrElse {
                Color.Transparent
            }
        } else {
            colors.rowBackground.takeOrElse { Color.Transparent }
        },
        animationSpec = tween(durationMillis = 200),
        label = "licenceRowBackground",
    )
    Column(Modifier.animateItem().fillMaxWidth().drawBehind { drawRect(background) }) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = if (expanded) "Hide links" else "Show links", onClick = onToggle)
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .padding(style.padding.rowPaddingFor(LibrariesDensity.Cozy)),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            NameAndVersion(
                name = { BasicText(library.name, style = style.textStyles.nameTextStyle.copy(color = onBackground)) },
                version =
                    library.artifactVersion?.takeIf { it.isNotBlank() }?.let { version ->
                        {
                            BasicText(
                                version,
                                style = style.textStyles.versionTextStyle.copy(color = subtle, fontFamily = FontFamily.Monospace),
                            )
                        }
                    },
                gap = style.dimensions.rowElementSpacing,
            )
            library.author.takeIf { it.isNotBlank() }?.let {
                BasicText(it, style = style.textStyles.authorTextStyle.copy(color = subtle))
            }
            if (library.licenses.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val firstHue = hueOf(library.licenses.first(), style)
                    library.licenses.forEach { LicenceBadge(it, firstHue, style, onBackground) }
                }
            }
        }
        // AboutLibraries' own unfolding: no bounce, a little slower than the default.
        val unfold = spring<IntSize>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        AnimatedVisibility(visible = expanded, enter = expandVertically(unfold), exit = shrinkVertically(unfold)) {
            LicenceLinks(library, style, onLicenceText)
        }
    }
}

/**
 * [name] with [version] at the end of its first line while the name fits there on one line, as
 * AboutLibraries places them; a longer name takes the whole width and the version goes under it.
 */
@Composable
private fun NameAndVersion(
    name: @Composable () -> Unit,
    version: (@Composable () -> Unit)?,
    gap: Dp,
) {
    Layout(contents = listOf(name, version ?: {})) { (nameMeasurables, versionMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val nameMeasurable = nameMeasurables.first()
        val versionPlaceable = versionMeasurables.firstOrNull()?.measure(loose)
        if (versionPlaceable == null) {
            val namePlaceable = nameMeasurable.measure(loose)
            return@Layout layout(width, namePlaceable.height) { namePlaceable.placeRelative(0, 0) }
        }
        val room = width - versionPlaceable.width - gap.roundToPx()
        if (room > 0 && nameMeasurable.maxIntrinsicWidth(Constraints.Infinity) <= room) {
            val namePlaceable = nameMeasurable.measure(loose.copy(maxWidth = room))
            layout(width, max(namePlaceable.height, versionPlaceable.height)) {
                namePlaceable.placeRelative(0, 0)
                versionPlaceable.placeRelative(width - versionPlaceable.width, 0)
            }
        } else {
            val namePlaceable = nameMeasurable.measure(loose)
            layout(width, namePlaceable.height + versionPlaceable.height) {
                namePlaceable.placeRelative(0, 0)
                versionPlaceable.placeRelative(0, namePlaceable.height)
            }
        }
    }
}

/**
 * A licence's name in a pill tinted by its kind ([fallbackHue], the library's first licence's, when
 * its own has none), as AboutLibraries draws it, with its edge in high contrast. A long name wraps,
 * and its badge keeps the corners of a one-line pill: rounded as a whole, a badge of several lines
 * would cut off the first and last letters.
 */
@Composable
private fun LicenceBadge(
    licence: License,
    fallbackHue: Color?,
    style: LibrariesStyle,
    onBackground: Color,
) {
    val colors = style.colors
    val hue = hueOf(licence, style) ?: fallbackHue
    val highContrast = colors.contrastLevel == ContrastLevel.High
    val container =
        colors.licenseBadgeContainer.takeOrElse {
            (hue ?: colors.actionFilledContainer.takeOrElse { onBackground }).copy(alpha = if (highContrast) 0.22f else 0.15f)
        }
    val content = colors.licenseBadgeContent.takeOrElse { hue ?: colors.actionFilledContent.takeOrElse { onBackground } }
    val textStyle = style.textStyles.licenseTextStyle.copy(color = content)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Rounded as a one-line pill whether the name wraps or not, measured before the first frame: a
    // shape set once the text is laid out would draw a wrapped badge's first frame rounded as a whole.
    // On one line this is the 50 % pill AboutLibraries' style has, set here instead of read from it.
    val shape =
        remember(licence.name, textStyle, measurer, density) {
            val oneLine =
                with(density) {
                    measurer
                        .measure(licence.name, textStyle, maxLines = 1)
                        .size.height
                        .toDp()
                }
            RoundedCornerShape((oneLine + BADGE_PADDING * 2) / 2)
        }
    Box(
        Modifier
            .clip(shape)
            .background(container)
            .then(if (highContrast) Modifier.border(1.dp, content.copy(alpha = 0.5f), shape) else Modifier)
            .padding(horizontal = 10.dp, vertical = BADGE_PADDING),
    ) {
        BasicText(licence.name, style = textStyle)
    }
}

/** The space above and below a licence badge's name. */
private val BADGE_PADDING = 3.dp

/** The tint AboutLibraries gives [licence]'s kind, by its SPDX id or else its name; null when it has none. */
private fun hueOf(
    licence: License,
    style: LibrariesStyle,
): Color? = licence.spdxId?.let { style.colors.licenseHueResolver.colorFor(it) } ?: style.colors.licenseHueResolver.colorFor(licence.name)

/**
 * The links a tapped library shows: its source code, website and sponsor page where it has them, and
 * its licence (its text in a dialog when the list carries it, which works offline, else its web
 * page). A library under several licences gets one button per licence, named as its badge. They wrap
 * onto more lines when they do not fit on one. TalkBack hears each with the library's name ("Source
 * code of pubky"): it reaches them after the row, and the words alone could belong to any library.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LicenceLinks(
    library: Library,
    style: LibrariesStyle,
    onLicenceText: (Library) -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val name = library.name
    FlowRow(
        modifier = Modifier.padding(style.padding.inlineActionsPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        library.scm
            ?.url
            ?.takeIf { it.isNotBlank() }
            ?.let { LinkButton("Source code", "Source code of $name") { uriHandler.openUri(it) } }
        library.website?.takeIf { it.isNotBlank() }?.let { LinkButton("Website", "Website of $name") { uriHandler.openUri(it) } }
        library.funding.firstOrNull()?.url?.takeIf { it.isNotBlank() }?.let {
            LinkButton("Sponsor", "Sponsor $name") { uriHandler.openUri(it) }
        }
        val licences = library.licenses
        for (licence in licences) {
            val url = licence.url?.takeIf { it.isNotBlank() }
            val open = {
                // AboutLibraries' dialog shows every licence text of the library it gets, so it gets
                // one holding this licence alone.
                if (!licence.licenseContent.isNullOrBlank() || url == null) {
                    onLicenceText(library.copy(licenses = setOf(licence)))
                } else {
                    uriHandler.openUri(url)
                }
            }
            if (licences.size == 1) {
                LinkButton("Licence", "Licence of $name", filled = true, onClick = open)
            } else {
                LinkButton(licence.name, "${licence.name}, licence of $name", filled = true, onClick = open)
            }
        }
    }
}

/** One of [LicenceLinks]' buttons, showing [label] and read by TalkBack as [spoken]. */
@Composable
private fun LinkButton(
    label: String,
    spoken: String,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val modifier = Modifier.semantics { contentDescription = spoken }
    if (filled) {
        Button(onClick = onClick, modifier = modifier) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
    }
}
