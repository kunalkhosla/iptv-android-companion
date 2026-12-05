// Bundled Khouch typefaces (Bebas Neue + Manrope, SIL OFL) shared by the TV and phone apps.
// Fonts in res/font, license texts in assets/licenses, Compose families in KhouchFonts.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.khouch.fonts"
    compileSdk = 34

    defaultConfig {
        minSdk = if (project.findProperty("minSdk") == "25") 25 else 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    api(platform("androidx.compose:compose-bom:2024.09.02"))
    api("androidx.compose.ui:ui-text")
}
