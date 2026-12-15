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

rootProject.name = "Pana"

// Shared core modules (100% reusable by future :app-wear Wear OS module)
include(":core:model")
include(":core:database")
include(":core:network")
include(":core:offline")
include(":core:playback")

// Mobile Android application
include(":app-mobile")
