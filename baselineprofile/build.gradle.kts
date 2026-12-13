import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Generates the app's Baseline Profile (BaselineProfileGenerator starts the release app on a connected
// emulator and walks its start) and measures cold starts without and with it (StartupBenchmark).
// Run by .github/workflows/baseline-profile.yml; nothing here ships.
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

// The emulator CI starts (.github/workflows/baseline-profile.yml), not a Gradle managed device.
baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}

// `check` compiles the generator, so a library or AGP update that breaks it fails on every branch
// instead of at the next generation.
tasks.named("check") { dependsOn("compileDirectNonMinifiedReleaseKotlin") }
