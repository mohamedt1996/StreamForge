import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }

// Version comes from CI (run number) so every release upgrades in place.
val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

// The player library's own copy has no sound filters; this one takes its place.
val soundFilters = file("libs/libavfilter")
val measuresSound = soundFilters.resolve("arm64-v8a/libavfilter.so").exists() && soundFilters.resolve("armeabi-v7a/libavfilter.so").exists()

android {
    namespace = "com.mohamedt.streamforge"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.mohamedt.streamforge"
        minSdk = 26
        targetSdk = 37
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"

        // Built-in TMDB / OMDb keys, injected by CI from repository secrets (TMDB_API_KEY /
        // OMDB_API_KEY → SF_TMDB_KEY / SF_OMDB_KEY). Empty in local builds without them; keys typed
        // in Settings always win. Kept out of the source code on purpose.
        fun quoted(env: String) = "\"" + (System.getenv(env) ?: "").trim().replace("\\", "").replace("\"", "") + "\""
        buildConfigField("String", "TMDB_KEY", quoted("SF_TMDB_KEY"))
        buildConfigField("String", "OMDB_KEY", quoted("SF_OMDB_KEY"))
        // scripts/build-libavfilter-android.sh was run: the player can measure the sound it plays (PulseTap.kt).
        buildConfigField("boolean", "MEASURES_SOUND", measuresSound.toString())
    }

    // Two separate apps from one codebase:
    //  - "tv":     Android TV / Google TV (Chromecast with Google TV, Shield, TV boxes). Always the
    //              10-foot remote interface, shows in the TV launcher.
    //  - "mobile": phones and tablets. Always the touch interface (phone or tablet layout).
    // Same application id and signing key, so either one updates an existing install in place.
    flavorDimensions += "device"
    productFlavors {
        create("mobile") {
            dimension = "device"
            buildConfigField("boolean", "TV_BUILD", "false")
        }
        create("tv") {
            dimension = "device"
            buildConfigField("boolean", "TV_BUILD", "true")
        }
    }

    if (measuresSound) sourceSets.getByName("main").jniLibs.srcDir(soundFilters)

    signingConfigs {
        create("release") {
            // A real keystore can be supplied via CI secrets; otherwise the repo's sideload key
            // keeps signatures stable so updates install over older builds.
            val ksPath = System.getenv("ANDROID_KEYSTORE_PATH") ?: "streamforge-release.jks"
            storeFile = file(ksPath)
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: "streamforge-sideload"
            keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "streamforge"
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: "streamforge-sideload"
        }
    }

    buildTypes {
        named("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        named("debug") {
            applicationIdSuffix = ".debug"
            isDebuggable = false
        }
    }

    // ARM only: every phone, tablet and TV box we target is ARM (Intel Chromebooks run ARM apps
    // through translation). Dropping the x86 / x86_64 copies of mpv/ffmpeg roughly halves the
    // universal APK. Per-ABI APKs: armeabi-v7a is the one for the Chromecast with Google TV
    // (its Android is 32-bit), arm64-v8a for 64-bit phones, tablets and newer TV devices.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("lib/x86/**", "lib/x86_64/**")
            // Ours instead of the player library's copies: one that can also write (scripts/build-libavformat-android.sh)
            // and one that can measure sound (scripts/build-libavfilter-android.sh). By name of the kinds of processor
            // that are packaged: a rule for all of them would bring these two back for x86, without the player.
            for (abi in listOf("arm64-v8a", "armeabi-v7a")) pickFirsts += listOf("lib/$abi/libavformat.so", "lib/$abi/libavfilter.so")
        }
    }

    testOptions { unitTests.isReturnDefaultValues = true }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.libmpv)
    implementation(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)
    // Chromecast, phones and tablets only.
    "mobileImplementation"(libs.cast.framework)
    "mobileImplementation"(libs.androidx.mediarouter)
    // The Cast SDK asks for an old one that breaks permission requests.
    "mobileImplementation"(libs.androidx.fragment)
    testImplementation(libs.junit)

    // TorrServer engine (gomobile AAR built in CI). Loaded by reflection, so the app also
    // builds without it (remote TorrServer only).
    val torrserver = file("libs/torrserverkit.aar")
    if (torrserver.exists()) implementation(files(torrserver))
}
