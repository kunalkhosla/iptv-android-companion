import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

fun setting(key: String): String? =
    ((project.findProperty(key) as String?) ?: System.getenv(key))?.trim()?.takeIf { it.isNotEmpty() }

fun appLinkHost(): String =
    setting("appLinkHost")
        ?: setting("APP_LINK_HOST")
        ?: setting("DEFAULT_SERVER_URL")
            ?.let { runCatching { URI(it) }.getOrNull() }
            ?.takeIf { it.scheme.equals("https", ignoreCase = true) }
            ?.host
        ?: "khouch.example.com"

android {
    namespace = "com.khouch.phone"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.khouch.phone"
        // Host whose /open/ links this build claims. Supplied from outside git:
        // -PappLinkHost / APP_LINK_HOST, else the host of an https DEFAULT_SERVER_URL.
        // With none of them the build claims a placeholder (no title links).
        manifestPlaceholders["appLinkHost"] = appLinkHost()
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.1.3"
    }

    // Project-shared debug keystore so debug APKs signed on any
    // developer Mac, on GitHub Actions, or by any contributor all
    // share the same signature — `adb install -r` and tap-to-install
    // can update the app in place instead of forcing an uninstall.
    // Standard "android"/"android" debug aliases, not a security
    // concern (debug builds aren't shipped to production users).
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
            // adb rescue test hook (see CLAUDE.md "Live buffering rescue"): on for
            // local debug builds, off in CI (-PrescueTestHook=false).
            buildConfigField("boolean", "RESCUE_TEST_HOOK",
                (project.findProperty("rescueTestHook")?.toString() ?: "true").toBoolean().toString())
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
            buildConfigField("boolean", "RESCUE_TEST_HOOK", "false")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":fonts"))

    // For jsonPrimitive helpers when consuming Episode.episodeNum
    // (raw JSON union type — string in some panels, int in others).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")

    // Standard Material3 (not TV)
    implementation("androidx.compose.material3:material3")
    // Width size classes (compact / medium / expanded) for the tablet layouts.
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material:material-icons-extended")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.1")

    // Coil SVG decoder — only the app-phone module references
    // SvgDecoder.Factory directly (PhoneApp.kt sets it on the
    // singleton ImageLoader). Picking the Android-specific
    // variant explicitly because the KMP metadata module
    // doesn't carry the JVM classes.
    implementation("io.coil-kt.coil3:coil-svg-android:3.0.0-rc01")

    // Media3 (ExoPlayer — same as TV)
    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Trailer playback (/api/trailer/:key.mp4) needs the session cookie jar.
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-common:$media3")
    implementation("androidx.media3:media3-session:$media3")

    // Images
    implementation("io.coil-kt.coil3:coil-compose:3.0.0-rc01")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.0-rc01")

    // DI
    val koin = "4.0.0"
    implementation("io.insert-koin:koin-android:$koin")
    implementation("io.insert-koin:koin-androidx-compose:$koin")

    // Google Cast SDK. Mediarouter is the AndroidX side; Cast
    // Framework is the Play Services side that does the heavy
    // lifting (session lifecycle, MediaInfo, RemoteMediaClient).
    // Required even though we only use it on the phone — the SDK
    // discovers Chromecasts on the LAN and routes media to them.
    // Declared to match what actually resolves: cast-framework 22.1.0
    // force-upgrades mediarouter to 1.8.0-beta01 either way, and the
    // cast-button fix hinges on mediarouter's showDialog() behavior —
    // keep the declared version honest so debugging reads the right
    // source.
    implementation("androidx.mediarouter:mediarouter:1.8.0-beta01")
    implementation("com.google.android.gms:play-services-cast-framework:22.1.0")
    // MediaRouteButton's chooser dialog runs on the support
    // FragmentManager and an AppCompat theme — MainActivity is an
    // AppCompatActivity for exactly this.
    implementation("androidx.appcompat:appcompat:1.7.0")
    // Fingerprint approval of a TV unlock (unlock/UnlockKey.kt).
    implementation("androidx.biometric:biometric:1.1.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.media3:media3-test-utils:$media3")
}
