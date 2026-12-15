// `downloadDependencies` fetches the libraries of the configurations CI's Gradle runs resolve, picked
// by kind (isResolvedByCi): the build job's check, the release builds and the emulator benchmarks'
// test runs (android.yml, baseline-profile.yml). The root build.gradle.kts applies this script to
// every project; scripts/ci/download-dependencies-check.py applies it to a fixture build.
//
// Maven Central answers GitHub's runners with 429 at times; in a step of its own the download is
// tried again after a pause, where a 429 inside `check` or an emulator test failed the job. The
// emulator tests resolve the benchmark's tested app (`*TestedApks`) only when they run, so without
// this the build job's Gradle cache never held its libraries. Kotlin/Native and metadata
// configurations are left out: no CI job builds for iOS.
//
// A `*TestedApks` configuration has no Kotlin platform attribute, so its graph picks the desktop
// variants of the Kotlin Multiplatform libraries (runtime-desktop, maplibre-compose-jvm). The test
// run reads that graph's metadata but takes only the app's APK from it, so only the graph is
// resolved here: its desktop jars are not downloaded, which no build uses.
tasks.register("downloadDependencies") {
    description = "Downloads the libraries that CI's builds and emulator tests resolve."
    val selected = configurations.filter { it.isCanBeResolved && isResolvedByCi(it.name) }
    val graphs = selected.map { it.name to it.incoming.resolutionResult.rootComponent }
    val files =
        selected.filter { downloadsFiles(it.name) }.map { conf ->
            conf.incoming
                .artifactView {
                    componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                }.artifacts.resolvedArtifacts
        }
    doLast {
        val failures = graphs.flatMap { (name, root) -> unresolvedIn(root.get()).map { (lib, why) -> "$name: $lib" to why } }
        if (failures.isNotEmpty()) throw GradleException(failureReport(failures))
        // Each throws when a file could not be downloaded, with the server's answer among its causes.
        files.forEach { it.get() }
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

fun downloadsFiles(name: String): Boolean = !name.endsWith("TestedApks")

fun unresolvedIn(root: org.gradle.api.artifacts.result.ResolvedComponentResult): List<Pair<String, Throwable>> {
    val seen = HashSet<org.gradle.api.artifacts.component.ComponentIdentifier>()
    val queue = ArrayDeque(listOf(root))
    val missing = mutableListOf<Pair<String, Throwable>>()
    while (queue.isNotEmpty()) {
        val component = queue.removeFirst()
        if (!seen.add(component.id)) continue
        component.dependencies.forEach { dependency ->
            when (dependency) {
                is org.gradle.api.artifacts.result.ResolvedDependencyResult -> queue.add(dependency.selected)
                is org.gradle.api.artifacts.result.UnresolvedDependencyResult ->
                    missing += dependency.attempted.displayName to dependency.failure
            }
        }
    }
    return missing
}

// Gradle's own message for a library it could not resolve is "Could not resolve <library>", the
// reason only in its causes. After one request to a repository fails (a 429 that stays after Gradle's
// own tries), Gradle asks that repository nothing more in the build: every later library the cache
// lacks fails with "Repository ... is disabled due to earlier error below", around the same first
// error. So the report names each first error once, with the libraries that failed on it.
fun failureReport(failures: List<Pair<String, Throwable>>): String {
    val byReason = failures.groupBy({ reasonOf(it.second) }, { it.first })
    val disabled = failures.any { (_, why) -> causesOf(why).any { it.contains(" is disabled due to earlier error") } }
    return buildString {
        append("Could not resolve ${failures.map { it.first.substringAfter(": ") }.distinct().size} libraries.")
        byReason.forEach { (reason, libraries) ->
            append("\n\n").append(reason).append('\n')
            libraries.distinct().forEach { append("  ").append(it).append('\n') }
        }
        if (disabled) {
            append(
                "\nAfter that error Gradle asked the repository nothing more in this build, so each library " +
                    "the Gradle cache lacks failed with it.",
            )
        }
    }.trimEnd()
}

fun causesOf(failure: Throwable): List<String> = generateSequence(failure) { it.cause }.mapNotNull { it.message }.toList()

// The causes from the request on ("Could not GET '<url>'. Received status code 429 from server: Too
// Many Requests", or a TLS or connection error under the request), without the wrapping "Could not
// resolve" and "is disabled" messages; a failure with no request (a library no repository has, an
// offline build) gives its own message.
fun reasonOf(failure: Throwable): String {
    val causes = causesOf(failure)
    val request = causes.indexOfFirst { it.startsWith("Could not GET '") || it.startsWith("Could not HEAD '") }
    val own =
        causes.drop(maxOf(request, 0)).filterNot {
            it.startsWith("Could not resolve ") || it.contains(" is disabled due to earlier error") ||
                it.startsWith("Could not get resource ")
        }
    return own.distinct().joinToString(" ").ifEmpty { causes.lastOrNull() ?: failure.toString() }
}
