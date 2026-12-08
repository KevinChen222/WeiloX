plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.liquidmenu"
}

dependencies {
    api(projects.core.liquidglass)
    api(libs.androidx.compose.runtime)
    api(libs.androidx.compose.animation)

    testImplementation(libs.junit)
}
