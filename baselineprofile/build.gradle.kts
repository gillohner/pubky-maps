import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Tests that run the release app on a connected emulator; nothing here ships.
// BaselineProfileGenerator walks the app's start and writes its Baseline Profile, StartupBenchmark
// measures cold starts without and with it (both .github/workflows/baseline-profile.yml).
// FrameTimingBenchmark measures the frames of the app's main paths on the shrunk build
// (android.yml's frame-timing job, scripts/ci/frame-timing.sh). StartSteps.kt holds what they share.
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "to.pubky.maps.baselineprofile"
    compileSdk =
        libs.versions.android.compileSdk
            .get()
            .toInt()

    defaultConfig {
        // BaselineProfileRule needs Android 9 or later (Android 13 or later without root).
        minSdk = 28
        targetSdk =
            libs.versions.android.targetSdk
                .get()
                .toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // CI measures on an emulator, which Macrobenchmark refuses unless told: its numbers compare
        // one change with the last on the same emulator, they are not a phone's.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
    }

    targetProjectPath = ":androidApp"

    // The app's flavours, so each test variant finds its app variant; only `direct` is generated.
    flavorDimensions += "distribution"
    productFlavors {
        create("direct") { dimension = "distribution" }
        create("store") { dimension = "distribution" }
    }

    compileOptions {
        sourceCompatibility =
            JavaVersion.toVersion(
                libs.versions.java.bytecode
                    .get(),
            )
        targetCompatibility =
            JavaVersion.toVersion(
                libs.versions.java.bytecode
                    .get(),
            )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(
            JvmTarget.fromTarget(
                libs.versions.java.bytecode
                    .get(),
            ),
        )
    }
}

// The store build runs the same start; one generation on `direct` covers both
// (androidApp/build.gradle.kts).
androidComponents {
    beforeVariants { variant ->
        if (variant.productFlavors.contains("distribution" to "store")) variant.enable = false
    }
}

// The emulator CI starts (.github/workflows/baseline-profile.yml, android.yml), not a Gradle managed
// device. The plugin leaves benchmarks out on an emulator unless told; the benchmarks run there.
baselineProfile {
    useConnectedDevices = true
    skipBenchmarksOnEmulator = false
}

dependencies {
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}

// `check` compiles the generator and the benchmarks, so a library or AGP update that breaks them
// fails on every branch instead of at the next generation. It also resolves what the two test APKs
// package (their duplicate-classes check reads every library): CI's build job, which runs `check`,
// is the one job that saves the Gradle cache, and the jobs that build these APKs only read it. They
// would otherwise fetch those libraries from Maven Central on every run, which answers GitHub's
// runners with 429 at times.
tasks.named("check") {
    dependsOn(
        "compileDirectNonMinifiedReleaseKotlin",
        "checkDirectNonMinifiedReleaseDuplicateClasses",
        "checkDirectBenchmarkReleaseDuplicateClasses",
    )
}
