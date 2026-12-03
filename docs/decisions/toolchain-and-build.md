# Decisions: toolchain and build

Format and how to add one: [README](README.md).

- 2026-11-25 **Start on Kotlin 2.4.21, Compose Multiplatform 1.12.2, AGP 9.5.2, Gradle 9.9.2 and maplibre-compose 0.20.0.** They were the newest stable releases, and maplibre-compose 0.20.0 itself builds on that line. Current versions live in `gradle/libs.versions.toml`.
- 2026-11-25 **compileSdk and targetSdk 37, minSdk 26.** 37 was the newest stable platform; 26 gives adaptive icons and Android 8+ covers nearly all active devices (maplibre-compose needs 24).
- 2026-11-25 **Compose material3 1.9.0 and maplibre-compose's core controls, not maplibre-compose-material3.** That module pulls a material3 alpha into the app.
- 2026-11-25 **`:shared` uses AGP 9's `com.android.kotlin.multiplatform.library`, not `androidTarget()`.** AGP 9 no longer supports KMP with `com.android.library`. The iOS targets are declared with a static framework and skipped on Linux (`kotlin.native.ignoreDisabledTargets`).
- 2026-11-25 **MapLibre's OpenGL runtime, not Vulkan.** The CI emulator renders with swiftshader, and many minSdk-26 phones have weak Vulkan drivers.
- 2026-11-25 **The APK ships arm64-v8a and x86_64 only.** The core is built for those two, a 32-bit APK would install without sign-in, and Play requires 64-bit anyway. (Replaces: armeabi-v7a, arm64-v8a and x86_64.)
- 2026-11-25 **Navigation with JetBrains navigation-compose type-safe routes.** Place pages and search share one back stack.
- 2026-11-25 **UI strings stay inline in Kotlin until the first translation.** There is no translation yet, and it keeps Robolectric screenshots free of resource loading.
- 2026-11-25 **Unit tests run on a Java 21 toolchain (foojay provisioning); bytecode stays Java 17.** Robolectric needs Java 21 for SDK 35 and later.
- 2026-11-25 **ktlint (ktlint-gradle), not detekt.** detekt 1.23.8 does not run on Kotlin 2.4 and detekt 2 is alpha.
- 2026-11-25 **Open-source licences via AboutLibraries, not Google's oss-licenses.** oss-licenses needs Google Play services, the app must run on de-Googled phones, and AboutLibraries is KMP and built on the same Kotlin and Compose versions.
- 2026-11-25 **Kotlin calls the core as UniFFI async (`suspend`) functions on a Tokio runtime the core owns (2 workers).** Sign-in waits minutes on the relay and must not pin IO threads, coroutine cancellation then aborts the Rust task, and the SDK gets its Tokio context whatever dispatcher calls it.
- 2026-11-25 **The core is made by an async constructor (`suspend PubkyMapsCore.create`) that builds its client and DHT on the core's blocking pool.** DHT bootstrap DNS must never run on the UI thread, and every later call can rely on a ready client.
- 2026-11-25 **Kotlin bindings are generated, never committed.** They must match the exact `.so` and would drift.
- 2026-11-25 **Gradle builds the Android core (`buildCoreForAndroid`, cargo-ndk) and the bindings (`:shared:generateCoreBindings`), not a CI step.** Every APK build then packages the core of exactly its commit, a local build with an NDK gives a working APK, and the JVM host tests load the same host build through JNA for real core calls.
- 2026-11-25 **One Rust core per process (`SharedCore`, built on first use, a failed build retried).** The core keeps one DHT node, and sign-in and map links need the same network client settings.
- 2026-11-25 **The core's HTTP clients use rustls with webpki roots.** reqwest's default platform verifier panics on Android without a JVM init, and this removes any TLS setup in Kotlin.
- 2026-11-25 **The local cache uses SQLDelight, not Room-KMP.** It needs no KSP on Kotlin 2.4, its generated code is common, and the JVM driver tests the same SQL on the host.
- 2026-11-25 **HTTP in shared Kotlin goes through Ktor (Android engine, Darwin on iOS), with no OkHttp in the APK.** Search must stay in common Kotlin for iOS and needs no Rust core; Ktor is tested with ktor-client-mock.
- 2026-11-25 **Images load with Coil 3 on the app's Ktor client.** The same User-Agent, no OkHttp, and KMP.
- 2026-11-25 **QR codes by qrose (KMP, no zxing), dark on white in both themes.** Scanners expect dark on white.
- 2026-11-26 **A compiler warning in non-test Kotlin fails the build; test code is left out.** Main-code warnings had piled up unseen in CI logs, and a deprecated call breaks on the next Compose update. Test warnings get their own migration.
- 2026-11-26 **System back goes through one `SystemBack` wrapper on navigationevent, off while its page is below STARTED.** CMP's `BackHandler` was deprecated, and navigationevent has no lifecycle check: a page being left stays composed about 0.7 s, so a quick back would act on the old page.
- 2026-11-26 **Common code copies text through the deprecated `LocalClipboardManager.setText`.** The newer `LocalClipboard` needs a platform `ClipEntry` that common code cannot build from text on Android.
- 2026-11-26 **Rust advisories are checked with cargo-deny on the core's Android graph without dev dependencies, not cargo-audit.** cargo-audit reads the whole lockfile and would fail on crates the app never builds. Unsound counts as failing, stale ignores fail, and a weekly run on main catches new advisories.
- 2026-11-26 **The Maven libraries the app ships are checked against OSV, not Dependabot or the dependency-review action.** Those need repository settings or GitHub's dependency graph, which this repository does not use, while OSV carries GitHub's reviewed Maven advisories without a key. Only shipped libraries count, OSV not answering fails, stale ignores fail, and it is its own workflow so app changes without a dependency change do not depend on osv.dev.
- 2026-11-26 **The advisory self-check reads the real `gradle/advisory-ignores.toml` and refuses malformed entries.** Otherwise the first real ignore would turn CI red, and a wrong shape crashed or never matched.
- 2026-11-27 **ktlint's tasks never come from the Gradle build cache.** Their results hold the checkout's absolute paths, so a cached result lints or formats another worktree's files. An uncached full lint costs about 10 s.
- 2026-11-27 **MapLibre's runtime is made in the background when `MainActivity` is created (`startMapRuntime`).** Making it loads a 14 MB native library on the first frame's path, and a headless start for the outbox job needs no map.
- 2026-12-03 **Kotlin, Compose Multiplatform and maplibre-compose are raised together, with a maplibre-compose release; every other library and AGP is raised on its own, one release at a time.** maplibre-compose builds on one Kotlin and Compose Multiplatform version and changes map APIs the app calls between releases (0.21.0 also needs compileSdk 37.2), while the other libraries' patch and minor releases usually bring fixes with no code change.
