plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.aboutlibraries.android) apply false
    alias(libs.plugins.sqldelight) apply false
}

val ktlintVersion =
    libs.versions.ktlint.cli
        .get()

subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    extensions.configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        version.set(ktlintVersion)
        filter {
            exclude { it.file.path.contains("/build/") }
        }
    }
    // ktlint's lint and format tasks keep the absolute path of every file they read, and on their next
    // run read again each such file that exists. From the build cache, those paths name the checkout
    // that stored the entry: with two checkouts of this repository on one machine (sharing
    // ~/.gradle/caches/build-cache-1), a check then fails on the other checkout's half-written files,
    // and a format served from the cache leaves this checkout's files unformatted. Both tasks are
    // quick (they re-read only changed files between runs), so they are never taken from the cache.
    tasks.withType<org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask>().configureEach {
        outputs.doNotCacheIf("ktlint's results name the files of the checkout that stored them") { true }
    }
    // A warning in the app's own code fails the build (a deprecated call, a check that is always
    // true), so none piles up unseen; test code is left out, its warnings fail nothing.
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
        if (!name.contains("Test")) compilerOptions.allWarningsAsErrors.set(true)
    }
}

// `downloadDependencies` fetches, in every project, the libraries of the configurations CI's Gradle
// runs resolve, picked by kind (isResolvedByCi): the build job's check, the release builds and the
// emulator benchmarks' test runs (android.yml, baseline-profile.yml). Maven Central answers GitHub's runners with 429 at times; in a step of its
// own the download is tried again after a pause, where a 429 inside `check` or an emulator test
// failed the job. The emulator tests resolve the benchmark's tested app (`*TestedApks`) only when
// they run, so without this the build job's Gradle cache never held its libraries. Kotlin/Native
// and metadata configurations are left out: no CI job builds for iOS.
allprojects {
    tasks.register("downloadDependencies") {
        description = "Downloads the libraries that CI's builds and emulator tests resolve."
        val selected = configurations.filter { it.isCanBeResolved && isResolvedByCi(it.name) }
        val graphs = selected.map { it.name to it.incoming.resolutionResult.rootComponent }
        val files =
            selected.map { conf ->
                conf.incoming
                    .artifactView {
                        componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                    }.artifacts.resolvedArtifacts
            }
        doLast {
            val missing = graphs.flatMap { (name, root) -> unresolvedIn(root.get()).map { "$name: $it" } }
            if (missing.isNotEmpty()) {
                throw GradleException("Could not resolve:\n" + missing.distinct().joinToString("\n"))
            }
            // Each throws when a file could not be downloaded.
            files.forEach { it.get() }
        }
    }
}

fun isResolvedByCi(name: String): Boolean {
    val kind =
        name.endsWith("Classpath") ||
            name.endsWith("TestedApks") ||
            name == "androidLintTool" ||
            name.startsWith("ktlint") ||
            name.startsWith("unified-test-platform")
    val leftOut =
        listOf("ios", "apple", "native", "Metadata", "swiftExport", "kotlinAbiValidation", "composeMapping")
            .any { name.contains(it, ignoreCase = true) }
    return kind && !leftOut
}

fun unresolvedIn(root: org.gradle.api.artifacts.result.ResolvedComponentResult): List<String> {
    val seen = HashSet<org.gradle.api.artifacts.component.ComponentIdentifier>()
    val queue = ArrayDeque(listOf(root))
    val missing = mutableListOf<String>()
    while (queue.isNotEmpty()) {
        val component = queue.removeFirst()
        if (!seen.add(component.id)) continue
        component.dependencies.forEach { dependency ->
            when (dependency) {
                is org.gradle.api.artifacts.result.ResolvedDependencyResult -> queue.add(dependency.selected)
                is org.gradle.api.artifacts.result.UnresolvedDependencyResult ->
                    missing += "${dependency.attempted.displayName}: ${dependency.failure.message}"
            }
        }
    }
    return missing
}
