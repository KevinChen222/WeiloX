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

includeBuild("third-party/mochi-compose") {
    dependencySubstitution {
        substitute(module("io.github.feice11:mochi-compose")).using(project(":mochi-compose"))
        substitute(module("io.github.feice11:mochi-ios")).using(project(":mochi-ios"))
        substitute(module("io.github.feice11:mochi-icons")).using(project(":mochi-icons"))
    }
}

include(":app")
include(":core:common")
include(":core:automation")
include(":core:model")
include(":core:source")
include(":core:plugin-runtime")
include(":core:recommendations")
include(":core:media-container")
include(":core:jelly")
include(":core:network")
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
