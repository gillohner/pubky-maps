package to.pubky.maps.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One look: the app's Kotlin takes its colours and corner radii from the theme. A colour literal
 * (`Color(0x…)`, or Android's `Color.argb(…)`, `Color.rgb(…)`, `Color.parseColor(…)`) is only in
 * `ui/Theme.kt` (the scheme) and `ui/MapColors.kt` (what the map draws), and a
 * `RoundedCornerShape(…)` only in `ui/Theme.kt`, which the screens reach through
 * `MaterialTheme.shapes`, `SheetShape` and `pillShape`. `Color.White`, `Color.Black` and
 * `Color.Transparent` are not literals of the app's own. The XML resources (the launcher icon's
 * background, the window's background before the first frame) are outside this check. Production
 * code enters the theme only through `AppTheme` (`App.kt`), so no screen bypasses Settings > Theme
 * with `PubkyMapsTheme(...)` or `isSystemInDarkTheme()`.
 */
class ThemeLiteralsTest {
    /** The repository's root: the test runs in the module's folder. */
    private val root: File =
        generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }

    /** The app's own Kotlin, without its tests. */
    private fun appSources(): List<File> =
        listOf("shared/src", "androidApp/src")
            .flatMap { File(root, it).listFiles().orEmpty().toList() }
            .filter { it.isDirectory && !it.name.contains("test", ignoreCase = true) }
            .flatMap { sourceSet -> sourceSet.walkTopDown().filter { it.isFile && it.extension == "kt" } }

    private fun File.inUi() = invariantSeparatorsPath.contains("/to/pubky/maps/ui/")

    private fun File.isThemeOwner() = invariantSeparatorsPath.endsWith("/to/pubky/maps/App.kt") || (inUi() && name == "Theme.kt")

    @Test
    fun theCheckReadsTheAppsSources() {
        val names = appSources().map { it.name }
        assertTrue(names.size > 200, "only ${names.size} Kotlin files found under $root")
        for (name in listOf("Theme.kt", "MapColors.kt", "MapScreen.kt", "MainActivity.kt", "AssistiveService.android.kt", "App.kt")) {
            assertTrue(name in names, "$name is not among the files read")
        }
        assertTrue(appSources().any { it.isThemeOwner() && it.name == "App.kt" }, "App.kt path check matched nothing")
        assertTrue(appSources().any { it.isThemeOwner() && it.name == "Theme.kt" }, "Theme.kt path check matched nothing")
    }

    @Test
    fun aColourLiteralIsOnlyInTheThemeAndTheMapsColours() {
        val allowed = setOf("Theme.kt", "MapColors.kt")
        val found = appSources().filter { !(it.inUi() && it.name in allowed) }.flatMap { file -> COLOURS.flatMap { literals(file, it) } }
        assertEquals(emptyList(), found, "colour literals outside ui/Theme.kt and ui/MapColors.kt")
    }

    @Test
    fun aCornerShapeIsOnlyMadeInTheTheme() {
        val found = appSources().filter { !(it.inUi() && it.name == "Theme.kt") }.flatMap { literals(it, CORNERS) }
        assertEquals(
            emptyList(),
            found,
            "RoundedCornerShape( outside ui/Theme.kt: use MaterialTheme.shapes, SheetShape, pillShape or CircleShape",
        )
    }

    @Test
    fun themeEntryPointsStayInAppThemeAndTheme() {
        val found =
            appSources()
                .filterNot { it.isThemeOwner() }
                .flatMap { file -> themeBypasses(file.relativeTo(root).invariantSeparatorsPath, file.readText()) }
        assertEquals(
            emptyList(),
            found,
            "PubkyMapsTheme( or isSystemInDarkTheme( outside App.kt/Theme.kt: route production UI through AppTheme",
        )
    }

    @Test
    fun theCheckFindsALiteralInCodeAndLeavesCommentsAlone() {
        val lines =
            listOf(
                "val pin = Color(0xFFD93025)",
                "// was Color(0xFF000000) before",
                " * a RoundedCornerShape(8.dp) in a doc comment",
                "shape = RoundedCornerShape(topStart = 16.dp)",
                "color = MaterialTheme.colorScheme.primary",
                "private val SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)",
                "statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)",
            )
        assertEquals(
            listOf("Sample.kt:1: val pin = Color(0xFFD93025)", "Sample.kt:6: private val SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)"),
            COLOURS.flatMap { literals("Sample.kt", lines, it) },
        )
        assertEquals(listOf("Sample.kt:4: shape = RoundedCornerShape(topStart = 16.dp)"), literals("Sample.kt", lines, CORNERS))

        val themeSample =
            """
            |// PubkyMapsTheme { Ignored() }
            |/*
            |PubkyMapsTheme { IgnoredBlock() }
            |*/
            |val inlineComment = 1 // isSystemInDarkTheme()
            |val inString = "PubkyMapsTheme {}"
            |*/ PubkyMapsTheme { AfterBlockComment() }
            |PubkyMapsTheme
            |{ MultiLine() }
            |val dark = isSystemInDarkTheme()
            |PubkyMapsTheme /* comment */ { Spaced() }
            """.trimMargin()
        assertEquals(
            listOf(
                "Sample.kt:7: PubkyMapsTheme {",
                "Sample.kt:8: PubkyMapsTheme {",
                "Sample.kt:10: isSystemInDarkTheme(",
                "Sample.kt:11: PubkyMapsTheme {",
            ),
            themeBypasses("Sample.kt", themeSample),
        )
    }

    private fun literals(
        file: File,
        what: String,
    ) = literals(file.relativeTo(root).invariantSeparatorsPath, file.readLines(), what)

    /** "file:line: text" of each code line (not a comment's) that holds [what]. */
    private fun literals(
        name: String,
        lines: List<String>,
        what: String,
    ): List<String> =
        lines.withIndex().mapNotNull { (index, line) ->
            val code = line.trim()
            val comment = code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")
            if (!comment && what in code) "$name:${index + 1}: $code" else null
        }

    /** "file:line: match" for each non-comment, non-string theme bypass call in [source]. */
    private fun themeBypasses(
        name: String,
        source: String,
    ): List<String> {
        val code = stripCommentsAndStrings(source)
        return THEME_BYPASS_PATTERN
            .findAll(code)
            .map { match ->
                val line = code.take(match.range.first).count { it == '\n' } + 1
                "$name:$line: ${match.value.replace(WHITESPACE, " ")}"
            }.toList()
    }

    /**
     * Replaces Kotlin comments (`//`, nested `/* ... */`) and string literals (`"..."`, `"""..."""`)
     * with spaces while preserving newlines so match offsets keep exact 1-based line numbers.
     */
    private fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var blockDepth = 0
        while (i < source.length) {
            if (blockDepth > 0) {
                when {
                    source.startsWith("/*", i) -> {
                        blockDepth++
                        out.append("  ")
                        i += 2
                    }

                    source.startsWith("*/", i) -> {
                        blockDepth--
                        out.append("  ")
                        i += 2
                    }

                    else -> {
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                }
                continue
            }
            when {
                source.startsWith("//", i) -> {
                    while (i < source.length && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }

                source.startsWith("/*", i) -> {
                    blockDepth = 1
                    out.append("  ")
                    i += 2
                }

                source.startsWith("\"\"\"", i) -> {
                    out.append("   ")
                    i += 3
                    while (i < source.length && !source.startsWith("\"\"\"", i)) {
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                    if (source.startsWith("\"\"\"", i)) {
                        out.append("   ")
                        i += 3
                    }
                }

                source[i] == '"' -> {
                    out.append(' ')
                    i++
                    while (i < source.length && source[i] != '"' && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < source.length) {
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(' ')
                            i++
                        }
                    }
                    if (i < source.length && source[i] == '"') {
                        out.append(' ')
                        i++
                    }
                }

                else -> {
                    out.append(source[i])
                    i++
                }
            }
        }
        return out.toString()
    }

    private companion object {
        val COLOURS = listOf("Color(0x", "Color.argb(", "Color.rgb(", "Color.parseColor(")
        const val CORNERS = "RoundedCornerShape("
        val THEME_BYPASS_PATTERN = Regex("""\b(?:PubkyMapsTheme\s*[({]|isSystemInDarkTheme\s*\()""")
        val WHITESPACE = Regex("""\s+""")
    }
}
