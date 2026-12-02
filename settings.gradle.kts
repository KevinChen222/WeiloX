pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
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

rootProject.name = "AmPlayerNavidrome"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
include(":core:model")
include(":core:media-container")
include(":core:jelly")
include(":core:subsonic")
include(":core:database")
include(":core:playback")
include(":core:liquidglass")
include(":core:liquidmenu")
include(":core:designsystem-am")
include(":core:miniplayer")
include(":core:contextmenu")
include(":core:local-scanner")
include(":core:lyrics")
include(":core:lyrics-ui")
include(":benchmark")
