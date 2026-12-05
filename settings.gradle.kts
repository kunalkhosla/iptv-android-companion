pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Khouch Potato"
include(":core")
include(":fonts")      // Bundled typefaces (Bebas Neue + Manrope), shared by both apps
include(":app")        // TV (Compose for TV)
include(":app-phone")  // Phone (standard Compose + Material3)
